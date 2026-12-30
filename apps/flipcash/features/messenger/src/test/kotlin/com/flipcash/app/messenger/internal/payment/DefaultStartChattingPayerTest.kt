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
import com.flipcash.app.tokens.TokenSyncState
import com.getcode.opencode.model.accounts.AccountCluster
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.currentTime
import kotlin.test.assertNull
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteRules
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteRules.PaymentFailure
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
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.assertNotNull
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The checks that stand between a tap on "Start Chatting" and money leaving. */
@OptIn(ExperimentalCoroutinesApi::class)
class DefaultStartChattingPayerTest {

    private val token = mockk<Token>(relaxed = true)
    private val balance = mockk<Fiat>(relaxed = true)
    private val fee = mockk<Fiat>(relaxed = true)

    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
        every { observeSelectedTokenMint() } returns flowOf(token.address)
        every { selectionStamp() } returns 0L
        every { tokenBalances } returns flowOf(listOf(mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns this@DefaultStartChattingPayerTest.token
        }))
        every { balanceForToken(any<Token>()) } returns balance
    }
    private val exchange = mockk<Exchange>(relaxed = true) {
        every { preferredRate } returns Rate(fx = 1.0, currency = CurrencyCode.USD)
    }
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
        val cluster = mockk<AccountCluster>(relaxed = true)
        every { userManager.accountCluster } returns cluster
        every { userManager.accountId } returns me
        every { tokenCoordinator.syncState } returns MutableStateFlow(TokenSyncState.Synced)
        every { fee.currencyCode } returns CurrencyCode.USD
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

    private val mint = token.address
    private val me = List(16) { 1.toByte() }

    private fun consent(shown: Mint? = mint, holds: () -> Boolean = { true }) =
        StartChattingPayer.Consent(
            owner = me,
            mint = shown,
            priceHolds = flow { emit(holds()) },
            priceHoldsNow = holds,
            stillOffered = { true },
        )

    private fun computed(proven: Boolean = true) = mockk<VerifiedFiat>(relaxed = true) {
        every { verifiedState } returns if (proven) mockk(relaxed = true) else null
    }

    private suspend fun confirmedPay(
        consent: StartChattingPayer.Consent,
        onShortfall: ((Fiat) -> Unit)? = null,
    ) = payer().pay(listOf(1), fee, ProfileOrigin.Chat, onAddMoney = {}, onShortfall, consent)

    /** Runs the guard as the delegate does: its suspending reads, then the check that can't suspend. */
    private fun guardedSendRunsItsGuard(before: () -> Unit = {}, submitted: () -> Unit = {}) {
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(computed())
        tips.stubGuardedSend(before, submitted)
        coEvery { tokenCoordinator.hasBalance() } returns true
    }

    @Test fun `a confirmed payment with nothing changed is sent`() = runTest {
        guardedSendRunsItsGuard()
        assertTrue(confirmedPay(consent()).isSuccess)
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `an empty wallet is short rather than waited on`() = runTest {
        every { tokenCoordinator.observeSelectedTokenMint() } returns emptyFlow()
        every { tokenCoordinator.tokenBalances } returns flowOf(emptyList())
        coEvery { tokenCoordinator.hasBalance() } returns false
        var short: Fiat? = null
        val result = confirmedPay(consent(shown = null)) { short = it }
        assertIs<StartChattingPayer.PaymentBlocked>(result.exceptionOrNull())
        assertNotNull(short)
    }

    @Test fun `a token changed since the swipe is not spent`() = runTest {
        guardedSendRunsItsGuard(before = {
            every { tokenCoordinator.observeSelectedTokenMint() } returns flowOf(Mint(List(32) { 3 }))
        })
        assertIs<StartChattingPayer.ConsentChanged>(confirmedPay(consent()).exceptionOrNull())
    }

    @Test fun `an account or fee changed before submission is not spent`() = runTest {
        var holds = true
        guardedSendRunsItsGuard(before = { holds = false })
        val result = confirmedPay(consent(holds = { holds }))
        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
    }

    /** A selected token that counts its writes as the coordinator does, feeding both of its reads. */
    private inner class Selection(first: Mint) {
        val mints = MutableStateFlow(first)
        private var revision = 0L
        init {
            every { tokenCoordinator.observeSelectedTokenMint() } returns mints
            every { tokenCoordinator.selectionStamp() } answers { revision }
        }
        fun select(mint: Mint) {
            revision++
            mints.value = mint
        }
    }

    // Release the final read and change the state in the same turn, before the guard resumes.
    private suspend fun TestScope.payChangingAsTheLastReadReturns(
        price: MutableStateFlow<Boolean>,
        change: () -> Unit,
    ): Pair<Result<ChatId?>, Int> {
        var submissions = 0
        guardedSendRunsItsGuard(submitted = { submissions++ })
        val lastRead = CompletableDeferred<Unit>()
        var reads = 0
        val consent = StartChattingPayer.Consent(
            owner = me,
            mint = mint,
            priceHolds = price.onStart { if (++reads == 2) lastRead.await() },
            priceHoldsNow = { price.value },
            stillOffered = { true },
        )
        val paying = async { confirmedPay(consent) }
        runCurrent()
        assertEquals(2, reads, "held at the read inside the guard")
        lastRead.complete(Unit)
        launch { change() }
        return paying.await() to submissions
    }

    @Test fun `a token changed as the last read returns is not spent`() = runTest {
        val selection = Selection(mint)
        val (result, submissions) = payChangingAsTheLastReadReturns(MutableStateFlow(true)) {
            selection.select(Mint(List(32) { 3 }))
        }
        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
        assertEquals(0, submissions)
    }

    @Test fun `a fee changed as the last read returns is not spent`() = runTest {
        val price = MutableStateFlow(true)
        Selection(mint)
        val (result, submissions) = payChangingAsTheLastReadReturns(price) { price.value = false }
        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
        assertEquals(0, submissions)
    }

    @Test fun `nothing changed as the last read returns is spent once`() = runTest {
        Selection(mint)
        val (result, submissions) = payChangingAsTheLastReadReturns(MutableStateFlow(true)) {}
        assertTrue(result.isSuccess)
        assertEquals(1, submissions)
    }

    @Test fun `a token being written when the guard starts is not spent`() = runTest {
        var submissions = 0
        guardedSendRunsItsGuard(submitted = { submissions++ })
        every { tokenCoordinator.selectionStamp() } returnsMany listOf(null, 1L)
        assertIs<StartChattingPayer.ConsentChanged>(confirmedPay(consent()).exceptionOrNull())
        assertEquals(0, submissions)
    }

    @Test fun `a throw before submission reports that nothing was paid`() = runTest {
        coEvery { tokenCoordinator.hasBalance() } returns true
        coEvery { calculator.compute(any(), any(), any(), any()) } throws IllegalStateException("rates")
        assertIs<StartChattingPayer.NotSubmitted>(confirmedPay(consent()).exceptionOrNull())
    }

    @Test fun `rates that never arrive release the swipe unpaid`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { calculator.compute(any(), any(), any(), any()) } coAnswers { awaitCancellation() }
        assertIs<StartChattingPayer.NotSubmitted>(confirmedPay(consent()).exceptionOrNull())
        assertEquals(10_000, currentTime)
        coVerify(exactly = 0) { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `a price with no verified proof is refused before submission`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(computed(proven = false))
        assertIs<StartChattingPayer.NotSubmitted>(confirmedPay(consent()).exceptionOrNull())
        coVerify(exactly = 0) { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `a wallet not yet synced is fetched rather than called short`() = runTest {
        guardedSendRunsItsGuard()
        var held = false
        coEvery { tokenCoordinator.hasBalance() } answers { held }
        every { tokenCoordinator.syncState } returns MutableStateFlow(TokenSyncState.Unknown)
        coEvery { tokenCoordinator.refresh() } answers { held = true; true }
        var short: Fiat? = null
        assertTrue(confirmedPay(consent()) { short = it }.isSuccess)
        assertNull(short)
    }

    @Test fun `money the last fetch could not read is fetched again rather than called short`() = runTest {
        guardedSendRunsItsGuard()
        var held = false
        coEvery { tokenCoordinator.hasBalance() } answers { held }
        // Synced, as a refresh that dropped a funded account still reports.
        every { tokenCoordinator.hasUnreadFunds() } answers { !held }
        coEvery { tokenCoordinator.refresh() } answers { held = true; true }
        var short: Fiat? = null
        assertTrue(confirmedPay(consent()) { short = it }.isSuccess)
        assertNull(short)
        coVerify(exactly = 1) { tokenCoordinator.refresh() }
    }

    @Test fun `money that still can't be read pays nothing and reports no shortfall`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { tokenCoordinator.hasBalance() } returns false
        every { tokenCoordinator.hasUnreadFunds() } returns true
        coEvery { tokenCoordinator.refresh() } returns true
        var short: Fiat? = null
        val result = confirmedPay(consent()) { short = it }
        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        assertNull(short)
        coVerify(exactly = 1) { tokenCoordinator.refresh() }
        coVerify(exactly = 0) { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test fun `money that still can't be read raises no add money sheet either`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { tokenCoordinator.hasBalance() } returns false
        every { tokenCoordinator.hasUnreadFunds() } returns true
        coEvery { tokenCoordinator.refresh() } returns true
        val result = confirmedPay(consent(), onShortfall = null)
        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test fun `a wallet that can't be fetched pays nothing and reports no shortfall`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { tokenCoordinator.hasBalance() } returns false
        every { tokenCoordinator.syncState } returns MutableStateFlow(TokenSyncState.Unknown)
        coEvery { tokenCoordinator.refresh() } returns false
        var short: Fiat? = null
        val result = confirmedPay(consent()) { short = it }
        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        assertNull(short)
    }

    @Test fun `a dollar fee is compared with the balance in the preferred currency`() = runTest {
        every { exchange.preferredRate } returns Rate(fx = 0.9, currency = CurrencyCode.EUR)
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns
            Fiat(fiat = 0.5, currencyCode = CurrencyCode.USD)
        var short: Fiat? = null
        val result = payer().pay(
            listOf(1),
            Fiat(fiat = 1.0, currencyCode = CurrencyCode.USD),
            ProfileOrigin.Chat,
            onAddMoney = {},
            onShortfall = { short = it },
        )
        assertIs<StartChattingPayer.PaymentBlocked>(result.exceptionOrNull())
        assertEquals(CurrencyCode.EUR, short?.currencyCode)
        assertEquals(Fiat(fiat = 0.45, currencyCode = CurrencyCode.EUR), short)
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

    // PayerChanged says the commit ran and nothing was submitted: nothing left the device, so the
    // recipient is freed and the failure is not the "may have landed" kind.
    @Test
    fun `an account change after the commit and before the transfer frees the recipient`() = runTest {
        val changed = TipPaymentDelegate.PayerChanged()
        sendFails(changed, entered = true)

        val failure = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {}).exceptionOrNull()

        assertEquals(changed, failure)
        verify(exactly = 1) { tips.releaseStartChat(any()) }
        verify(exactly = 0) { tips.settleStartChatOnDm(any()) }
    }

    @Test
    fun `a transfer with no answer keeps the recipient held for the DM`() = runTest {
        sendFails(IllegalStateException("timeout"), entered = true)

        payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {})

        verify(exactly = 0) { tips.releaseStartChat(any()) }
        verify(exactly = 1) { tips.settleStartChatOnDm(any()) }
    }

    @Test
    fun `an account change after the commit is not a possible payment to the mention rules`() = with(MentionInviteRules) {
        assertEquals(PaymentFailure.NotCharged, classify(TipPaymentDelegate.PayerChanged()))
        assertEquals(PaymentFailure.Unknown, classify(IllegalStateException("timeout")))
    }
}

internal fun TipPaymentDelegate.stubGuardedSend(before: () -> Unit = {}, submitted: () -> Unit) {
    coEvery { sendGuarded(any(), any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
        before()
        runCatching {
            arg<suspend () -> Unit>(8).invoke()
            arg<() -> Unit>(7).invoke()
            submitted()
            null as ChatId?
        }
    }
}
