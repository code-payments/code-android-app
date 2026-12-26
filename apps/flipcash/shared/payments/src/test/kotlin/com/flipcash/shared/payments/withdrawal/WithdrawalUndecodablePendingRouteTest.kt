package com.flipcash.shared.payments.withdrawal

import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.GetPendingSwapsResponse
import com.flipcash.app.core.time.TimeProvider
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.user.UserManager
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A pending swap the client can't decode could be a withdrawal to the destination, so neither route may go on
 * as if the owner were clear. The listing goes through the shipped decode (`SwapService`, `SwapMetadataMapper`,
 * [OpenCodeWithdrawalTransport]); the rest of the transport is [FakeWithdrawalTransport], so what each route
 * sent can be counted. [LegacyWithdrawalGuardTest] covers the legacy route's check on its own.
 */
class WithdrawalUndecodablePendingRouteTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private val api = mockk<TransactionApi>()
    private val fake = FakeWithdrawalTransport(accountKey.base58())
    private val decoding = OpenCodeWithdrawalTransport(
        transactions = mockk<TransactionOperations>(relaxed = true),
        swaps = swapRepository(api),
        tokenCoordinator = mockk<TokenCoordinator>(relaxed = true),
        verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true),
        tokenController = mockk<TokenController>(relaxed = true),
        accounts = mockk<AccountController>(relaxed = true),
        userFlags = mockk<UserFlagsCoordinator>(relaxed = true),
        userManager = mockk<UserManager>(relaxed = true),
        time = mockk<TimeProvider>(relaxed = true),
    )

    /** The fake for everything the executor does, except that the pending list is read by the shipped transport. */
    private val transport = object : WithdrawalTransport by fake {
        override suspend fun pendingSwaps(owner: AccountCluster) = decoding.pendingSwaps(owner)
    }
    private val store = InMemoryWithdrawalStore()
    private val executor = WithdrawalExecutor(transport, store, trust = { true })

    private fun answers(vararg swaps: OcpTransactionService.SwapMetadata) {
        coEvery { api.getPendingSwaps(any()) } returns GetPendingSwapsResponse.newBuilder()
            .setResult(GetPendingSwapsResponse.Result.OK)
            .addAllSwaps(swaps.toList())
            .build()
    }

    private suspend fun submit(): WithdrawalOutcome {
        fake.serverDollars = 10_000_000
        val authorizer = WithdrawalAuthorizer(fake, store)
        val inputs = authorizer.review(owner, fake.verifiedRate!!.currency).getOrThrow()
        val authorization = authorizer.authorize(owner, inputs, 5_000_000, destination, destinationOwner).getOrThrow()
        return executor.submit(authorization, owner, SWIPE)
    }

    @Test
    fun `a pending entry the client cannot decode stops a Withdraw v2 send before anything is sent`() = runTest {
        answers(OcpTransactionService.SwapMetadata.newBuilder().setStateValue(SwapState.CREATED.ordinal).build())

        val failed = assertIs<WithdrawalOutcome.Failed>(submit())

        assertEquals(WithdrawalFailure.PreSend, failed.failure)
        assertEquals(WithdrawalScreen.NothingSent, failed.screen)
        assertIs<GetPendingSwapsError.Undecodable>(failed.cause)
        assertEquals(emptyList(), fake.withdrawals)
        assertEquals(emptyList(), fake.sells)
    }

    @Test
    fun `the same send goes out once when every pending entry decodes`() = runTest {
        answers()

        assertIs<WithdrawalOutcome.Sent>(submit())
        assertEquals(1, fake.withdrawals.size)
        assertTrue(fake.sells.isEmpty())
    }

    private companion object {
        const val SWIPE = 1_700_000_000_000L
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
