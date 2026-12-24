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
import com.getcode.vendor.Base58
import com.google.protobuf.ByteString
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * What the pending-withdrawal block sees of the server's own answer. The shipped [SwapRepository]
 * (`SwapService` and `SwapMetadataMapper` behind it) decodes a real `GetPendingSwapsResponse` and
 * [OpenCodeWithdrawalTransport] turns it into the list the executor checks. Only the gRPC stub below
 * [TransactionApi] is a mock.
 *
 * Earlier tests handed the transport entries that were already decoded, or the fake one, which listed
 * every foreign withdrawal as FUNDED, so nothing showed what a CREATED withdrawal, a half-filled entry or a
 * missing swap looks like once decoded.
 */
class WithdrawalPendingDecodeTest {

    private val owner = mockk<AccountCluster>(relaxed = true)
    private val destinationOwner = ByteArray(32) { 21 }
    private val unrelatedOwner = ByteArray(32) { 23 }
    private val api = mockk<TransactionApi>()
    private val repository = swapRepository(api)
    private val transport = OpenCodeWithdrawalTransport(
        transactions = mockk<TransactionOperations>(relaxed = true),
        swaps = repository,
        tokenCoordinator = mockk<TokenCoordinator>(relaxed = true),
        verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true),
        tokenController = mockk<TokenController>(relaxed = true),
        accounts = mockk<AccountController>(relaxed = true),
        userFlags = mockk<UserFlagsCoordinator>(relaxed = true),
        userManager = mockk<UserManager>(relaxed = true),
        time = mockk<TimeProvider>(relaxed = true),
    )

    private fun account(bytes: ByteArray) =
        Model.SolanaAccountId.newBuilder().setValue(ByteString.copyFrom(bytes)).build()

    private fun id(byte: Int, size: Int = 32) =
        Model.SwapId.newBuilder().setValue(ByteString.copyFrom(ByteArray(size) { byte.toByte() })).build()

    private fun fundingId(swap: Int) = Base58.encode(ByteArray(32) { (100 + swap).toByte() })

    private fun stablecoin(
        swap: Int,
        from: Mint = Mint.usdf,
        to: Mint = Mint.usdc,
        destination: ByteArray? = destinationOwner,
        swapId: Model.SwapId = id(swap),
        fromBytes: ByteArray = from.bytes.toByteArray(),
        toBytes: ByteArray = to.bytes.toByteArray(),
        state: SwapState = SwapState.CREATED,
    ): OcpTransactionService.SwapMetadata {
        val parameters = Initiate.CoinbaseStableSwapperClientParameters.newBuilder()
            .setId(swapId)
            .setFromMint(account(fromBytes))
            .setToMint(account(toBytes))
            .setSwapAmount(4_500_000)
            .setFeeAmount(500_000)
            .setFundingSource(OcpTransactionService.FundingSource.FUNDING_SOURCE_SUBMIT_INTENT)
            .setFundingId(fundingId(swap))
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

    private fun sale(swap: Int, state: SwapState = SwapState.CREATED): OcpTransactionService.SwapMetadata =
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
                            .setFundingId(fundingId(swap)),
                    ),
                ),
            )
            .setStateValue(state.ordinal)
            .build()

    private fun answers(vararg swaps: OcpTransactionService.SwapMetadata) {
        coEvery { api.getPendingSwaps(any()) } returns GetPendingSwapsResponse.newBuilder()
            .setResult(GetPendingSwapsResponse.Result.OK)
            .addAllSwaps(swaps.toList())
            .build()
    }

    private fun swapId(byte: Int) = SwapId(List(32) { byte.toByte() })

    // region what a listed withdrawal looks like

    @Test
    fun `a CREATED USDF to USDC withdrawal is listed with the owner it pays`() = runTest {
        answers(stablecoin(swap = 1, state = SwapState.CREATED))

        val listed = transport.pendingSwaps(owner).getOrThrow().single()

        assertEquals(swapId(1), listed.id)
        assertEquals(SwapState.CREATED, listed.state)
        assertEquals(destinationOwner.toList(), listed.withdrawalTo?.bytes)
        assertEquals(Mint.usdf, listed.from)
        assertEquals(Mint.usdc, listed.to)
        assertEquals(4_500_000L, listed.swapQuarks)
        assertEquals(500_000L, listed.feeQuarks)
        assertEquals(List<Byte>(32) { 101 }, listed.fundingIntentId)
    }

    @Test
    fun `a FUNDED withdrawal is listed the same way`() = runTest {
        answers(stablecoin(swap = 2, state = SwapState.FUNDED))

        val listed = transport.pendingSwaps(owner).getOrThrow().single()

        assertEquals(SwapState.FUNDED, listed.state)
        assertEquals(destinationOwner.toList(), listed.withdrawalTo?.bytes)
    }

    @Test
    fun `entries that are not withdrawals show no destination and read fine`() = runTest {
        answers(
            sale(swap = 3),
            // A deposit into Dollars is the other way round, and may carry no owner at all.
            stablecoin(swap = 4, from = Mint.usdc, to = Mint.usdf, destination = null),
            stablecoin(swap = 5, from = Mint.usdc, to = Mint.usdf, destination = ByteArray(8) { 9 }),
        )

        val listed = transport.pendingSwaps(owner).getOrThrow()

        assertEquals(listOf(swapId(3), swapId(4), swapId(5)), listed.map { it.id })
        assertEquals(listOf(null, null, null), listed.map { it.withdrawalTo })
    }

    @Test
    fun `a withdrawal is found beside entries that are not`() = runTest {
        answers(sale(swap = 6), stablecoin(swap = 7, destination = unrelatedOwner), stablecoin(swap = 8))

        val listed = transport.pendingSwaps(owner).getOrThrow()

        assertEquals(
            listOf(null, unrelatedOwner.toList(), destinationOwner.toList()),
            listed.map { it.withdrawalTo?.bytes },
        )
    }

    @Test
    fun `nothing pending is an empty list, and so is a server with no record of the account`() = runTest {
        answers()
        assertEquals(emptyList(), transport.pendingSwaps(owner).getOrThrow())

        coEvery { api.getPendingSwaps(any()) } returns GetPendingSwapsResponse.newBuilder()
            .setResult(GetPendingSwapsResponse.Result.NOT_FOUND)
            .build()
        assertEquals(emptyList(), transport.pendingSwaps(owner).getOrThrow())
    }

    @Test
    fun `a call that fails is a failed read`() = runTest {
        coEvery { api.getPendingSwaps(any()) } throws IllegalStateException("offline")

        assertTrue(transport.pendingSwaps(owner).isFailure)
    }

    // endregion

    // region an entry that can't be read as a withdrawal fails the read

    @Test
    fun `a withdrawal with no destination owner fails the read, beside an unrelated entry that is fine`() = runTest {
        answers(sale(swap = 9), stablecoin(swap = 10, destination = null))

        assertTrue(transport.pendingSwaps(owner).isFailure)
    }

    @Test
    fun `a withdrawal whose destination owner is short or long fails the read`() = runTest {
        for (size in listOf(1, 16, 31, 33, 64)) {
            answers(sale(swap = 9), stablecoin(swap = 10, destination = ByteArray(size) { 21 }))

            assertTrue(transport.pendingSwaps(owner).isFailure, "a $size-byte destination owner was read")
        }
    }

    @Test
    fun `a stablecoin entry whose mints can't be told from a withdrawal's fails the read`() = runTest {
        for (size in listOf(0, 16, 33)) {
            answers(stablecoin(swap = 11, fromBytes = ByteArray(size) { 5 }))
            assertTrue(transport.pendingSwaps(owner).isFailure, "a $size-byte from mint was read")

            answers(stablecoin(swap = 12, toBytes = ByteArray(size) { 5 }))
            assertTrue(transport.pendingSwaps(owner).isFailure, "a $size-byte to mint was read")
        }
    }

    @Test
    fun `an entry with a swap id of the wrong length is a failed read, not a thrown one`() = runTest {
        for (size in listOf(0, 16, 33)) {
            answers(sale(swap = 13), stablecoin(swap = 14, swapId = id(14, size)))

            assertTrue(transport.pendingSwaps(owner).isFailure, "a $size-byte swap id was read")
        }
    }

    // endregion

    // region what the read must not leave out

    /**
     * An entry of a kind this client doesn't know (no verified metadata, or one of an unknown kind) can't be told
     * from a withdrawal to the destination, so the read fails instead of listing the rest. The service's own
     * `getPendingSwaps` keeps only the entries it can decode, and the other callers of the repository rely on
     * that; the withdrawal checks read through [SwapRepository.getEveryPendingSwap], which fails closed.
     */
    @Test
    fun `an entry of a kind this client does not know fails the read, beside one that decodes`() = runTest {
        answers(
            OcpTransactionService.SwapMetadata.newBuilder().setStateValue(SwapState.CREATED.ordinal).build(),
            stablecoin(swap = 15),
        )

        val result = transport.pendingSwaps(owner)

        assertTrue(result.isFailure)
        assertIs<GetPendingSwapsError.Undecodable>(result.exceptionOrNull())
    }

    @Test
    fun `an undecodable entry fails the read whatever its place in the list, and alone`() = runTest {
        val unknown = OcpTransactionService.SwapMetadata.newBuilder().setStateValue(SwapState.FUNDED.ordinal).build()

        for (list in listOf(listOf(unknown), listOf(unknown, stablecoin(swap = 16)), listOf(stablecoin(swap = 16), unknown))) {
            answers(*list.toTypedArray())

            assertIs<GetPendingSwapsError.Undecodable>(transport.pendingSwaps(owner).exceptionOrNull())
        }
    }

    @Test
    fun `the repository's own read still leaves an undecodable entry out for its other callers`() = runTest {
        answers(
            OcpTransactionService.SwapMetadata.newBuilder().setStateValue(SwapState.CREATED.ordinal).build(),
            stablecoin(swap = 15),
        )

        val decoded = repository.getPendingSwaps(owner.authority.keyPair).getOrThrow()

        assertEquals(1, decoded.size)
    }

    // endregion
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
