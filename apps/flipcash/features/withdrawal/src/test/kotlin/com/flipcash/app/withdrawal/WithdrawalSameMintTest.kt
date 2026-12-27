package com.flipcash.app.withdrawal

import android.content.ClipboardManager
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.services.user.UserManager
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawalSameMintTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val userManager = mockk<UserManager>(relaxed = true)
    private val transactionController = mockk<TransactionOperations>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)

    private val destination = PublicKey(List(32) { 21 })
    private val resolved = PublicKey(List(32) { 24 })
    private val session: AccountCluster = mockk(relaxed = true)

    @Before
    fun setUp() {
        BottomBarManager.clear()
        CurveTestInitializer.initialize()
        every { userManager.accountCluster } answers { session }
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat.MAX_VALUE
        coEvery {
            transactionController.withdraw(any(), any(), any(), any(), any(), any(), any())
        } returns Result.failure(IllegalStateException("not under test"))
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun TestScope.viewModel(
        token: Token,
        dollars: Double = 5.0,
    ): WithdrawalViewModel {
        val vm = WithdrawalViewModel(
            resources = FakeResourceHelper(),
            exchange = mockk<Exchange>(relaxed = true),
            verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true),
            userManager = userManager,
            userFlags = mockk<UserFlagsCoordinator>(relaxed = true),
            transactionController = transactionController,
            clipboardManager = mockk<ClipboardManager>(relaxed = true),
            activityFeedCoordinator = mockk<ActivityFeedCoordinator>(relaxed = true),
            analytics = mockk<FlipcashAnalytics>(relaxed = true),
            tokenCoordinator = tokenCoordinator,
            dispatchers = TestDispatchers(testScheduler),
        )
        vm.dispatchEvent(WithdrawalViewModel.Event.OnTokenUpdated(TokenWithBalance(token, Fiat(100, CurrencyCode.USD))))
        vm.dispatchEvent(
            WithdrawalViewModel.Event.OnAmountAccepted(
                VerifiedFiat(LocalFiat.fromUsd(Fiat(dollars, CurrencyCode.USD)), null)
            )
        )
        vm.dispatchEvent(
            WithdrawalViewModel.Event.OnAvailabilityChecked(
                WithdrawalAvailability(
                    destination = destination,
                    isValid = true,
                    kind = WithdrawalAvailability.Kind.OwnerAccount,
                    hasResolvedDestination = true,
                    resolvedDestination = resolved,
                    requiresInitialization = false,
                    feeAmount = null,
                )
            )
        )
        return vm
    }

    private fun TestScope.confirm(vm: WithdrawalViewModel) {
        vm.dispatchEvent(WithdrawalViewModel.Event.OnWithdrawalConfirmed)
        advanceUntilIdle()
    }

    @Test
    fun `another currency sends its own mint without a swap`() = runTest(mainCoroutineRule.dispatcher) {
        val mint = Mint(List(32) { 7 })
        confirm(viewModel(Token.usdf.copy(address = mint), dollars = 0.0))
        coVerify(exactly = 1) {
            transactionController.withdraw(any(), mint, any(), resolved, destination, any(), any())
        }
        coVerify(exactly = 0) {
            transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `neither reserve mint can be sent by a stale confirmation`() = runTest(mainCoroutineRule.dispatcher) {
        for (token in listOf(Token.usdf, Token.usdc)) {
            confirm(viewModel(token))
        }
        coVerify(exactly = 0) {
            transactionController.withdraw(any(), any(), any(), any(), any(), any(), any())
            transactionController.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any())
        }
    }
}
