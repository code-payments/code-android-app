package com.flipcash.shared.payments.withdrawal

import com.codeinc.opencode.gen.common.v1.Model
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.GetPendingSwapsResponse
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapRequest.Initiate
import com.flipcash.app.core.time.TimeProvider
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.user.UserManager
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.vendor.Base58
import com.google.protobuf.ByteString
import com.flipcash.shared.payments.withdrawal.WithdrawalError
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The check Dollars → More → Withdraw makes before it creates a swap, over the shipped decode: a real
 * `GetPendingSwapsResponse` goes through `SwapService`, `SwapMetadataMapper` and [OpenCodeWithdrawalTransport],
 * the same read the Money flow's check uses, and [LegacyWithdrawalGuard] decides from what comes out. Only the
 * gRPC stub below [TransactionApi] and the session are scripted.
 */
class LegacyWithdrawalGuardTest {

    private var session = mockk<AccountCluster>(relaxed = true)
    private val destinationOwner = ByteArray(32) { 21 }
    private val unrelatedOwner = ByteArray(32) { 23 }
    private val destination = PublicKey(destinationOwner.toList())
    private val api = mockk<TransactionApi>()
    private val userManager = mockk<UserManager>(relaxed = true).also { every { it.accountCluster } answers { session } }
    private val transport = OpenCodeWithdrawalTransport(
        transactions = mockk<TransactionOperations>(relaxed = true),
        swaps = swapRepository(api),
        tokenCoordinator = mockk<TokenCoordinator>(relaxed = true),
        verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true),
        tokenController = mockk<TokenController>(relaxed = true),
        accounts = mockk<AccountController>(relaxed = true),
        userFlags = mockk<UserFlagsCoordinator>(relaxed = true),
        userManager = userManager,
        time = mockk<TimeProvider>(relaxed = true),
    )
    private val guard = LegacyWithdrawalGuard(transport)

    private fun account(bytes: ByteArray) =
        Model.SolanaAccountId.newBuilder().setValue(ByteString.copyFrom(bytes)).build()

    private fun id(byte: Int) =
        Model.SwapId.newBuilder().setValue(ByteString.copyFrom(ByteArray(32) { byte.toByte() })).build()

    private fun stablecoin(
        swap: Int,
        destination: ByteArray? = destinationOwner,
        swapAmount: Long = 4_500_000,
        state: SwapState = SwapState.CREATED,
    ): OcpTransactionService.SwapMetadata {
        val parameters = Initiate.CoinbaseStableSwapperClientParameters.newBuilder()
            .setId(id(swap))
            .setFromMint(account(Mint.usdf.bytes.toByteArray()))
            .setToMint(account(Mint.usdc.bytes.toByteArray()))
            .setSwapAmount(swapAmount)
            .setFeeAmount(500_000)
            .setFundingSource(OcpTransactionService.FundingSource.FUNDING_SOURCE_SUBMIT_INTENT)
            .setFundingId(Base58.encode(ByteArray(32) { (100 + swap).toByte() }))
        if (destination != null) parameters.setDestinationOwner(account(destination))
        return OcpTransactionService.SwapMetadata.newBuilder()
            .setVerifiedMetadata(
                OcpTransactionService.VerifiedSwapMetadata.newBuilder().setStablecoin(
                    OcpTransactionService.VerifiedCoinbaseStableSwapperSwapMetadata.newBuilder()
                        .setClientParameters(parameters),
                ),
            )
            .setStateValue(state.ordinal)
            .build()
    }

    private fun sale(swap: Int): OcpTransactionService.SwapMetadata =
        OcpTransactionService.SwapMetadata.newBuilder()
            .setVerifiedMetadata(
                OcpTransactionService.VerifiedSwapMetadata.newBuilder().setReserve(
                    OcpTransactionService.VerifiedReserveSwapMetadata.newBuilder().setClientParameters(
                        Initiate.ReserveSwapClientParameters.newBuilder()
                            .setId(id(swap))
                            .setFromMint(account(ByteArray(32) { 7 }))
                            .setToMint(account(Mint.usdf.bytes.toByteArray()))
                            .setSwapAmount(1_000)
                            .setFundingSource(OcpTransactionService.FundingSource.FUNDING_SOURCE_SUBMIT_INTENT)
                            .setFundingId(Base58.encode(ByteArray(32) { (100 + swap).toByte() })),
                    ),
                ),
            )
            .setStateValue(state(SwapState.CREATED))
            .build()

    private fun state(s: SwapState) = s.ordinal

    private fun answers(vararg swaps: OcpTransactionService.SwapMetadata) {
        coEvery { api.getPendingSwaps(any()) } returns GetPendingSwapsResponse.newBuilder()
            .setResult(GetPendingSwapsResponse.Result.OK)
            .addAllSwaps(swaps.toList())
            .build()
    }

    private suspend fun check() = guard.check(session, destination)

    private fun assertBlocked(result: Result<Unit>) {
        assertTrue(result.isFailure)
        assertIs<WithdrawalError.OtherWithdrawalPending>(result.exceptionOrNull())
    }

    @Test
    fun `a CREATED withdrawal to this owner blocks`() = runTest {
        answers(stablecoin(1, state = SwapState.CREATED))
        assertBlocked(check())
        coVerify(exactly = 1) { api.getPendingSwaps(any()) }
    }

    @Test
    fun `a FUNDED withdrawal to this owner blocks`() = runTest {
        answers(stablecoin(1, state = SwapState.FUNDED))
        assertBlocked(check())
    }

    @Test
    fun `a withdrawal of a different amount to this owner blocks`() = runTest {
        // The guard is about the destination, so what is listed for 9.50 blocks a send of any other amount.
        answers(stablecoin(1, swapAmount = 9_500_000))
        assertBlocked(check())
    }

    @Test
    fun `the block is found beside unrelated entries`() = runTest {
        answers(sale(2), stablecoin(3, destination = unrelatedOwner), stablecoin(4))
        assertBlocked(check())
    }

    @Test
    fun `a withdrawal to another owner does not block`() = runTest {
        answers(stablecoin(1, destination = unrelatedOwner))
        assertTrue(check().isSuccess)
    }

    @Test
    fun `a sale into Dollars does not block`() = runTest {
        answers(sale(2))
        assertTrue(check().isSuccess)
    }

    @Test
    fun `NOT_FOUND is an empty list and does not block`() = runTest {
        coEvery { api.getPendingSwaps(any()) } returns GetPendingSwapsResponse.newBuilder()
            .setResult(GetPendingSwapsResponse.Result.NOT_FOUND)
            .build()
        assertTrue(check().isSuccess)
    }

    @Test
    fun `an entry with a short destination owner fails the check, beside a valid unrelated one`() = runTest {
        answers(stablecoin(1, destination = unrelatedOwner), stablecoin(2, destination = ByteArray(31) { 21 }))
        val result = check()
        assertTrue(result.isFailure)
        assertIs<WithdrawalTransportError.UnreadablePendingSwap>(result.exceptionOrNull())
    }

    @Test
    fun `a USDF to USDC entry with no destination owner fails the check`() = runTest {
        answers(stablecoin(1, destination = null))
        val result = check()
        assertTrue(result.isFailure)
        assertIs<WithdrawalTransportError.UnreadablePendingSwap>(result.exceptionOrNull())
    }

    @Test
    fun `an entry this client cannot decode fails the check, beside a valid unrelated one`() = runTest {
        // No verified metadata: it could be a withdrawal to this owner, so the check can't call the owner clear.
        val unknown = OcpTransactionService.SwapMetadata.newBuilder().setStateValue(SwapState.CREATED.ordinal).build()
        answers(stablecoin(1, destination = unrelatedOwner), unknown)

        val result = check()

        assertTrue(result.isFailure)
        assertIs<GetPendingSwapsError.Undecodable>(result.exceptionOrNull())
    }

    @Test
    fun `a call that fails fails the check`() = runTest {
        coEvery { api.getPendingSwaps(any()) } throws IllegalStateException("offline")
        assertTrue(check().isFailure)
    }

    @Test
    fun `a session that is already over reads nothing and fails`() = runTest {
        answers()
        val ended = session
        session = mockk(relaxed = true)
        val result = guard.check(ended, destination)
        assertIs<WithdrawalError.AccountChanged>(result.exceptionOrNull())
        coVerify(exactly = 0) { api.getPendingSwaps(any()) }
    }

    @Test
    fun `a session that ends during the read fails even when nothing is listed`() = runTest {
        coEvery { api.getPendingSwaps(any()) } answers {
            session = mockk(relaxed = true) // the same account signing in again is a new session
            GetPendingSwapsResponse.newBuilder().setResult(GetPendingSwapsResponse.Result.OK).build()
        }
        assertIs<WithdrawalError.AccountChanged>(check().exceptionOrNull())
    }

    @Test
    fun `a check that passed is not a standing permission`() = runTest {
        answers()
        assertTrue(check().isSuccess)
        answers(stablecoin(1))
        assertBlocked(check())
        coVerify(exactly = 2) { api.getPendingSwaps(any()) }
    }
}

/** The shipped repository over [api]: `SwapService`, `SwapMetadataMapper` and `InternalSwapRepository` are internal to :services:opencode. */
private fun swapRepository(api: TransactionApi): SwapRepository {
    fun internal(name: String, vararg arguments: Any): Any =
        Class.forName("com.getcode.opencode.internal.$name").declaredConstructors.single()
            .apply { isAccessible = true }
            .newInstance(*arguments)

    val swaps = internal("network.services.SwapService", api, internal("domain.mapping.SwapMetadataMapper"))
    return internal(
        "domain.repositories.InternalSwapRepository",
        swaps,
        internal("network.pollers.SwapPoller", swaps),
    ) as SwapRepository
}
