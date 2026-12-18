package com.flipcash.app.messenger.internal.currencysend

import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.DMSendEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ui.ConversationReference
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.PaymentSuccessHoldDuration
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class CurrencySendAnalyticsTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val exchange = mockk<Exchange>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true)
    private val verifiedFiatCalculator = mockk<VerifiedFiatCalculator>(relaxed = true)
    private val tipPaymentDelegate = mockk<TipPaymentDelegate>(relaxed = true)
    private val analytics = RecordingAnalytics()
    private val payer = mockk<StartChattingPayer>(relaxed = true)
    private val token = mockk<Token>(relaxed = true)
    private val mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")

    private val recipientUserId = listOf<Byte>(0x01, 0xff.toByte())
    private val recipientChatId = ChatId(byteArrayOf(0x0c, 0x0d))
    private val recipient = mockk<ConversationReference>(relaxed = true) {
        every { userId } returns recipientUserId
        every { chatId } returns recipientChatId
    }
    private val localFiat = LocalFiat(
        underlyingTokenAmount = Fiat(quarks = 5_000_000L, currencyCode = CurrencyCode.USD),
        nativeAmount = Fiat(quarks = 5_000_000L, currencyCode = CurrencyCode.USD),
        rate = Rate.oneToOne,
        mint = mint,
    )
    private val verifiedFiat = VerifiedFiat(localFiat = localFiat, verifiedState = null)

    @Before
    fun setUp() {
        BottomBarManager.clear()
        analytics.events.clear()
        every { exchange.preferredRate } returns Rate.oneToOne
        every { exchange.observePreferredRate() } returns emptyFlow()
        every { tokenCoordinator.cachedToken(any()) } returns token
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(100.0)
        every { tokenCoordinator.balanceForToken(any<Mint>()) } returns flowOf(Fiat(100.0))
        every { transactionController.limits } returns MutableStateFlow(null)
        val owner = mockk<AccountCluster>(relaxed = true)
        every { owner.withTimelockForToken(any()) } returns owner
        every { userManager.accountCluster } returns owner
        every { chatCoordinator.feed(*anyVararg()) } returns flowOf(emptyList())
        coEvery { verifiedFiatCalculator.compute(any(), any(), any(), any(), any()) } returns Result.success(verifiedFiat)
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
    }

    private fun preparedViewModel(): CurrencySendViewModel = CurrencySendViewModel(
        exchange = exchange,
        tokenCoordinator = tokenCoordinator,
        transactionController = transactionController,
        chatCoordinator = chatCoordinator,
        userManager = userManager,
        resources = resources,
        verifiedFiatCalculator = verifiedFiatCalculator,
        tipPaymentDelegate = tipPaymentDelegate,
        analytics = analytics,
        payer = payer,
    ).apply {
        start(mint)
        amountDelegate.onNumber(5)
        onAmountConfirmed()
        onRecipientTapped(recipient)
    }

    @Test
    fun `a successful currency send emits Sent Cash and DM Send Sent`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { tipPaymentDelegate.send(any(), any(), any(), any(), any(), any()) } returns Result.success(recipientChatId)
        val vm = preparedViewModel()

        vm.send()
        advanceTimeBy(PaymentSuccessHoldDuration)
        advanceUntilIdle()

        assertEquals(
            listOf(
                TransferEvents.sentCash(AnalyticsState.SUCCESS, localFiat.analytics, null, SendContext.DIRECT),
                DMSendEvents.sent(
                    recipientId = recipientUserId.analyticsId,
                    chatId = recipientChatId.analyticsId,
                    sendBack = false,
                    state = AnalyticsState.SUCCESS,
                    amount = localFiat.analytics,
                    error = null,
                ),
            ),
            analytics.events,
        )
    }

    @Test
    fun `a failed currency send emits Sent Cash and DM Send Sent failure`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { tipPaymentDelegate.send(any(), any(), any(), any(), any(), any()) } returns
            Result.failure(RuntimeException("network down"))
        val vm = preparedViewModel()

        vm.send()
        advanceUntilIdle()

        assertEquals(
            listOf(
                TransferEvents.sentCash(AnalyticsState.FAILURE, localFiat.analytics, "network down", SendContext.DIRECT),
                DMSendEvents.sent(
                    recipientId = recipientUserId.analyticsId,
                    chatId = recipientChatId.analyticsId,
                    sendBack = false,
                    state = AnalyticsState.FAILURE,
                    amount = localFiat.analytics,
                    error = "network down",
                ),
            ),
            analytics.events,
        )
    }

    @Test
    fun `a pricing failure emits no analytics events`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { verifiedFiatCalculator.compute(any(), any(), any(), any(), any()) } returns
            Result.failure(ComputeVerifiedFiatError.AmountBelowMinimum())
        val vm = preparedViewModel()

        vm.send()
        advanceUntilIdle()

        assertTrue(analytics.events.isEmpty())
    }
}
