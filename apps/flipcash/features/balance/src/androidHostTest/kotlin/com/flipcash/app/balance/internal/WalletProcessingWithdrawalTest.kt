package com.flipcash.app.balance.internal

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.WalletRevealCoordinator
import com.flipcash.shared.payments.withdrawal.UnresolvedWithdrawal
import com.flipcash.shared.payments.withdrawal.WithdrawalAvailability
import com.flipcash.shared.payments.withdrawal.EligibleHoldings
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.transactionhistory.ProcessingWithdrawal
import com.flipcash.shared.transactionhistory.TransactionRouter
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

/** Money follows the withdrawal in flight, from the swipe until its end is known. */
@OptIn(ExperimentalCoroutinesApi::class)
class WalletProcessingWithdrawalTest {

    @get:Rule
    val instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    @Test
    fun `the withdrawal in flight comes and goes with its end`() = runTest(mainCoroutineRule.dispatcher) {
        val unresolved = MutableStateFlow<UnresolvedWithdrawal?>(null)
        val submission = mockk<WithdrawSubmission> {
            every { this@mockk.unresolved } returns unresolved
            every { availability() } returns WithdrawalAvailability.All
        }
        val viewModel = viewModel(submission)
        advanceUntilIdle()
        assertNull(viewModel.stateFlow.value.processingWithdrawal)

        val amount = Fiat(10.0, CurrencyCode.USD)
        unresolved.value = UnresolvedWithdrawal(account = "owner", amount = amount, startedAtMillis = 5_000L)
        advanceUntilIdle()
        assertEquals(
            ProcessingWithdrawal(amount, Instant.fromEpochMilliseconds(5_000L)),
            viewModel.stateFlow.value.processingWithdrawal,
        )

        unresolved.value = null
        advanceUntilIdle()
        assertNull(viewModel.stateFlow.value.processingWithdrawal)
    }

    private fun TestScope.viewModel(
        submission: WithdrawSubmission,
        tokenCache: kotlinx.coroutines.flow.Flow<Map<Mint, Token>>? = null,
    ) = HiltWalletViewModel(
        userManager = mockk(relaxed = true),
        userFlags = mockk(relaxed = true),
        dispatchers = TestDispatchers(testScheduler),
        purchaseMethodController = mockk(relaxed = true),
        analytics = FlipcashAnalytics.None,
        feedCoordinator = mockk(relaxed = true),
        tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
            every { hasAnyBalance } returns flowOf(false)
            if (tokenCache != null) every { observeTokenCache() } returns tokenCache
        },
        walletReveal = mockk<WalletRevealCoordinator>(relaxed = true) {
            every { pending } returns MutableStateFlow(null)
        },
        transactionRouter = TransactionRouter.DetailsOnly,
        withdrawals = submission,
        funding = mockk<WithdrawalFunding>(relaxed = true) { every { observe(any()) } returns flowOf(null); every { observeEligibleHoldings(any()) } returns flowOf(EligibleHoldings.Unknown) },
    )

    @Test
    fun `a record with no readable time carries none, not the epoch`() = runTest(mainCoroutineRule.dispatcher) {
        val amount = Fiat(10.0, CurrencyCode.USD)
        // 0L is the sentinel WithdrawSubmission writes when the stored record's time can't be read.
        val unresolved = MutableStateFlow<UnresolvedWithdrawal?>(
            UnresolvedWithdrawal(account = "owner", amount = amount, startedAtMillis = 0L),
        )
        val submission = mockk<WithdrawSubmission> {
            every { this@mockk.unresolved } returns unresolved
            every { availability() } returns WithdrawalAvailability.All
        }
        val viewModel = viewModel(submission)
        advanceUntilIdle()

        assertEquals(ProcessingWithdrawal(amount, startedAt = null), viewModel.stateFlow.value.processingWithdrawal)
    }

    @Test
    fun `the row carries the Dollars image the token cache holds, and follows it as it arrives`() = runTest(mainCoroutineRule.dispatcher) {
        val amount = Fiat(10.0, CurrencyCode.USD)
        val unresolved = MutableStateFlow<UnresolvedWithdrawal?>(
            UnresolvedWithdrawal(account = "owner", amount = amount, startedAtMillis = 5_000L),
        )
        val submission = mockk<WithdrawSubmission> {
            every { this@mockk.unresolved } returns unresolved
            every { availability() } returns WithdrawalAvailability.All
        }
        // Token.usdf is a constant with no image; the server's Dollars metadata is what carries the URL.
        val cache = MutableStateFlow<Map<Mint, Token>>(emptyMap())
        val viewModel = viewModel(submission, tokenCache = cache)
        advanceUntilIdle()
        assertEquals(
            ProcessingWithdrawal(amount, Instant.fromEpochMilliseconds(5_000L), dollarsImage = null),
            viewModel.stateFlow.value.processingWithdrawal,
        )

        cache.value = mapOf(Mint.usdf to Token.usdf.copy(imageUrl = "https://img/dollars.png"))
        advanceUntilIdle()
        assertEquals(
            ProcessingWithdrawal(amount, Instant.fromEpochMilliseconds(5_000L), dollarsImage = "https://img/dollars.png"),
            viewModel.stateFlow.value.processingWithdrawal,
        )
    }
}
