package com.flipcash.app.withdrawal

import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.LegacyWithdrawalGuard
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/**
 * What the Withdraw amount screen's Next shows for an amount under the minimum or over the
 * balance. The minimum check runs first, as on iOS (`amountEnteredAction`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WithdrawalViewModelAmountChecksTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val usd = Currency(code = "USD", name = "US Dollar")

    @Before
    fun setUp() = BottomBarManager.clear()

    @After
    fun tearDown() = BottomBarManager.clear()

    private fun alertTitlesAfterConfirming(
        scope: kotlinx.coroutines.test.TestScope,
        balance: Double,
        entered: List<Int>,
    ): List<String> {
        val dispatchers = TestDispatchers(scope.testScheduler)
        val vm = WithdrawalViewModel(
            resources = FakeResourceHelper(),
            exchange = mockk<Exchange>(relaxed = true),
            verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true),
            userManager = mockk<UserManager>(relaxed = true),
            userFlags = mockk<UserFlagsCoordinator>(relaxed = true),
            transactionController = mockk<TransactionOperations>(relaxed = true),
            clipboardManager = mockk(relaxed = true),
            activityFeedCoordinator = mockk<ActivityFeedCoordinator>(relaxed = true),
            analytics = mockk<FlipcashAnalytics>(relaxed = true),
            tokenCoordinator = mockk<TokenCoordinator>(relaxed = true),
            withdrawalGuard = mockk<LegacyWithdrawalGuard>(relaxed = true),
            dispatchers = dispatchers,
        )
        vm.dispatchEvent(WithdrawalViewModel.Event.OnEntryRateUpdated(Rate(1.0, CurrencyCode.USD)))
        vm.dispatchEvent(WithdrawalViewModel.Event.OnFeeChanged(Fiat(0.50, CurrencyCode.USD)))
        vm.dispatchEvent(
            WithdrawalViewModel.Event.OnTokenUpdated(
                TokenWithBalance(
                    token = mockk<Token>(relaxed = true),
                    balance = Fiat(balance, CurrencyCode.USD),
                )
            )
        )
        vm.amountDelegate.onCurrencyChanged(usd)
        // "0.15" style entry: digits are typed, with the decimal after the first one.
        vm.amountDelegate.onNumber(entered[0])
        vm.amountDelegate.onDecimal()
        entered.drop(1).forEach { vm.amountDelegate.onNumber(it) }
        vm.dispatchEvent(WithdrawalViewModel.Event.OnAmountConfirmed)
        scope.advanceUntilIdle()
        return BottomBarManager.messages.value.map { it.title }
    }

    @Test
    fun `amount under the minimum shows too small when balance is also under the amount`() =
        runTest(mainCoroutineRule.dispatcher) {
            val titles = alertTitlesAfterConfirming(this, balance = 0.10, entered = listOf(0, 1, 5))
            assertEquals(listOf("error_title_withdrawalTooSmall"), titles)
        }

    @Test
    fun `amount under the minimum shows too small when balance covers it`() =
        runTest(mainCoroutineRule.dispatcher) {
            val titles = alertTitlesAfterConfirming(this, balance = 5.0, entered = listOf(0, 1, 5))
            assertEquals(listOf("error_title_withdrawalTooSmall"), titles)
        }

    @Test
    fun `amount over the balance and above the minimum shows insufficient funds`() =
        runTest(mainCoroutineRule.dispatcher) {
            val titles = alertTitlesAfterConfirming(this, balance = 2.0, entered = listOf(3, 0, 0))
            assertEquals(listOf("error_title_insufficientFunds"), titles)
        }
}
