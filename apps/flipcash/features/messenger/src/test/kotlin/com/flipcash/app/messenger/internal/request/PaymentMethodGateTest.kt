package com.flipcash.app.messenger.internal.request

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaymentCollection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import kotlin.time.Instant
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.tokens.FundingBalance
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.planCollectionFunding
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.CollectionTopUp
import com.flipcash.shared.payments.request.DepositOffer
import com.flipcash.shared.payments.request.CollectionTopUpLocks
import com.flipcash.shared.payments.request.PaymentRequestPaymentDelegate
import com.flipcash.shared.payments.request.PendingTopUpRecord
import com.flipcash.shared.payments.request.ShareToPay
import com.flipcash.features.messenger.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * The Q4 gate: a collection that needs a top-up opens Select Payment Method only when the Coinbase
 * onramp is known to be off, and opens the existing Google Pay path everywhere else (Q4), leaving
 * a kept top-up's resume (Q6) and a non-collection request alone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PaymentMethodGateTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val payments = mockk<PaymentRequestPaymentDelegate>(relaxed = true)
    private val payer = mockk<StartChattingPayer>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true)
    private val owner = mockk<AccountCluster>(relaxed = true)
    private val scopes = mutableListOf<CoroutineScope>()
    private val store = InMemoryCollectionFundingStore()
    private val rail = FakeCollectionTopUpRail(addDollars = {})
    private val screens = mutableListOf<AppRoute>()

    private val purpose = DepositUsdcPurpose.Request(
        currencyCode = "USD",
        rate = "1/1",
        haveMinor = 0,
        addMinor = 1_000,
        conversionFeesMinor = 0,
        priceBufferMicros = 0,
        usdcMicros = 10_000_000,
        sellsCommunityCurrency = false,
        fxBufferApplied = false,
    )

    /** What the screen opens with when the request can't be priced: no card, the bill in USD at 1:1. */
    private val unpriced = DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1")

    @Before
    fun setUp() {
        BottomBarManager.clear()
        every { userManager.accountId } returns listOf<Byte>(1)
        every { userManager.accountCluster } returns owner
        every { owner.withTimelockForToken(any()) } returns owner
        every { payer.observeSelectedToken() } returns flowOf(Token.usdf)
        every { exchange.rateFor(any()) } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(null)
        every { tokenCoordinator.tokens } returns MutableStateFlow(listOf(Token.usdf))
        every { tokenCoordinator.tokenBalances } returns flowOf(emptyList())
        every { tokenCoordinator.currentBalance(Mint.usdf) } returns Fiat(quarks = 0, currencyCode = CurrencyCode.USD)
        every { payments.lastPaidCollectionCurrency() } returns MutableStateFlow(null)
        every { payments.planCollection(any(), any()) } returns planCollectionFunding(
            amountMicros = 10_000_000,
            minorDigits = 2,
            minTopUpMicros = 5_000_000,
            dollarsId = DOLLARS,
            selected = null,
            lastPaid = null,
            balances = listOf(FundingBalance(DOLLARS, 0, 0)),
        )
        every { payments.collectionTopUpCents(any(), any()) } returns 1_000L
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Suggested(purpose)
        coEvery { payments.settleKeptConversions(any(), any()) } returns Result.success(false)
        // The flags have loaded unless a test says they never do.
        coEvery { payer.awaitOnRampSettled() } returns true
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        BottomBarManager.clear()
    }

    private fun ready(collection: Boolean = true, real: PaymentRequest? = null) = ShareToPay.Ready(
        request = real ?: mockk(relaxed = true) {
            every { id } returns REQUEST_ID
            every { this@mockk.collection } returns if (collection) mockk(relaxed = true) else null
        },
        amount = Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD),
        intentId = mockk(relaxed = true),
    ).also { coEvery { payments.prepare(any(), any()) } returns Result.success(it) }

    private fun flow(requesterName: (ID) -> String = { "" }): RequestPayFlow {
        val scope = CoroutineScope(Dispatchers.Unconfined).also(scopes::add)
        return RequestPayFlow(
            scope = scope,
            payments = payments,
            topUp = CollectionTopUp(rail, store, tokenCoordinator, CollectionTopUpLocks()),
            payer = payer,
            tokenCoordinator = tokenCoordinator,
            transactionController = transactionController,
            exchange = exchange,
            userManager = userManager,
            resources = resources,
            analytics = RecordingAnalytics(),
            openScreen = { screens += it },
            verify = {},
            onNothingToPay = {},
            onPaid = {},
            payRetryInterval = Duration.ZERO,
            requesterName = requesterName,
            composeDraft = {},
        ).also { f -> scope.launch { f.token.collect {} } }
    }

    @Test
    fun `onramp off with a suggestion opens Select Payment Method and orders no top-up`() {
        ready()
        every { payer.onRampIsOff() } returns true
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        val state = f.state.value
        assertEquals(purpose, state.paymentMethod?.purpose)
        assertFalse(state.open)
        verify(exactly = 0) { payments.collectionTopUpCents(any(), any()) }
    }

    @Test
    fun `a direct pay with the onramp off still asks how to pay`() {
        ready()
        every { payer.onRampIsOff() } returns true
        val f = flow()

        f.start(REQUEST_ID, fund = true, direct = true)

        assertNotNull(f.state.value.paymentMethod)
        assertFalse(f.state.value.open)
    }

    /** A cold start: the flags are still loading when Pay is tapped, and they turn out to say off. */
    @Test
    fun `flags still loading are waited for before the method is chosen`() {
        ready()
        var off = false
        every { payer.onRampIsOff() } answers { off }
        coEvery { payer.awaitOnRampSettled() } coAnswers { off = true; true }
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertEquals(purpose, f.state.value.paymentMethod?.purpose)
        assertFalse(f.state.value.open)
        verify(exactly = 0) { payments.collectionTopUpCents(any(), any()) }
    }

    /**
     * The flags never load this session, so the bounded settle wait gives up (the relaxed mock's
     * default answer is "did not settle") and [StartChattingPayer.onRampIsOff] keeps its "not off"
     * default. The payer is routed as off, so Deposit USDC is on offer, and no Google Pay top-up starts.
     */
    @Test
    fun `flags that never settle open Select Payment Method and start no top-up`() {
        ready()
        every { payer.onRampIsOff() } returns false
        coEvery { payer.awaitOnRampSettled() } returns false
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertEquals(purpose, f.state.value.paymentMethod?.purpose)
        assertFalse(f.state.value.open)
        verify(exactly = 0) { payments.collectionTopUpCents(any(), any()) }
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `flags that settle with the onramp on keep the Google Pay path`() {
        ready()
        every { payer.onRampIsOff() } returns false
        coEvery { payer.awaitOnRampSettled() } returns true
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertNull(f.state.value.paymentMethod)
        assertTrue(f.state.value.open)
    }

    @Test
    fun `the onramp not known to be off keeps the Google Pay path`() {
        ready()
        every { payer.onRampIsOff() } returns false
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertNull(f.state.value.paymentMethod)
        assertTrue(f.state.value.open)
    }

    @Test
    fun `onramp off with balances that cover the request keeps the legacy path`() {
        ready()
        every { payer.onRampIsOff() } returns true
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Covered
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertNull(f.state.value.paymentMethod)
        assertTrue(f.state.value.open)
    }

    @Test
    fun `a quote that fails still shows the Deposit row, opening at the fallback rate, beside the requester's DM`() {
        ready(real = collectionRequest(List<Byte>(16) { 1 }, ChatId(ByteArray(32) { 3 })))
        every { payer.onRampIsOff() } returns true
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Unavailable(unpriced)
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        val method = assertNotNull(f.state.value.paymentMethod)
        assertTrue(method.showDeposit)
        assertEquals(unpriced, method.purpose)
        assertNull(method.balanceLine)
        assertFalse(f.state.value.open)
        verify(exactly = 0) { payments.collectionTopUpCents(any(), any()) }
    }

    @Test
    fun `Pay Another Way opens the DM when the quote failed`() {
        val requester = List<Byte>(16) { 1 }
        val chat = ChatId(ByteArray(32) { 3 })
        ready(real = collectionRequest(requester, chat))
        every { payer.onRampIsOff() } returns true
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Unavailable(unpriced)
        val f = flow()
        f.start(REQUEST_ID, fund = true)

        f.payAnotherWay("Maya Lin")

        assertEquals(1, screens.size)
        assertEquals(requester, (screens.single() as AppRoute.Messaging.PendingDm).recipient)
        assertNull(f.state.value.paymentMethod)
    }

    @Test
    fun `a failed quote with no DM to offer still opens the sheet with its Deposit row`() {
        // The request has no group chat to prove membership with, so there is nobody to message.
        ready(
            real = mockk(relaxed = true) {
                every { id } returns REQUEST_ID
                every { collection } returns mockk(relaxed = true)
                every { groupChatId } returns null
                every { requestChatId } returns null
            },
        )
        every { payer.onRampIsOff() } returns true
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Unavailable(unpriced)
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        val method = assertNotNull(f.state.value.paymentMethod)
        assertTrue(method.showDeposit)
        assertFalse(method.showPayAnotherWay)
    }

    @Test
    fun `a suggestion with no DM to offer leaves out the Pay Another Way row`() {
        ready(
            real = mockk(relaxed = true) {
                every { id } returns REQUEST_ID
                every { collection } returns mockk(relaxed = true)
                every { groupChatId } returns null
                every { requestChatId } returns null
            },
        )
        every { payer.onRampIsOff() } returns true
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        val method = assertNotNull(f.state.value.paymentMethod)
        assertTrue(method.showDeposit)
        assertFalse(method.showPayAnotherWay)
    }

    private fun sendLimit(next: Double) {
        every { transactionController.limits } returns MutableStateFlow(
            mockk(relaxed = true) {
                every { sendLimitFor(any()) } returns mockk(relaxed = true) { every { nextTransaction } returns next }
            },
        )
    }

    private fun labelActions() {
        every { resources.getString(R.string.action_payAnotherWay) } returns "Pay Another Way"
        every { resources.getString(R.string.action_ok) } returns "OK"
        every { resources.getString(R.string.action_notNow) } returns "Not Now"
    }

    /** A request whose requester can be messaged, and one with nobody to message. */
    private fun withDm() = ready(real = collectionRequest(List<Byte>(16) { 1 }, ChatId(ByteArray(32) { 3 })))

    private fun withoutDm() = ready(
        real = mockk(relaxed = true) {
            every { id } returns REQUEST_ID
            every { collection } returns mockk(relaxed = true)
            every { groupChatId } returns null
            every { requestChatId } returns null
        },
    )

    /** Balances that cover the request, so the swipe reaches the send-limit check. */
    private fun balancesCover() {
        every { payments.planCollection(any(), any()) } returns planCollectionFunding(
            amountMicros = 10_000_000,
            minorDigits = 2,
            minTopUpMicros = 5_000_000,
            dollarsId = DOLLARS,
            selected = null,
            lastPaid = null,
            balances = listOf(FundingBalance(DOLLARS, 10_000_000, 0)),
        )
    }

    private fun assertLimitAlertWithDm(f: RequestPayFlow) {
        val alert = BottomBarManager.messages.value.single()
        assertEquals(listOf("Pay Another Way", "Not Now"), alert.actions.map { it.text.toString() })
        alert.actions.first().onClick()
        assertEquals("Maya Lin", (screens.single() as AppRoute.Messaging.PendingDm).recipientName)
        assertNull(f.state.value.paymentMethod)
    }

    @Test
    fun `Add and Pay over the send limit with a DM offers Pay Another Way and Not Now`() {
        labelActions()
        withDm()
        every { payer.onRampIsOff() } returns false
        sendLimit(next = 5.0)
        val f = flow(requesterName = { "Maya Lin" })
        f.start(REQUEST_ID, fund = true)
        assertTrue(BottomBarManager.messages.value.isEmpty())

        f.onAddAndPay()

        assertLimitAlertWithDm(f)
    }

    @Test
    fun `Add and Pay over the send limit with no DM shows OK only`() {
        labelActions()
        withoutDm()
        every { payer.onRampIsOff() } returns false
        sendLimit(next = 5.0)
        val f = flow()
        f.start(REQUEST_ID, fund = true)

        f.onAddAndPay()

        assertEquals(listOf(BottomBarAction.Ok), BottomBarManager.messages.value.single().actions)
        assertTrue(screens.isEmpty())
    }

    @Test
    fun `the swipe over the send limit with a DM offers Pay Another Way and Not Now`() {
        labelActions()
        withDm()
        balancesCover()
        every { payer.onRampIsOff() } returns false
        sendLimit(next = 5.0)
        val f = flow(requesterName = { "Maya Lin" })
        f.start(REQUEST_ID, fund = true)

        f.confirm()

        assertLimitAlertWithDm(f)
    }

    @Test
    fun `the swipe over the send limit with no DM shows OK only`() {
        labelActions()
        withoutDm()
        balancesCover()
        every { payer.onRampIsOff() } returns false
        sendLimit(next = 5.0)
        val f = flow()
        f.start(REQUEST_ID, fund = true)

        f.confirm()

        assertEquals(listOf(BottomBarAction.Ok), BottomBarManager.messages.value.single().actions)
    }

    /** The first alert already said it: the same tap must not fall through to a second one. */
    @Test
    fun `a direct top-up-only pay over the send limit with no DM shows one alert`() {
        labelActions()
        withoutDm()
        every { payer.onRampIsOff() } returns true
        sendLimit(next = 5.0)
        val f = flow()

        f.start(REQUEST_ID, fund = true, direct = true)

        assertEquals(1, BottomBarManager.messages.value.size)
        assertEquals(listOf(BottomBarAction.Ok), BottomBarManager.messages.value.single().actions)
        assertFalse(f.state.value.open)
        assertFalse(f.state.value.preparing)
    }

    @Test
    fun `a non-direct pay over the send limit with no DM leaves no sheet open behind the alert`() {
        labelActions()
        withoutDm()
        every { payer.onRampIsOff() } returns true
        sendLimit(next = 5.0)
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertEquals(1, BottomBarManager.messages.value.size)
        assertFalse(f.state.value.open)
    }

    @Test
    fun `a request over the send limit with a DM puts Pay Another Way on the limit alert and opens no sheet`() {
        labelActions()
        ready(real = collectionRequest(List<Byte>(16) { 1 }, ChatId(ByteArray(32) { 3 })))
        every { payer.onRampIsOff() } returns true
        sendLimit(next = 5.0)
        val f = flow(requesterName = { "Maya Lin" })

        f.start(REQUEST_ID, fund = true)

        assertNull(f.state.value.paymentMethod)
        val alert = BottomBarManager.messages.value.single()
        assertEquals(listOf("Pay Another Way", "Not Now"), alert.actions.map { it.text.toString() })
        assertTrue(screens.isEmpty())
        alert.actions.first().onClick()
        assertEquals("Maya Lin", (screens.single() as AppRoute.Messaging.PendingDm).recipientName)
    }

    @Test
    fun `a request over the send limit with no DM to open shows the limit alert with OK only`() {
        labelActions()
        // No group chat to prove membership with, so there is nobody to message.
        ready(
            real = mockk(relaxed = true) {
                every { id } returns REQUEST_ID
                every { collection } returns mockk(relaxed = true)
                every { groupChatId } returns null
                every { requestChatId } returns null
            },
        )
        every { payer.onRampIsOff() } returns true
        sendLimit(next = 5.0)
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertNull(f.state.value.paymentMethod)
        val alert = BottomBarManager.messages.value.single()
        assertEquals(listOf(BottomBarAction.Ok), alert.actions)
        assertTrue(screens.isEmpty())
    }

    /**
     * The sheet is open on a plan, then the rate can't price the wallet (no plan from here on). As on
     * iOS (`coversWithoutTopUp`), a payer pays on the paying balance alone or is offered the deposit;
     * nothing is sent on a hope.
     */
    private fun planVanishes(payingBalanceMicros: Long) {
        every { payments.planCollection(any(), any()) } returns null
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns
            Fiat(quarks = payingBalanceMicros, currencyCode = CurrencyCode.USD)
        coEvery { payments.pay(any(), any(), any(), any()) } returns Result.success(Unit)
    }

    @Test
    fun `with no plan, a paying balance that covers the request pays`() {
        ready()
        every { payer.onRampIsOff() } returns false
        val f = flow()
        f.start(REQUEST_ID, fund = true)
        planVanishes(payingBalanceMicros = 10_000_000)

        f.onAddAndPay()

        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `with no plan, a short paying balance pays nothing and offers the unquoted deposit`() {
        ready()
        every { payer.onRampIsOff() } returns false
        val f = flow()
        f.start(REQUEST_ID, fund = true)
        planVanishes(payingBalanceMicros = 2_000_000)
        every { payer.onRampIsOff() } returns true
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Unavailable(unpriced)

        f.onAddAndPay()

        coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
        assertEquals(unpriced, f.state.value.paymentMethod?.purpose)
        assertTrue(f.state.value.progress.isIdle)
    }

    @Test
    fun `with no plan, a short paying balance and the onramp on pays nothing and says the balance is short`() {
        ready()
        every { payer.onRampIsOff() } returns false
        val f = flow()
        f.start(REQUEST_ID, fund = true)
        planVanishes(payingBalanceMicros = 2_000_000)

        f.onAddAndPay()

        coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
        verify(exactly = 1) { payer.presentInsufficientBalance(any(), any()) }
        assertTrue(f.state.value.progress.isIdle)
    }

    /**
     * Spec, Inputs and range: a conversion past signed 64 bits is no value, never a large one. A huge
     * finite rate puts a short wallet's balance past the request in the double conversion, so "covered"
     * would pay, or past the Long range and wrap. Either way nothing is paid on a guess.
     */
    @Test
    fun `with no plan, a short paying balance at a huge finite rate pays nothing`() {
        for (fx in listOf(1e18, 1e19, 1e30, 1e300, Double.MAX_VALUE)) {
            ready()
            every { payer.onRampIsOff() } returns false
            every { exchange.rateFor(any()) } returns Rate.oneToOne
            val f = flow()
            f.start(REQUEST_ID, fund = true)
            planVanishes(payingBalanceMicros = 2_000_000)
            every { exchange.rateFor(any()) } returns Rate(fx, CurrencyCode.USD)

            f.onAddAndPay()
        }

        coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a request under the send limit offers the deposit and shows no error`() {
        ready(real = collectionRequest(List<Byte>(16) { 1 }, ChatId(ByteArray(32) { 3 })))
        every { payer.onRampIsOff() } returns true
        sendLimit(next = 50.0)
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertTrue(assertNotNull(f.state.value.paymentMethod).showDeposit)
        assertEquals(0, BottomBarManager.messages.value.size)
    }

    @Test
    fun `a request with a DM to offer shows the Pay Another Way row`() {
        ready(real = collectionRequest(List<Byte>(16) { 1 }, ChatId(ByteArray(32) { 3 })))
        every { payer.onRampIsOff() } returns true
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertTrue(assertNotNull(f.state.value.paymentMethod).showPayAnotherWay)
    }

    @Test
    fun `Deposit USDC opens the unpriced screen when the quote failed`() {
        ready(real = collectionRequest(List<Byte>(16) { 1 }, ChatId(ByteArray(32) { 3 })))
        every { payer.onRampIsOff() } returns true
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Unavailable(unpriced)
        val f = flow()
        f.start(REQUEST_ID, fund = true)

        f.depositUsdc()

        assertEquals(AppRoute.Transfers.DepositUsdc(unpriced), screens.single())
        assertNull(f.state.value.paymentMethod)
    }

    @Test
    fun `a kept top-up resumes instead of asking how to pay`() {
        ready()
        every { payer.onRampIsOff() } returns true
        store.topUps[REQUEST_ID] = PendingTopUpRecord(
            orderId = "order",
            usdCents = 1_000,
            baselineDollarsMicros = 0,
            payingCurrency = null,
        )
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertNull(f.state.value.paymentMethod)
    }

    @Test
    fun `a request that is not a collection never asks for a deposit suggestion`() {
        ready(collection = false)
        every { payer.onRampIsOff() } returns true
        val f = flow()

        f.start(REQUEST_ID, fund = true)

        assertNull(f.state.value.paymentMethod)
        verify(exactly = 0) { payments.collectionDepositOffer(any(), any()) }
    }

    @Test
    fun `Deposit USDC opens the screen with the suggestion and closes the sheet`() {
        ready()
        every { payer.onRampIsOff() } returns true
        val f = flow()
        f.start(REQUEST_ID, fund = true)

        f.depositUsdc()

        assertEquals(listOf<AppRoute>(AppRoute.Transfers.DepositUsdc(purpose)), screens)
        assertNull(f.state.value.paymentMethod)
    }

    @Test
    fun `Pay Another Way closes the sheet and opens the requester's DM with the draft`() {
        val requester = List<Byte>(16) { 1 }
        val chat = ChatId(ByteArray(32) { 3 })
        ready(real = collectionRequest(requester, chat))
        every { payer.onRampIsOff() } returns true
        val f = flow()
        f.start(REQUEST_ID, fund = true)

        f.payAnotherWay("Maya Lin")

        assertEquals(
            listOf<AppRoute>(
                AppRoute.Messaging.PendingDm(
                    recipient = requester,
                    recipientName = "Maya Lin",
                    rosterProof = chat,
                    draft = "Hey, can I send you the $10.00 another way?",
                )
            ),
            screens,
        )
        assertNull(f.state.value.paymentMethod)
    }

    @Test
    fun `Pay Another Way with the sheet closed does nothing`() {
        val f = flow()

        f.payAnotherWay("Maya Lin")

        assertTrue(screens.isEmpty())
    }

    private fun collectionRequest(creator: List<Byte>, chat: ChatId) = PaymentRequest(
        id = REQUEST_ID,
        creator = creator,
        createdAt = Instant.fromEpochMilliseconds(0),
        status = PaymentRequestStatus.Open,
        closedAt = null,
        version = 1,
        kind = PaymentRequest.Kind.GroupCollection(
            chatId = chat,
            collection = PaymentCollection(
                text = PaymentRequestText.Plain("", ""),
                currency = CurrencyCode.USD,
                endsAt = null,
                amount = CollectionAmount.Fixed(Fiat(quarks = 10_000_000, currencyCode = CurrencyCode.USD)),
            ),
        ),
    )

    @Test
    fun `Cancel closes Select Payment Method`() {
        ready()
        every { payer.onRampIsOff() } returns true
        val f = flow()
        f.start(REQUEST_ID, fund = true)

        f.cancelPaymentMethod()

        assertNull(f.state.value.paymentMethod)
        assertTrue(screens.isEmpty())
    }

    private companion object {
        const val DOLLARS = "dollars"
        val REQUEST_ID = listOf<Byte>(2)
    }
}
