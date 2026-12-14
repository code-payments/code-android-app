package com.flipcash.app.messenger.internal.payment

import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.funding.PurchaseMethodState
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.TokenSyncState
import com.getcode.opencode.exchange.VerifiedFiat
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
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.util.resources.ResourceHelper
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.flow.emptyFlow
import kotlin.test.assertNotNull
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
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
    private val tips = mockk<TipPaymentDelegate>(relaxed = true) {
        every { exceedsSendLimit(any()) } returns false
    }
    private val analytics = RecordingAnalytics()
    private val resources = mockk<ResourceHelper>(relaxed = true) {
        every { getString(any<Int>()) } answers { "res:${firstArg<Int>()}" }
    }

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
    )

    @Before
    fun setUp() {
        BottomBarManager.clear()
        val cluster = mockk<AccountCluster>(relaxed = true)
        every { userManager.accountCluster } returns cluster
        every { userManager.accountId } returns me
        every { tokenCoordinator.syncState } returns MutableStateFlow(TokenSyncState.Synced)
        every { fee.currencyCode } returns CurrencyCode.USD
        every { fee.valueGreaterThan(any()) } returns false
    }

    @After
    fun tearDown() = BottomBarManager.clear()

    private fun assertBlockedWith(result: Result<ChatId?>, title: Int) {
        assertIs<StartChattingPayer.PaymentBlocked>(result.exceptionOrNull())
        assertEquals("res:$title", BottomBarManager.messages.value.single().title)
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), any()) }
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
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a payment that clears every check is sent and returns the chat`() = runTest {
        val chatId = ChatId(ByteArray(32) { 7 })
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        coEvery { tips.send(any(), any(), any(), any(), any(), any()) } returns Result.success(chatId)

        val result = payer().pay(listOf(1), fee, ProfileOrigin.UsernameLookup, onAddMoney = {})

        assertEquals(chatId, result.getOrNull())
        assertTrue(BottomBarManager.messages.value.isEmpty())
        coVerify(exactly = 1) { tips.send(any(), any(), any(), any(), any(), any()) }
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
        coEvery { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            before()
            runCatching {
                arg<suspend () -> Unit>(7).invoke()
                arg<() -> Unit>(6).invoke()
                submitted()
                null as ChatId?
            }
        }
        coEvery { tokenCoordinator.hasBalance() } returns true
    }

    @Test
    fun `a confirmed payment with nothing changed is sent`() = runTest {
        guardedSendRunsItsGuard()

        assertTrue(confirmedPay(consent()).isSuccess)
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `an empty wallet is short rather than waited on`() = runTest {
        every { tokenCoordinator.observeSelectedTokenMint() } returns emptyFlow()
        every { tokenCoordinator.tokenBalances } returns flowOf(emptyList())
        coEvery { tokenCoordinator.hasBalance() } returns false
        var short: Fiat? = null

        val result = confirmedPay(consent(shown = null)) { short = it }

        assertIs<StartChattingPayer.PaymentBlocked>(result.exceptionOrNull())
        assertNotNull(short)
    }

    @Test
    fun `a token changed since the swipe is not spent`() = runTest {
        guardedSendRunsItsGuard(
            before = {
                every { tokenCoordinator.observeSelectedTokenMint() } returns flowOf(Mint(List(32) { 3 }))
            },
        )

        val result = confirmedPay(consent())

        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
    }

    @Test
    fun `an account or fee changed before submission is not spent`() = runTest {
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

    /**
     * Pays with the last suspended read before the money held open, then makes [change] in the
     * same turn that read is released: the read has already answered for the old state when the
     * change lands. Returns the result and how many payments were submitted.
     */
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

    @Test
    fun `a token changed as the last read returns is not spent`() = runTest {
        val selection = Selection(mint)

        val (result, submissions) = payChangingAsTheLastReadReturns(MutableStateFlow(true)) {
            selection.select(Mint(List(32) { 3 }))
        }

        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
        assertEquals(0, submissions)
    }

    @Test
    fun `a fee changed as the last read returns is not spent`() = runTest {
        val price = MutableStateFlow(true)
        Selection(mint)

        val (result, submissions) = payChangingAsTheLastReadReturns(price) { price.value = false }

        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
        assertEquals(0, submissions)
    }

    @Test
    fun `nothing changed as the last read returns is spent once`() = runTest {
        Selection(mint)

        val (result, submissions) = payChangingAsTheLastReadReturns(MutableStateFlow(true)) {}

        assertTrue(result.isSuccess)
        assertEquals(1, submissions)
    }

    @Test
    fun `a token being written when the guard starts is not spent`() = runTest {
        var submissions = 0
        guardedSendRunsItsGuard(submitted = { submissions++ })
        every { tokenCoordinator.selectionStamp() } returnsMany listOf(null, 1L)

        val result = confirmedPay(consent())

        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
        assertEquals(0, submissions)
    }

    @Test
    fun `a throw before submission reports that nothing was paid`() = runTest {
        coEvery { tokenCoordinator.hasBalance() } returns true
        coEvery { calculator.compute(any(), any(), any(), any()) } throws IllegalStateException("rates")

        val result = confirmedPay(consent())

        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
    }

    @Test
    fun `rates that never arrive release the swipe unpaid`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { calculator.compute(any(), any(), any(), any()) } coAnswers { awaitCancellation() }

        val result = confirmedPay(consent())

        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        assertEquals(10_000, currentTime)
        coVerify(exactly = 0) { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a price with no verified proof is refused before submission`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(computed(proven = false))

        val result = confirmedPay(consent())

        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        coVerify(exactly = 0) { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a wallet not yet synced is fetched rather than called short`() = runTest {
        guardedSendRunsItsGuard()
        var held = false
        coEvery { tokenCoordinator.hasBalance() } answers { held }
        every { tokenCoordinator.syncState } returns MutableStateFlow(TokenSyncState.Unknown)
        coEvery { tokenCoordinator.refresh() } answers { held = true; true }
        var short: Fiat? = null

        assertTrue(confirmedPay(consent()) { short = it }.isSuccess)
        assertNull(short)
    }

    @Test
    fun `money the last fetch could not read is fetched again rather than called short`() = runTest {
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

    @Test
    fun `money that still can't be read pays nothing and reports no shortfall`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { tokenCoordinator.hasBalance() } returns false
        every { tokenCoordinator.hasUnreadFunds() } returns true
        coEvery { tokenCoordinator.refresh() } returns true
        var short: Fiat? = null

        val result = confirmedPay(consent()) { short = it }

        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        assertNull(short)
        coVerify(exactly = 1) { tokenCoordinator.refresh() }
        coVerify(exactly = 0) { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `money that still can't be read raises no add money sheet either`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { tokenCoordinator.hasBalance() } returns false
        every { tokenCoordinator.hasUnreadFunds() } returns true
        coEvery { tokenCoordinator.refresh() } returns true

        val result = confirmedPay(consent(), onShortfall = null)

        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a wallet that can't be fetched pays nothing and reports no shortfall`() = runTest {
        guardedSendRunsItsGuard()
        coEvery { tokenCoordinator.hasBalance() } returns false
        every { tokenCoordinator.syncState } returns MutableStateFlow(TokenSyncState.Unknown)
        coEvery { tokenCoordinator.refresh() } returns false
        var short: Fiat? = null

        val result = confirmedPay(consent()) { short = it }

        assertIs<StartChattingPayer.NotSubmitted>(result.exceptionOrNull())
        assertNull(short)
    }

    @Test
    fun `a dollar fee is compared with the balance in the preferred currency`() = runTest {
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
        coEvery { tips.send(any(), any(), any(), any(), any(), any()) } returns Result.success(null)
        val others = ProfileOrigin.entries - ProfileOrigin.Scan

        others.forEach { origin -> payer().pay(listOf(1), fee, origin, onAddMoney = {}) }

        coVerify(exactly = others.size) {
            tips.send(any(), any(), any(), any(), TipOrigin.TIPCARD, TipAction.SEND)
        }
        coVerify(exactly = 0) { tips.send(any(), any(), any(), any(), any(), TipAction.TIP) }
        assertEquals(List(others.size) { "Sent Cash" }, analytics.events.map { it.name })
    }

    @Test
    fun `an opening payment from a scanned flipcard is a tip`() = runTest {
        coEvery { calculator.compute(any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        coEvery { tips.send(any(), any(), any(), any(), any(), any()) } returns Result.success(null)

        payer().pay(listOf(1), fee, ProfileOrigin.Scan, onAddMoney = {})

        coVerify(exactly = 1) { tips.send(any(), any(), any(), any(), TipOrigin.TIPCARD, TipAction.TIP) }
        assertEquals(listOf("Sent Tip"), analytics.events.map { it.name })
    }
}
