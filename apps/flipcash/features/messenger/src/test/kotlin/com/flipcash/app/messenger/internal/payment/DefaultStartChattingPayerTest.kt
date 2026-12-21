package com.flipcash.app.messenger.internal.payment

import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.DMSendEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.Mint
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.funding.PurchaseMethodState
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.features.messenger.R
import com.flipcash.services.models.TipAction
import com.flipcash.services.models.TipOrigin
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The checks that stand between a tap on "Start Chatting" and money leaving. */
class DefaultStartChattingPayerTest {

    private val token = mockk<Token>(relaxed = true)
    private val balance = mockk<Fiat>(relaxed = true)
    private val fee = mockk<Fiat>(relaxed = true)

    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
        every { observeSelectedTokenMint() } returns flowOf(token.address)
        every { tokenBalances } returns flowOf(listOf(mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns this@DefaultStartChattingPayerTest.token
        }))
        every { balanceForToken(any<Token>()) } returns balance
    }
    private val exchange = mockk<Exchange>(relaxed = true) { every { preferredRate } returns mockk<Rate>(relaxed = true) }
    private val userManager = mockk<UserManager>(relaxed = true)
    private val calculator = mockk<VerifiedFiatCalculator>(relaxed = true)
    /** The DM the hold's owner opens with the recipient: what an uncertain payment points at. */
    private val ownerDm = ChatId(byteArrayOf(0x0e, 0x0f))
    private val tips = mockk<TipPaymentDelegate>(relaxed = true) {
        every { exceedsSendLimit(any()) } returns false
        every { claimStartChat(any()) } returns true
        every { startChatDm(any()) } returns ownerDm
    }
    private val analytics = RecordingAnalytics()
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true) {
        every { getString(any<Int>()) } answers { "res:${firstArg<Int>()}" }
    }
    private val derivedChatId = ChatId(byteArrayOf(0x0c, 0x0d))

    private fun payer(
        purchaseMethodController: PurchaseMethodController = mockk<PurchaseMethodController>(relaxed = true),
    ) = DefaultStartChattingPayer(
        tokenCoordinator = tokenCoordinator,
        exchange = exchange,
        userManager = userManager,
        verifiedFiatCalculator = calculator,
        tipPaymentDelegate = tips,
        purchaseMethodController = purchaseMethodController,
        analytics = analytics,
        resources = resources,
        chatCoordinator = chatCoordinator,
    )

    @Before
    fun setUp() {
        BottomBarManager.clear()
        analytics.events.clear()
        every { userManager.accountCluster } returns mockk(relaxed = true)
        every { userManager.accountId } returns List(16) { 1 }
        every { fee.valueGreaterThan(any()) } returns false
        coEvery { chatCoordinator.generateChatId(any()) } returns Result.success(derivedChatId)
    }

    @After
    fun tearDown() = BottomBarManager.clear()

    private fun assertBlockedWith(result: Result<ChatId?>, title: Int) {
        assertIs<StartChattingPayer.PaymentBlocked>(result.exceptionOrNull())
        assertEquals("res:$title", BottomBarManager.messages.value.single().title)
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `over balance is blocked with the insufficient balance alert`() = runTest {
        every { fee.valueGreaterThan(any()) } returns true

        val result = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {})

        assertBlockedWith(result, R.string.title_insufficientBalance)
    }

    @Test
    fun `over the send limit is blocked with the limit alert`() = runTest {
        every { tips.exceedsSendLimit(any()) } returns true

        val result = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {})

        assertBlockedWith(result, R.string.error_title_sendLimitReached)
    }

    private fun controller(state: PurchaseMethodState) = mockk<PurchaseMethodController>(relaxed = true) {
        every { this@mockk.state } returns MutableStateFlow(state)
    }

    /** The flags never load: the wait gives up after its bound and says so, rather than answering "on". */
    @Test
    fun `an onramp that never settles reports it did not settle`() = runTest {
        val payer = payer(controller(PurchaseMethodState(coinbaseOnRampSettled = false)))

        assertFalse(payer.awaitOnRampSettled())
        assertFalse(payer.onRampIsOff())
    }

    @Test
    fun `an onramp that has settled reports it settled`() = runTest {
        val payer = payer(controller(PurchaseMethodState(coinbaseOnRampSettled = true, coinbaseOnRampOff = true)))

        assertTrue(payer.awaitOnRampSettled())
        assertTrue(payer.onRampIsOff())
    }

    @Test
    fun `no account fails without an alert or a payment`() = runTest {
        every { userManager.accountCluster } returns null

        val result = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {})

        assertTrue(result.exceptionOrNull() !is StartChattingPayer.PaymentBlocked)
        assertTrue(result.isFailure)
        assertTrue(BottomBarManager.messages.value.isEmpty())
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a payment that clears every check is sent and returns the chat`() = runTest {
        val chatId = ChatId(ByteArray(32) { 7 })
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        coEvery { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.success(chatId)

        val result = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {})

        assertEquals(chatId, result.getOrNull())
        assertTrue(BottomBarManager.messages.value.isEmpty())
        coVerify(exactly = 1) { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `under the start chatting fee floor is blocked with the amount too small alert`() = runTest {
        coEvery { calculator.compute(any(), any(), any(), any()) } returns
            Result.failure(ComputeVerifiedFiatError.AmountBelowMinimum())

        val result = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {})

        assertBlockedWith(result, R.string.error_title_amountTooSmall)
    }

    @Test
    fun `an opening payment from anywhere but a scan is a send`() = runTest {
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        coEvery { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.success(null)
        val others = ProfileOrigin.entries - ProfileOrigin.Scan

        others.forEach { origin -> payer().pay(listOf(1), fee, origin, onAddMoney = {}) }

        coVerify(exactly = others.size) {
            tips.send(any(), any(), any(), any(), TipOrigin.TIPCARD, TipAction.SEND, any(), any(), any())
        }
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), TipAction.TIP, any(), any(), any()) }
        assertEquals(
            List(others.size) { listOf("Sent Cash", "DM Send: Sent") }.flatten(),
            analytics.events.map { it.name },
        )
    }

    @Test
    fun `an opening send emits DM Send Sent alongside Sent Cash on success and failure`() = runTest {
        val recipient = listOf<Byte>(0x01, 0xff.toByte())
        val localFiat = LocalFiat(
            underlyingTokenAmount = Fiat(quarks = 2_000_000L, currencyCode = CurrencyCode.USD),
            nativeAmount = Fiat(quarks = 2_000_000L, currencyCode = CurrencyCode.USD),
            rate = Rate.oneToOne,
            mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"),
        )
        val verified = VerifiedFiat(localFiat = localFiat, verifiedState = mockk<VerifiedState>(relaxed = true))
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(verified)

        val returnedChatId = ChatId(byteArrayOf(0x0a, 0x0b))
        coEvery { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.success(returnedChatId)
        payer().pay(recipient, fee, ProfileOrigin.UsernameLookup, onAddMoney = {})
        assertEquals(
            listOf(
                TransferEvents.sentCash(AnalyticsState.SUCCESS, localFiat.analytics, null, SendContext.DIRECT),
                DMSendEvents.sent(
                    recipientId = recipient.analyticsId,
                    chatId = returnedChatId.analyticsId,
                    sendBack = false,
                    state = AnalyticsState.SUCCESS,
                    amount = localFiat.analytics,
                    error = null,
                ),
            ),
            analytics.events,
        )

        analytics.events.clear()
        coEvery { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.failure(IllegalStateException("Denied"))
        payer().pay(recipient, fee, ProfileOrigin.UsernameLookup, onAddMoney = {})
        assertEquals(
            listOf(
                TransferEvents.sentCash(AnalyticsState.FAILURE, localFiat.analytics, "Denied", SendContext.DIRECT),
                DMSendEvents.sent(
                    recipientId = recipient.analyticsId,
                    chatId = derivedChatId.analyticsId,
                    sendBack = false,
                    state = AnalyticsState.FAILURE,
                    amount = localFiat.analytics,
                    error = "Denied",
                ),
            ),
            analytics.events,
        )
    }

    @Test
    fun `an opening payment from a scanned flipcard is a tip`() = runTest {
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        coEvery { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.success(null)

        payer().pay(listOf(1), fee, ProfileOrigin.Scan, onAddMoney = {})

        coVerify(exactly = 1) { tips.send(any(), any(), any(), any(), TipOrigin.TIPCARD, TipAction.TIP, any(), any(), any()) }
        assertEquals(listOf("Sent Tip"), analytics.events.map { it.name })
    }

    /** The delegate as it fails: [entered] says whether it reached the transfer before failing. */
    private fun sendFails(cause: Throwable, entered: Boolean) {
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        coEvery { tips.send(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (entered) arg<(() -> Unit)?>(8)?.invoke()
            Result.failure(cause)
        }
    }

    @Test
    fun `a sent transfer with no answer is uncertain, with the DM it would open`() = runTest {
        listOf(
            IllegalStateException("timeout"),
            SubmitIntentError.StaleState(listOf("intent already exists")),
        ).forEach { cause ->
            sendFails(cause, entered = true)

            val failure = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {}).exceptionOrNull()

            val uncertain = assertIs<StartChattingPayer.PaymentUncertain>(failure, "$cause")
            assertEquals(ownerDm, uncertain.chatId)
            assertTrue(BottomBarManager.messages.value.isEmpty())
        }
    }

    @Test
    fun `a refused transfer or one never sent is a plain failure`() = runTest {
        listOf(
            SubmitIntentError.Denied(listOf("insufficient balance")) to true,
            SubmitIntentError.InvalidIntent(listOf("bad")) to true,
            SubmitIntentError.Signature(listOf("bad signature")) to true,
            SubmitIntentError.StaleState(listOf("race detected: nonce")) to true,
            IllegalStateException("resolve failed") to false,
        ).forEach { (cause, entered) ->
            sendFails(cause, entered)

            val failure = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {}).exceptionOrNull()

            assertEquals(cause, failure)
        }
    }
}
