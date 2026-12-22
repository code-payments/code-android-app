package com.flipcash.app.messenger.internal.request

import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.tokens.FundingBalance
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.planCollectionFunding
import com.flipcash.features.messenger.R
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.CollectionFundingError
import com.flipcash.shared.payments.request.DepositOffer
import com.flipcash.shared.payments.request.CollectionFundingInputs
import com.flipcash.shared.payments.request.CollectionFundingPlanner
import com.flipcash.shared.payments.request.CollectionTopUp
import com.flipcash.shared.payments.request.CollectionTopUpBlocked
import com.flipcash.shared.payments.request.CollectionTopUpLocks
import com.flipcash.shared.payments.request.PaymentNotConfirmed
import com.flipcash.shared.payments.request.PaymentRequestPaymentDelegate
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.CollectionAmount
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.shared.payments.request.ShareToPay
import com.flipcash.shared.payments.request.TopUpBlock
import com.flipcash.shared.payments.request.TopUpDelivery
import com.flipcash.shared.payments.request.TopUpPayment
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Limits
import com.getcode.opencode.model.financial.SendLimit
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * S5's Add and Pay from the open collection sheet (group-collections spec, "Adding money and
 * recovery"), run against the shared vectors' cases. Plans are the real planner's over balances
 * the test holds, so a delivered top-up changes the replan. Coinbase and Google Pay are
 * [FakeCollectionTopUpRail]; the store outlives each flow, as DataStore outlives the process.
 * Robolectric only for org.json.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class CollectionTopUpFlowTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val fixture: JSONObject = File(FIXTURE).let {
        assertTrue(it.exists(), "missing ${it.absolutePath}")
        JSONObject(it.readText())
    }

    private val payments = mockk<PaymentRequestPaymentDelegate>(relaxed = true)
    private val payer = mockk<StartChattingPayer>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)
    private val transactionController = mockk<TransactionController>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true)
    private val owner = mockk<AccountCluster>(relaxed = true)
    private val accessKeyBackup = mockk<AccessKeyBackupCoordinator>(relaxed = true)
    private val scopes = mutableListOf<CoroutineScope>()

    /** The device's store and Coinbase: both outlive a flow and a process. */
    private val store = InMemoryCollectionFundingStore()
    private var dollarsMicros = 0L
    private val rail = FakeCollectionTopUpRail(addDollars = { dollarsMicros += it })

    private lateinit var input: JSONObject
    private lateinit var request: ShareToPay.Ready
    private var paid = 0
    private var nothingToPay = 0
    private var payFailures = 0
    private lateinit var flowUnderTest: RequestPayFlow

    /** Every screen the flow opened; Finishing Payment is a sheet state and opens none. */
    private val screens = mutableListOf<AppRoute>()
    private val verifications = mutableListOf<AppRoute.Verification>()

    /** How many top-ups had been ordered at each settle of the kept conversions. */
    private val settles = mutableListOf<Int>()

    @Before
    fun setUp() {
        BottomBarManager.clear()
        screens.clear()
        verifications.clear()
        every { userManager.accountId } returns listOf<Byte>(1)
        every { userManager.accountCluster } returns owner
        every { owner.withTimelockForToken(any()) } returns owner
        every { payer.observeSelectedToken() } returns flowOf(Token.usdf)
        every { exchange.rateFor(any()) } returns Rate.oneToOne
        every { transactionController.limits } returns MutableStateFlow(null)
        every { tokenCoordinator.tokens } returns MutableStateFlow(listOf(Token.usdf))
        every { tokenCoordinator.tokenBalances } returns flowOf(emptyList())
        every { tokenCoordinator.currentBalance(Mint.usdf) } answers { Fiat(quarks = dollarsMicros, currencyCode = CurrencyCode.USD) }
        every { payments.lastPaidCollectionCurrency() } returns MutableStateFlow(null)
        every { payments.planCollection(any(), any()) } answers { planNow() }
        val planner = CollectionFundingPlanner(tokenCoordinator, exchange)
        every { payments.collectionTopUpCents(any(), any()) } answers { planner.topUpUsdCents(firstArg(), Rate.oneToOne) }
        // GetPaymentIntentId: ALREADY_PAID once the share is paid.
        coEvery { payments.prepare(any(), any()) } answers {
            Result.success(if (paid > 0) ShareToPay.NothingToPay(request.request) else request)
        }
        // Nothing kept from an earlier attempt unless a test keeps a conversion.
        settles.clear()
        coEvery { payments.settleKeptConversions(any(), any()) } returns Result.success(false)
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            if (payFailures > 0) {
                payFailures--
                Result.failure(IllegalStateException("submit failed"))
            } else {
                Result.success(Unit)
            }
        }
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        BottomBarManager.clear()
    }

    /** Loads a vectors case: its amount, and its balances with Dollars held by the test. */
    private fun useCase(name: String): JSONObject {
        val case = fixture.getJSONArray("cases").objects().first { it.getString("name") == name }
        input = case.getJSONObject("input")
        dollarsMicros = input.getJSONArray("balances").objects()
            .firstOrNull { it.getString("id") == DOLLARS }?.getLong("fiat_micros") ?: 0L
        request = ShareToPay.Ready(
            request = mockk(relaxed = true) {
                every { id } returns REQUEST_ID
                every { collection } returns mockk(relaxed = true)
            },
            amount = Fiat(quarks = input.getLong("amount_micros"), currencyCode = CurrencyCode.USD),
            intentId = mockk(relaxed = true),
        )
        return case
    }

    /** The case's plan for [amountMicros], by default its own amount, over the balances as they now stand. */
    private fun planNow(amountMicros: Long = input.getLong("amount_micros")) = planCollectionFunding(
        amountMicros = amountMicros,
        minorDigits = input.getInt("minor_digits"),
        minTopUpMicros = input.getLong("min_top_up_micros"),
        dollarsId = DOLLARS,
        selected = input.optString("selected").takeIf { !input.isNull("selected") },
        lastPaid = input.optString("last_paid").takeIf { !input.isNull("last_paid") },
        balances = input.getJSONArray("balances").objects()
            .map { FundingBalance(it.getString("id"), it.getLong("fiat_micros"), it.getInt("sell_fee_bps")) }
            .filterNot { it.id == DOLLARS } + FundingBalance(DOLLARS, dollarsMicros, 0),
    )

    /** A pay flow on its own scope; a new [CollectionTopUp] and locks stand for a new process. */
    private fun flow(
        topUp: CollectionTopUp = CollectionTopUp(rail, store, tokenCoordinator, CollectionTopUpLocks()),
        fundingInputs: (Fiat, Token) -> CollectionFundingInputs? = { _, _ -> null },
        dispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        composeDraft: (String) -> Unit = {},
    ): RequestPayFlow {
        val scope = CoroutineScope(dispatcher).also(scopes::add)
        return RequestPayFlow(
            scope = scope,
            payments = payments,
            topUp = topUp,
            payer = payer,
            tokenCoordinator = tokenCoordinator,
            transactionController = transactionController,
            exchange = exchange,
            userManager = userManager,
            resources = resources,
            analytics = RecordingAnalytics(),
            openScreen = { screens += it },
            verify = { verifications += it },
            onNothingToPay = { nothingToPay++ },
            onPaid = { paid++ },
            payRetryInterval = Duration.ZERO,
            accessKeyBackup = accessKeyBackup,
            fundingInputs = fundingInputs,
            composeDraft = composeDraft,
        ).also { f -> scope.launch { f.token.collect {} } }
    }

    private fun openSheet(f: RequestPayFlow = flow()): RequestPayFlow = f.also {
        it.start(REQUEST_ID, fund = true)
        assertTrue(it.state.value.open)
    }

    private fun expectedCents(case: JSONObject): Long =
        case.getJSONObject("expected").getLong("top_up_micros") / MICROS_PER_CENT

    /**
     * Frames 1, 2, 4, 7 and 8: Add and Pay orders the case's top-up to the cent ($10.00, $5.00,
     * $5.00, $5.00, $12.04), and the payment runs once its Dollars land, with no second tap.
     */
    @Test
    fun `each section's Add and Pay orders its exact cents and pays once when the Dollars land`() {
        for (name in SECTIONS) {
            setUp()
            rail.orders.clear()
            paid = 0
            val case = useCase(name)
            assertEquals(false, planNow().payableWithoutTopUp, name)
            val f = openSheet()

            f.onAddAndPay()

            assertEquals(listOf(expectedCents(case)), rail.orders, name)
            assertEquals(listOf(true), rail.gateChecks.takeLast(1), name)
            assertEquals(1, paid, name)
            assertTrue(store.topUps.isEmpty(), name)
            rail.gateChecks.clear()
        }
        coVerify(exactly = SECTIONS.size) { payments.pay(any(), Token.usdf, owner, true) }
    }

    @Test
    fun `Finishing Payment shows from Google Pay closing until it's paid`() {
        useCase("s8-short-over-min")
        rail.delivery = CompletableDeferred()
        val f = openSheet()

        f.onAddAndPay()
        assertTrue(f.state.value.finishing)
        assertEquals(0, paid)

        rail.delivery!!.complete(Unit)
        assertEquals(1, paid)
        assertEquals(listOf(1204L), rail.orders)
    }

    /**
     * Access Key spec, "Direct request payments": the payment is flagged in flight before Google Pay
     * opens, and the flag ends once the payment's coroutine does.
     */
    @Test
    fun `Add and Pay flags the payment in flight from before Google Pay until it ends`() {
        useCase("s8-short-over-min")
        rail.googlePay = CompletableDeferred()
        val f = openSheet()

        f.onAddAndPay()
        // Google Pay is open: the flag is already set, and nothing has ended it.
        verify(exactly = 1) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 0) { accessKeyBackup.paymentDidEnd() }

        rail.googlePay!!.complete(Unit)
        assertEquals(1, paid)
        coVerifyOrder {
            accessKeyBackup.paymentDidBegin()
            payments.pay(any(), any(), any(), any())
            accessKeyBackup.paymentDidEnd()
        }
        verify(exactly = 1) { accessKeyBackup.paymentDidEnd() }
    }

    @Test
    fun `Add and Pay ends the flag when Google Pay charges nothing`() {
        useCase("s8-short-over-min")
        rail.payment = TopUpPayment.NotCharged
        val f = openSheet()

        f.onAddAndPay()

        assertEquals(0, paid)
        verify(exactly = 1) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 1) { accessKeyBackup.paymentDidEnd() }
    }

    @Test
    fun `a top-up order that fails ends the flag`() {
        useCase("s8-short-over-min")
        rail.orderFailure = IllegalStateException("no order")
        val f = openSheet()

        f.onAddAndPay()

        verify(exactly = 1) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 1) { accessKeyBackup.paymentDidEnd() }
    }

    @Test
    fun `a top-up that never lands ends the flag`() {
        useCase("s8-short-over-min")
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = openSheet()

        f.onAddAndPay()

        assertEquals(0, paid)
        verify(exactly = 1) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 1) { accessKeyBackup.paymentDidEnd() }
    }

    @Test
    fun `a relaunch that finishes a kept top-up flags it again, and a kill ends the dead flow's flag`() {
        useCase("s7-short-under-min")
        rail.googlePay = CompletableDeferred()
        flow().let(::openSheet).onAddAndPay()
        verify(exactly = 1) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 0) { accessKeyBackup.paymentDidEnd() }

        // The process dies with Google Pay open: the flow's flag ends with its coroutine.
        scopes.forEach { it.cancel() }
        verify(exactly = 1) { accessKeyBackup.paymentDidEnd() }

        openSheet()

        assertEquals(1, paid)
        verify(exactly = 2) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 2) { accessKeyBackup.paymentDidEnd() }
    }

    @Test
    fun `a payment the balance covers flags nothing`() {
        useCase("s8-short-over-min")
        val f = openSheet()
        // Dollars arrive while the short state shows: the replan pays without a top-up.
        dollarsMicros += input.getLong("amount_micros")

        f.onAddAndPay()

        assertEquals(1, paid)
        verify(exactly = 0) { accessKeyBackup.paymentDidBegin() }
    }

    /** Recovery 1: killed with Google Pay open, the relaunch waits on the kept top-up and pays once. */
    @Test
    fun `process death between Google Pay and pay - the relaunch waits on the top-up, pays once and orders nothing`() {
        useCase("s7-short-under-min")
        rail.googlePay = CompletableDeferred()
        flow().let(::openSheet).onAddAndPay()
        assertEquals(listOf(500L), rail.orders)
        assertTrue(store.topUps.isNotEmpty(), "kept before Google Pay opened")

        // The process dies; Coinbase still has the authorized order.
        scopes.forEach { it.cancel() }
        assertEquals(0, paid)

        val relaunched = openSheet()

        assertEquals(listOf(500L), rail.orders)
        assertEquals(1, paid)
        assertTrue(store.topUps.isEmpty())
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
        assertTrue(relaunched.state.value.open)
    }

    /** Recovery 2: a second tap, here and on another screen, waits on the first top-up. */
    @Test
    fun `a second tap while Google Pay is open orders nothing, here or on another screen`() {
        useCase("s4-add-then-pay")
        rail.googlePay = CompletableDeferred()
        val topUp = CollectionTopUp(rail, store, tokenCoordinator, CollectionTopUpLocks())
        val chat = openSheet(flow(topUp))
        chat.onAddAndPay()
        chat.onAddAndPay()

        val details = openSheet(flow(topUp))
        assertTrue(details.state.value.finishing, "the other screen waits on the kept top-up")
        details.onAddAndPay()

        rail.googlePay!!.complete(Unit)

        assertEquals(listOf(500L), rail.orders)
        assertEquals(1, paid)
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
        assertEquals(1, nothingToPay, "the other screen refetches and finds it paid")
    }

    /** Recovery 3: the Dollars stay when the payment fails, and the retry charges nothing. */
    /** The swipe that retries a payment from the Dollars a top-up left is a payment in flight too. */
    @Test
    fun `the retry swipe after a failed payment flags a second payment in flight and ends it`() {
        useCase("s7-short-under-min")
        payFailures = FAILS_EVERY_ATTEMPT
        val f = openSheet()
        f.onAddAndPay()
        verify(exactly = 1) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 1) { accessKeyBackup.paymentDidEnd() }

        f.confirm()

        assertEquals(1, paid)
        verify(exactly = 2) { accessKeyBackup.paymentDidBegin() }
        verify(exactly = 2) { accessKeyBackup.paymentDidEnd() }
    }

    @Test
    fun `a payment failing after the top-up keeps the Dollars and the retry charges nothing`() {
        useCase("s7-short-under-min")
        payFailures = FAILS_EVERY_ATTEMPT
        val f = openSheet()

        f.onAddAndPay()
        assertEquals(0, paid)
        assertEquals(11_000_000L, dollarsMicros, "the $5.00 stays in Dollars")
        assertTrue(planNow().payableWithoutTopUp)

        f.confirm()

        assertEquals(1, paid)
        assertEquals(listOf(500L), rail.orders)
        coVerify(exactly = FAILS_EVERY_ATTEMPT + 1) { payments.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a retry through Add and Pay after the top-up pays from the Dollars and orders nothing`() {
        useCase("s7-short-under-min")
        payFailures = FAILS_EVERY_ATTEMPT
        val f = openSheet()
        f.onAddAndPay()

        f.onAddAndPay()

        assertEquals(1, paid)
        assertEquals(listOf(500L), rail.orders)
    }

    /**
     * A payment that fails right after the Dollars land, as one sent before the server sees them
     * can, is tried again in Finishing Payment: no error, and no second swipe.
     */
    @Test
    fun `a payment failing right after the Dollars land retries itself and pays with no swipe`() {
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        useCase("s7-short-under-min")
        payFailures = 1
        var finishingAtRetry: Boolean? = null
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            if (payFailures > 0) {
                payFailures--
                Result.failure(IllegalStateException("submit failed"))
            } else {
                finishingAtRetry = flowUnderTest.state.value.finishing
                Result.success(Unit)
            }
        }
        val f = openSheet().also { flowUnderTest = it }

        f.onAddAndPay()

        assertEquals(1, paid)
        assertEquals(true, finishingAtRetry, "the retry runs in Finishing Payment")
        assertTrue(BottomBarManager.messages.value.isEmpty(), "no error shows, was ${BottomBarManager.messages.value}")
        assertEquals(listOf(500L), rail.orders)
        coVerify(exactly = 2) { payments.pay(any(), any(), any(), any()) }
    }

    /** Each retry asks for the intent id first, so it pays under the same one and only one can land. */
    @Test
    fun `each retry after the top-up asks for the intent id before it pays`() {
        useCase("s7-short-under-min")
        payFailures = FAILS_EVERY_ATTEMPT
        val f = openSheet()

        f.onAddAndPay()

        coVerifyOrder {
            repeat(PAY_RETRIES_AFTER_TOP_UP) {
                payments.pay(any(), any(), any(), any())
                payments.prepare(any(), any())
            }
            payments.pay(any(), any(), any(), any())
        }
    }

    /** Once the retries run out, the error shows once and the sheet waits for a swipe. */
    @Test
    fun `a payment that keeps failing after the top-up shows one error once the retries run out`() {
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        useCase("s7-short-under-min")
        payFailures = FAILS_EVERY_ATTEMPT
        val f = openSheet()

        f.onAddAndPay()

        assertEquals(0, paid)
        coVerify(exactly = FAILS_EVERY_ATTEMPT) { payments.pay(any(), any(), any(), any()) }
        assertEquals("string ${R.string.error_title_cashFailedToSend}", BottomBarManager.messages.value.single().title)
        val state = f.state.value
        assertTrue(state.open && !state.finishing && state.progress.isIdle, "the sheet, unlocked, was $state")
    }

    /** The reported path: Pay on a request whose kept top-up has landed retries the payment itself. */
    @Test
    fun `Pay on a kept top-up that already landed retries a failed payment with no swipe`() {
        useCase("s7-short-under-min")
        rail.googlePay = CompletableDeferred()
        flow().let(::openSheet).onAddAndPay()
        assertTrue(store.topUps.isNotEmpty())
        // The app stopped waiting before the Dollars landed; they land afterwards.
        scopes.forEach { it.cancel() }
        dollarsMicros += 5_000_000
        payFailures = 1

        val f = openSheet()

        assertEquals(1, paid)
        assertEquals(listOf(500L), rail.orders)
        assertTrue(store.topUps.isEmpty())
        coVerify(exactly = 2) { payments.pay(any(), any(), any(), any()) }
        assertTrue(f.state.value.open)
    }

    /** Recovery 3 and 5: the failed payment refetches before any retry, and ALREADY_PAID stops it. */
    @Test
    fun `a payment failing after the top-up refetches first, and ALREADY_PAID stops the retry`() {
        useCase("s7-short-under-min")
        var failed = false
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            failed = true
            Result.failure(IllegalStateException("submit failed"))
        }
        // The submit landed after all, or someone else paid: the refetch reports ALREADY_PAID.
        coEvery { payments.prepare(any(), any()) } answers {
            Result.success(if (failed) ShareToPay.NothingToPay(request.request) else request)
        }
        val f = openSheet()

        f.onAddAndPay()

        coVerifyOrder {
            payments.pay(any(), any(), any(), any())
            payments.prepare(any(), any())
        }
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
        assertEquals(listOf(500L), rail.orders)
        assertEquals(11_000_000L, dollarsMicros, "the $5.00 stays in Dollars")
        assertEquals(false, f.state.value.open)
    }

    /**
     * Pay step 4: Finishing Payment ends when the payment after the Dollars land isn't confirmed,
     * even while the server stays silent, and the next tap asks first and stops if it landed.
     */
    @Test
    fun `a payment not confirmed after the Dollars land ends Finishing Payment, and the next tap stops if it landed`() {
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        useCase("s8-short-over-min")
        rail.delivery = CompletableDeferred()
        var silent = false
        var landed = false
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            silent = true
            Result.failure(PaymentNotConfirmed())
        }
        coEvery { payments.prepare(any(), any()) } coAnswers {
            if (silent) awaitCancellation()
            Result.success(if (landed) ShareToPay.NothingToPay(request.request) else request)
        }
        val f = openSheet()
        f.onAddAndPay()
        assertTrue(f.state.value.finishing)

        rail.delivery!!.complete(Unit)

        assertEquals(false, f.state.value.finishing)
        assertTrue(f.state.value.progress.isIdle, "the sheet can be left")
        val shown = BottomBarManager.messages.value.single()
        assertEquals("string ${R.string.error_title_paymentNotConfirmed}", shown.title)
        assertEquals("string ${R.string.error_description_paymentNotConfirmed}", shown.subtitle)
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }

        // The payment landed after all, and the server answers again.
        silent = false
        landed = true
        f.confirm()

        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
        assertEquals(listOf(1204L), rail.orders)
        assertEquals(1, nothingToPay)
        assertEquals(false, f.state.value.open)
    }

    /**
     * A refetch for a top-up isn't the swipe's ask: after a failed payment, a top-up closed in
     * Google Pay leaves the next swipe asking for the intent id before it pays.
     */
    @Test
    fun `after a failed payment, a top-up closed in Google Pay still leaves the next swipe asking first`() {
        useCase("s7-short-under-min")
        payFailures = FAILS_EVERY_ATTEMPT
        var asks = 0
        coEvery { payments.prepare(any(), any()) } answers {
            asks++
            Result.success(request)
        }
        val f = openSheet()
        f.onAddAndPay()
        assertEquals(0, paid)

        // The Dollars went elsewhere, so the next tap tops up again, and Google Pay is closed.
        dollarsMicros -= 5_000_000
        rail.payment = TopUpPayment.NotCharged
        f.onAddAndPay()
        assertEquals(listOf(500L, 500L), rail.orders)
        assertTrue(f.state.value.progress.isIdle)

        // Dollars back: the swipe pays, and asks first.
        dollarsMicros += 5_000_000
        val before = asks
        f.confirm()

        assertEquals(before + 1, asks)
        assertEquals(1, paid)
        coVerify(exactly = FAILS_EVERY_ATTEMPT + 1) { payments.pay(any(), any(), any(), any()) }
    }

    /**
     * A swipe the balances no longer cover shows the short state; its balance refresh runs outside
     * the request's lock, so a server that doesn't answer it can't hold the next tap.
     */
    @Test
    fun `a short swipe whose balance refresh never answers leaves Add and Pay free to run`() {
        useCase("s7-short-under-min")
        dollarsMicros += 5_000_000
        var refreshHangs = false
        coEvery { tokenCoordinator.update() } coAnswers {
            if (refreshHangs) {
                refreshHangs = false
                awaitCancellation()
            }
        }
        var shortOnce = true
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            if (shortOnce) {
                shortOnce = false
                // The Dollars went elsewhere after the sheet planned.
                dollarsMicros -= 5_000_000
                refreshHangs = true
                Result.failure(CollectionFundingError.Short(planNow()))
            } else {
                Result.success(Unit)
            }
        }
        val f = openSheet()
        f.confirm()
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(0, paid)

        f.onAddAndPay()

        assertEquals(listOf(500L), rail.orders)
        assertEquals(1, paid)
    }

    /** Recovery 4: a short delivery replans from the balances and asks before any further top-up. */
    @Test
    fun `a short delivery shows the short state again and asks before a further top-up`() {
        useCase("s8-short-over-min")
        rail.deliverMicros = 5_000_000L
        val f = openSheet()

        f.onAddAndPay()

        assertEquals(listOf(1204L), rail.orders)
        assertEquals(0, paid)
        assertTrue(store.topUps.isEmpty())
        assertTrue(f.state.value.open)
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(false, f.state.value.finishing)
        val replan = planNow()
        assertEquals(false, replan.payableWithoutTopUp)
        assertEquals(1, rail.orders.size, "nothing more is ordered without a tap")

        rail.deliverMicros = null
        f.onAddAndPay()

        assertEquals(listOf(1204L, replan.topUpMicros / MICROS_PER_CENT), rail.orders)
        assertEquals(1, paid)
    }

    /** Recovery 5: GetPaymentIntentId runs again after the top-up, and ALREADY_PAID stops the pay. */
    @Test
    fun `paid by someone else while the top-up landed - the Dollars stay and nothing is paid`() {
        useCase("s4-add-then-pay")
        rail.delivery = CompletableDeferred()
        val f = openSheet()
        f.onAddAndPay()
        // Another device paid this share meanwhile.
        coEvery { payments.prepare(any(), any()) } returns Result.success(ShareToPay.NothingToPay(request.request))

        rail.delivery!!.complete(Unit)

        assertEquals(0, paid)
        assertEquals(1, nothingToPay)
        assertEquals(11_000_000L, dollarsMicros)
        coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
        assertEquals(false, f.state.value.open)
    }

    @Test
    fun `the send limit is checked before ordering`() {
        useCase("s8-short-over-min")
        val limit = mockk<SendLimit>(relaxed = true) { every { nextTransaction } returns 1.0 }
        every { transactionController.limits } returns MutableStateFlow<Limits?>(
            mockk<Limits>(relaxed = true) { every { sendLimitFor(any()) } returns limit },
        )
        val f = openSheet()

        f.onAddAndPay()

        assertTrue(rail.orders.isEmpty())
        assertTrue(store.topUps.isEmpty())
    }

    /**
     * The limit is known only after the order went out, or tightens while it lands: the funded pay
     * checks it again, so a payment the server would refuse is never sent, and the payer is told once.
     */
    @Test
    fun `a send limit that appears while the top-up lands pays nothing and alerts once`() {
        useCase("s4-add-then-pay")
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        rail.delivery = CompletableDeferred()
        val f = openSheet()
        f.onAddAndPay()
        assertEquals(1, rail.orders.size)
        val limit = mockk<SendLimit>(relaxed = true) { every { nextTransaction } returns 1.0 }
        every { transactionController.limits } returns MutableStateFlow<Limits?>(
            mockk<Limits>(relaxed = true) { every { sendLimitFor(any()) } returns limit },
        )

        rail.delivery!!.complete(Unit)

        assertEquals(0, paid)
        coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
        assertEquals(1, BottomBarManager.messages.value.size, "one Transaction Limit Reached alert")
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(false, f.state.value.finishing)
    }

    @Test
    fun `a Google Pay gate keeps nothing and orders nothing`() {
        useCase("s4-add-then-pay")
        rail.orderFailure = CollectionTopUpBlocked(TopUpBlock.GooglePayNotSupported)
        val f = openSheet()

        f.onAddAndPay()

        assertTrue(rail.orders.isEmpty())
        assertTrue(store.topUps.isEmpty())
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(0, paid)
    }

    @Test
    fun `closing Google Pay before paying keeps nothing, and the next tap orders again`() {
        useCase("s4-add-then-pay")
        rail.payment = TopUpPayment.NotCharged
        val f = openSheet()

        f.onAddAndPay()
        assertTrue(store.topUps.isEmpty())
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(0, paid)

        rail.payment = TopUpPayment.Succeeded
        f.onAddAndPay()

        assertEquals(listOf(500L, 500L), rail.orders)
        assertEquals(1, paid)
    }

    /**
     * Coinbase asks for a verified phone or email before the order. The payment waits through the
     * check: the sheet hides while it is up, comes back once it passes, and Add and Pay runs again
     * without a second tap.
     */
    @Test
    fun `a verification Coinbase asks for brings the sheet back and pays once it passes`() {
        useCase("s4-add-then-pay")
        rail.orderFailure = CollectionTopUpBlocked(TopUpBlock.Verification(phone = true, email = true))
        val f = openSheet()

        f.onAddAndPay()

        assertEquals(1, verifications.size)
        assertTrue(verifications.single().includePhone && verifications.single().includeEmail)
        assertTrue(screens.isEmpty(), "verification opens for a result, not as a plain screen")
        assertEquals(false, f.state.value.open, "the sheet hides while verification is up")
        assertTrue(f.state.value.funding, "the payment is kept")
        assertEquals(0, paid)

        rail.orderFailure = null
        f.onVerified(verified = true)

        assertEquals(listOf(500L), rail.orders)
        assertEquals(1, paid)
        assertTrue(f.state.value.open && f.state.value.progress.success, "the sheet holds the checkmark")
    }

    @Test
    fun `backing out of a verification Coinbase asks for closes the sheet and orders nothing`() {
        useCase("s4-add-then-pay")
        rail.orderFailure = CollectionTopUpBlocked(TopUpBlock.Verification(phone = true, email = false))
        val f = openSheet()
        f.onAddAndPay()
        rail.orderFailure = null

        f.onVerified(verified = false)

        assertTrue(rail.orders.isEmpty())
        assertEquals(0, paid)
        assertEquals(false, f.state.value.open)
        assertEquals(false, f.state.value.funding)

        // A result arriving late for a sheet that has gone does nothing.
        f.onVerified(verified = true)
        assertTrue(rail.orders.isEmpty())
    }

    @Test
    fun `a verification the Request screen's Pay ran into resumes its top-up once it passes`() {
        val case = useCase("s1-no-balance")
        rail.orderFailure = CollectionTopUpBlocked(TopUpBlock.Verification(phone = false, email = true))
        val f = flow()

        tapRequestScreenPay(f)

        assertEquals(1, verifications.size)
        assertEquals(false, f.state.value.open)
        assertEquals(0, paid)

        rail.orderFailure = null
        f.onVerified(verified = true)

        assertEquals(listOf(expectedCents(case)), rail.orders)
        assertEquals(1, paid)
        assertTrue(f.state.value.open && f.state.value.progress.success, "the sheet holds the checkmark")
    }

    /**
     * An earlier attempt kept a conversion into Dollars that lands [micros] once settled; later
     * settles find nothing kept.
     */
    private fun keepConversionLanding(micros: Long) {
        coEvery { payments.settleKeptConversions(any(), any()) } answers {
            settles += rail.orders.size
            if (settles.size == 1) dollarsMicros += micros
            Result.success(settles.size == 1)
        }
    }

    /** Recovery 3: the kept conversion settles before anything is ordered. */
    @Test
    fun `a retry settles a kept conversion before ordering a top-up the conversion leaves unchanged`() {
        useCase("s7-short-under-min")
        // $1.00 more in Dollars still leaves the payment short by less than the $5.00 minimum.
        keepConversionLanding(1_000_000L)
        val f = openSheet()

        f.onAddAndPay()

        assertEquals(listOf(0), settles, "settled once, before any order")
        assertEquals(listOf(500L), rail.orders)
        assertEquals(1, paid)
    }

    /** Recovery 3, outcome 3: the settled conversion covers the payment, so Google Pay never opens. */
    @Test
    fun `a kept conversion that covers the payment once settled pays with no top-up`() {
        useCase("s4-add-then-pay")
        keepConversionLanding(4_000_000L)
        val f = openSheet()

        f.onAddAndPay()

        assertTrue(rail.orders.isEmpty(), "nothing ordered")
        assertEquals(1, paid)
        coVerify(exactly = 1) { payments.pay(any(), Token.usdf, owner, true) }
    }

    /**
     * Recovery 3, outcome 4: the settled conversion changes the top-up from the $12.04 the user saw,
     * so the short state asks again, and the next tap orders the new amount.
     */
    @Test
    fun `a kept conversion that changes the top-up shows the short state, and the next tap orders the new amount`() {
        val case = useCase("s8-short-over-min")
        assertEquals(1204L, expectedCents(case))
        keepConversionLanding(2_000_000L)
        val f = openSheet()
        CoroutineScope(Dispatchers.Unconfined).also(scopes::add).launch { f.plan.collect {} }
        assertEquals(1204L, assertNotNull(f.plan.value).topUpMicros / MICROS_PER_CENT, "the short state before")

        f.onAddAndPay()

        assertTrue(rail.orders.isEmpty(), "nothing ordered at the amount seen before the conversion settled")
        assertEquals(0, paid)
        assertTrue(f.state.value.open)
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(false, f.state.value.finishing)
        val replanned = planNow().topUpMicros / MICROS_PER_CENT
        assertEquals(1004L, replanned)
        assertEquals(replanned, assertNotNull(f.plan.value).topUpMicros / MICROS_PER_CENT, "the short state draws the new top-up")

        f.onAddAndPay()

        assertEquals(listOf(replanned), rail.orders, "sized from the balances after the conversion")
        assertEquals(1, paid)
    }

    /** Outcome 4 from the Request screen, which has no short state: the sheet opens on it. */
    @Test
    fun `a kept conversion that changes the Request screen's top-up opens the sheet's short state`() {
        useCase("s1-no-balance")
        keepConversionLanding(3_000_000L)
        val f = flow()

        tapRequestScreenPay(f)

        assertTrue(rail.orders.isEmpty())
        assertEquals(0, paid)
        assertTrue(f.state.value.open)
        assertEquals(false, f.state.value.direct)
        assertTrue(f.state.value.progress.isIdle)
    }

    /**
     * Outcome 5: a kept conversion still unsettled orders nothing and says so; any other failure to
     * settle orders nothing either.
     */
    @Test
    fun `a kept conversion that won't settle orders nothing and says why`() {
        val outcomes = listOf(
            CollectionFundingError.ConversionPending() to
                (R.string.error_title_collectionConversionPending to R.string.error_description_collectionConversionPending),
            IllegalStateException("offline") to
                (R.string.error_title_cashFailedToSend to R.string.error_description_cashFailedToSend),
        )
        for ((cause, strings) in outcomes) {
            setUp()
            every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
            useCase("s7-short-under-min")
            coEvery { payments.settleKeptConversions(any(), any()) } returns Result.failure(cause)
            val f = openSheet()

            f.onAddAndPay()

            assertTrue(rail.orders.isEmpty(), "$cause")
            assertEquals(0, paid, "$cause")
            coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
            assertTrue(f.state.value.open, "$cause")
            assertTrue(f.state.value.progress.isIdle, "$cause")
            val shown = BottomBarManager.messages.value.single()
            assertEquals("string ${strings.first}", shown.title, "$cause")
            assertEquals("string ${strings.second}", shown.subtitle, "$cause")
        }
    }

    /** The Request screen's Pay, which tops up without the sheet when nothing funds the collection. */
    private fun tapRequestScreenPay(f: RequestPayFlow) = f.start(REQUEST_ID, fund = true, direct = true)

    private fun directPayNow(f: RequestPayFlow): CollectionDirectPayUi? = runBlocking {
        f.directPay(flowOf(request.amount)).first()
    }

    /**
     * Sections 1 and 2: no balance funds it, so the Request screen's button is the top-up. It
     * orders the case's cents ($10.00, $5.00) with Google Pay over the Request screen and no
     * sheet, then pays once the Dollars land, the sheet up from the charge on.
     */
    @Test
    fun `sections 1 and 2 - the Request screen's Pay opens Google Pay with no sheet, then pays in the sheet`() {
        for (name in listOf("s1-no-balance", "s2-min-top-up")) {
            setUp()
            rail.orders.clear()
            paid = 0
            val case = useCase(name)
            rail.googlePay = CompletableDeferred()
            val f = flow()

            tapRequestScreenPay(f)

            assertEquals(listOf(expectedCents(case)), rail.orders, name)
            assertEquals(false, f.state.value.open, "$name: Google Pay opens over the Request screen")
            assertTrue(f.state.value.direct, name)
            assertTrue(f.state.value.progress.loading, "$name: the button spins")

            rail.googlePay!!.complete(Unit)

            assertEquals(1, paid, name)
            assertTrue(f.state.value.open && f.state.value.progress.success, "$name: the sheet holds the checkmark")
            assertTrue(store.topUps.isEmpty(), name)
            assertTrue(screens.isEmpty(), name)
        }
        coVerify(exactly = 2) { payments.pay(any(), Token.usdf, owner, true) }
    }

    /** Sections 4, 7 and 8: a balance funds part of it, so Pay opens the sheet and orders nothing. */
    @Test
    fun `sections 4, 7 and 8 - the Request screen's Pay opens the sheet`() {
        for (name in listOf("s4-add-then-pay", "s7-short-under-min", "s8-short-over-min")) {
            setUp()
            useCase(name)
            val f = flow()

            tapRequestScreenPay(f)

            assertTrue(f.state.value.open, name)
            assertEquals(false, f.state.value.direct, name)
            assertTrue(f.state.value.progress.isIdle, name)
            assertTrue(rail.orders.isEmpty(), name)
            assertEquals(null, directPayNow(f), "$name: the button reads Pay and opens the sheet")
        }
    }

    /** Frames 1.1 and 2.1: "Pay $10.00" when the top-up is the amount, else the Add and Pay label. */
    @Test
    fun `the Request screen's label is Pay for section 1 and Add and Pay for section 2`() {
        useCase("s1-no-balance")
        assertEquals(CollectionDirectPayUi(), directPayNow(flow()))

        useCase("s2-min-top-up")
        val two = directPayNow(flow())
        assertTrue(two?.button != null && two.footnote != null, "section 2 adds the minimum: $two")
    }

    /**
     * With the onramp off the tap opens Select Payment Method, so the button reads "Pay" and the
     * Google Pay minimum footnote is not drawn: neither describes a top-up the payer can't make.
     */
    @Test
    fun `with the onramp off the Request screen's label is Pay with no top-up footnote`() {
        for (name in listOf("s1-no-balance", "s2-min-top-up")) {
            setUp()
            useCase(name)
            every { payer.onRampIsOff() } returns true

            assertEquals(null, directPayNow(flow()), "$name: no Add and Pay label or footnote")
        }
    }

    /** A cold start draws the Google Pay label before the flags load; it must follow them to "Pay". */
    @Test
    fun `the Request screen's label follows the onramp flags when they resolve`() {
        useCase("s1-no-balance")
        every { payer.onRampIsOff() } returns false
        val changes = MutableSharedFlow<Boolean>()
        every { payer.onRampIsOffChanges() } returns changes
        val f = flow()
        val seen = mutableListOf<CollectionDirectPayUi?>()

        runBlocking {
            val job = launch(Dispatchers.Unconfined) { f.directPay(flowOf(request.amount)).toList(seen) }
            every { payer.onRampIsOff() } returns true
            changes.emit(true)
            job.cancel()
        }

        assertEquals(listOf(CollectionDirectPayUi(), null), seen)
    }

    @Test
    fun `a balance that arrived after the label was drawn opens the sheet instead`() {
        useCase("s1-no-balance")
        val f = flow()
        assertEquals(CollectionDirectPayUi(), directPayNow(f))
        // $5.00 lands in Dollars before the tap: it now funds half, so the sheet asks first.
        dollarsMicros = 5_000_000L

        tapRequestScreenPay(f)

        assertTrue(f.state.value.open)
        assertEquals(false, f.state.value.direct)
        assertTrue(rail.orders.isEmpty())
        assertEquals(null, directPayNow(f))
    }

    /** Recovery 2 from the Request screen: taps while Google Pay is up order nothing more. */
    @Test
    fun `taps on the Request screen's Pay while Google Pay is open order nothing more`() {
        useCase("s1-no-balance")
        rail.googlePay = CompletableDeferred()
        val topUp = CollectionTopUp(rail, store, tokenCoordinator, CollectionTopUpLocks())
        val details = flow(topUp)
        tapRequestScreenPay(details)
        tapRequestScreenPay(details)
        details.onAddAndPay()

        // The chat's deck Pay on the same request waits on the kept top-up.
        val chat = openSheet(flow(topUp))
        assertTrue(chat.state.value.finishing)

        rail.googlePay!!.complete(Unit)

        assertEquals(listOf(1000L), rail.orders)
        assertEquals(1, paid)
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
    }

    /**
     * "Finishing Payment" is a state of the pay sheet on every entry: the sheet is up and locked
     * in it, and no screen opened for it.
     */
    private fun assertFinishingInTheSheet(f: RequestPayFlow, entry: String) {
        val state = f.state.value
        assertTrue(state.open && state.finishing, "$entry: Finishing Payment in the sheet, was $state")
        assertTrue(state.progress.loading, "$entry: the sheet is locked")
        assertTrue(screens.isEmpty(), "$entry: no screen opened, was $screens")
        assertEquals(0, paid, entry)
    }

    /** Frame 1.3: the Request screen's Pay, with no balance, shows Finishing Payment in the sheet. */
    @Test
    fun `1_3 - the Request screen's Pay shows Finishing Payment in the sheet while the Dollars land`() {
        useCase("s1-no-balance")
        rail.delivery = CompletableDeferred()
        val f = flow()

        tapRequestScreenPay(f)
        assertFinishingInTheSheet(f, "section 1")
        assertTrue(f.state.value.direct, "the Request screen's button started it")

        rail.delivery!!.complete(Unit)
        assertEquals(1, paid)
    }

    /** Section 2: the Request screen's Add and Pay, under the minimum, shows Finishing Payment in the sheet. */
    @Test
    fun `2 - the Request screen's Add and Pay shows Finishing Payment in the sheet while the Dollars land`() {
        useCase("s2-min-top-up")
        rail.delivery = CompletableDeferred()
        val f = flow()

        tapRequestScreenPay(f)
        assertFinishingInTheSheet(f, "section 2")
        assertEquals(listOf(500L), rail.orders)

        rail.delivery!!.complete(Unit)
        assertEquals(1, paid)
    }

    /** Frames 4.4, 7.5 and 8.4: the sheet's own Add and Pay shows Finishing Payment in the same sheet. */
    @Test
    fun `4_4, 7_5 and 8_4 - the sheet's Add and Pay shows Finishing Payment in the same sheet`() {
        for (name in listOf("s4-add-then-pay", "s7-short-under-min", "s8-short-over-min")) {
            setUp()
            paid = 0
            useCase(name)
            rail.delivery = CompletableDeferred()
            val f = flow()
            tapRequestScreenPay(f)
            assertTrue(f.state.value.open, "$name: a balance funds part, so Pay opens the sheet")

            f.onAddAndPay()
            assertFinishingInTheSheet(f, name)

            rail.delivery!!.complete(Unit)
            assertEquals(1, paid, name)
        }
    }

    /** Recovery 1: Pay on the Request screen with a top-up kept opens the sheet straight in Finishing Payment. */
    @Test
    fun `a Pay with a kept top-up from the Request screen opens the sheet in Finishing Payment`() {
        useCase("s2-min-top-up")
        rail.googlePay = CompletableDeferred()
        tapRequestScreenPay(flow())
        assertTrue(store.topUps.isNotEmpty(), "kept before Google Pay opened")
        scopes.forEach { it.cancel() }
        rail.delivery = CompletableDeferred()

        val relaunched = flow()
        tapRequestScreenPay(relaunched)
        assertFinishingInTheSheet(relaunched, "kept top-up")

        rail.delivery!!.complete(Unit)
        assertEquals(listOf(500L), rail.orders)
        assertEquals(1, paid)
    }

    /** Frame 1.3 to 3.3: Finishing Payment, the checkmark held in the same sheet, then the sheet closes. */
    @Test
    fun `the sheet holds the checkmark once the Request screen's payment lands, then closes`() {
        useCase("s1-no-balance")
        val f = flow()

        tapRequestScreenPay(f)

        assertEquals(1, paid)
        val held = f.state.value
        assertTrue(held.open && held.progress.success && !held.finishing, "the checkmark in the sheet, was $held")
        runBlocking { withTimeout(5_000) { f.state.first { !it.open } } }
        assertTrue(screens.isEmpty())
    }

    /**
     * Frame 3.3: the checkmark draws the plan it paid with. Section 1's payment spends the Dollars
     * it added, and a replan from what is left would put "You're $10.00 Short" under the checkmark.
     */
    @Test
    fun `1_3 to 3_3 - the checkmark draws the plan it paid with, not the balance the payment left`() {
        useCase("s1-no-balance")
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            dollarsMicros -= request.amount.quarks
            Result.success(Unit)
        }
        val f = flow()
        CoroutineScope(Dispatchers.Unconfined).also(scopes::add).launch { f.fundingUi.collect {} }

        tapRequestScreenPay(f)

        assertTrue(f.state.value.progress.success, "the checkmark, was ${f.state.value}")
        assertEquals(0L, dollarsMicros, "the payment spent the Dollars")
        assertNull(assertNotNull(f.fundingUi.value).short, "no short line under the checkmark")
        assertTrue(f.state.value.open, "in the sheet")
    }

    /**
     * The plan held for the checkmark ends with the sheet: the next collection's sheet draws its own
     * plan over the balances the payment left, not the one the last payment paid with.
     */
    @Test
    fun `the next collection's sheet draws its own plan, not the one the last payment held`() {
        useCase("s1-no-balance")
        every { payments.planCollection(any(), any()) } answers { planNow(firstArg<Fiat>().quarks) }
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            dollarsMicros -= firstArg<ShareToPay.Ready>().amount.quarks
            Result.success(Unit)
        }
        val next = ShareToPay.Ready(
            request = mockk(relaxed = true) {
                every { id } returns OTHER_REQUEST_ID
                every { collection } returns mockk(relaxed = true)
            },
            amount = Fiat(quarks = 4_000_000L, currencyCode = CurrencyCode.USD),
            intentId = mockk(relaxed = true),
        )
        coEvery { payments.prepare(OTHER_REQUEST_ID, any()) } returns Result.success(next)
        val f = flow()
        CoroutineScope(Dispatchers.Unconfined).also(scopes::add).launch { f.fundingUi.collect {} }

        tapRequestScreenPay(f)

        assertTrue(f.state.value.progress.success, "the checkmark, was ${f.state.value}")
        val held = assertNotNull(f.plan.value, "the plan under the checkmark")
        assertTrue(held.payableWithoutTopUp, "the checkmark draws the plan it paid with, was $held")
        f.start(OTHER_REQUEST_ID, fund = true)
        assertEquals(REQUEST_ID, f.state.value.requestId, "no second sheet during the hold")
        runBlocking { withTimeout(5_000) { f.state.first { !it.open } } }

        f.start(OTHER_REQUEST_ID, fund = true)

        assertTrue(f.state.value.open, "the next collection's sheet, was ${f.state.value}")
        assertEquals(OTHER_REQUEST_ID, f.state.value.requestId)
        assertEquals(0, nothingToPay)
        val live = planNow(next.amount.quarks)
        assertEquals(false, live.payableWithoutTopUp, "the Dollars were spent, so the next one is short")
        // The hold's delay releases on another thread, so read the plan once it settles. A held
        // plan that outlived the sheet never settles to [live] and is what the assert reports.
        val drawn = runBlocking { withTimeoutOrNull(5_000) { f.plan.first { it == live } } } ?: f.plan.value
        assertEquals(live, drawn, "the next collection's plan over the balances left")
        assertNotEquals(held, drawn)
        val ui = runBlocking { withTimeoutOrNull(5_000) { f.fundingUi.first { it?.short != null } } } ?: f.fundingUi.value
        assertNotNull(assertNotNull(ui).short, "its short line")
    }

    /** Pay step 4: the 60 s deadline unlocks the sheet on "Payment Not Confirmed"; it doesn't close. */
    @Test
    fun `a payment not confirmed after the Request screen's top-up leaves the sheet up and unlocked`() {
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        useCase("s1-no-balance")
        coEvery { payments.pay(any(), any(), any(), any()) } returns Result.failure(PaymentNotConfirmed())
        val f = flow()

        tapRequestScreenPay(f)

        val state = f.state.value
        assertTrue(state.open && !state.finishing, "the sheet stays up, out of Finishing Payment, was $state")
        assertTrue(state.progress.isIdle, "the sheet can be left")
        assertEquals("string ${R.string.error_title_paymentNotConfirmed}", BottomBarManager.messages.value.single().title)
    }

    /** A failed payment after the Request screen's top-up stays in the sheet, and its retry pays from the Dollars. */
    @Test
    fun `a payment failing after the Request screen's top-up leaves the sheet up, and the retry charges nothing`() {
        useCase("s1-no-balance")
        payFailures = FAILS_EVERY_ATTEMPT
        val f = flow()

        tapRequestScreenPay(f)

        val state = f.state.value
        assertTrue(state.open && !state.finishing && state.progress.isIdle, "the sheet, unlocked, was $state")
        assertEquals(false, state.direct, "a later stop from this sheet leaves it up")

        f.confirm()

        assertEquals(listOf(1000L), rail.orders)
        assertEquals(1, paid)
    }

    /** No short state for sections 1 and 2: a top-up that won't land closes the sheet back to the Request screen's button. */
    @Test
    fun `a top-up still pending after the Request screen's Pay closes the sheet back to the button`() {
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        useCase("s1-no-balance")
        rail.delivery = CompletableDeferred()
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = flow()
        tapRequestScreenPay(f)
        assertFinishingInTheSheet(f, "section 1")

        rail.delivery!!.complete(Unit)

        val state = f.state.value
        assertTrue(!state.open && !state.finishing && state.progress.isIdle, "back to the button, was $state")
        assertEquals("string ${R.string.error_title_collectionTopUpPending}", BottomBarManager.messages.value.single().title)
        assertEquals(0, paid)
    }

    /** Recovery 1 from the Request screen: the relaunch's tap, or the deck's Pay, waits in the sheet and pays once. */
    @Test
    fun `process death after the Request screen's top-up - the next Pay waits on it in the sheet and orders nothing`() {
        for (reopen in listOf("request screen", "deck")) {
            setUp()
            rail.orders.clear()
            store.topUps.clear()
            paid = 0
            useCase("s2-min-top-up")
            rail.googlePay = CompletableDeferred()
            tapRequestScreenPay(flow())
            assertTrue(store.topUps.isNotEmpty(), "$reopen: kept before Google Pay opened")
            scopes.forEach { it.cancel() }

            val relaunched = flow()
            if (reopen == "deck") openSheet(relaunched) else tapRequestScreenPay(relaunched)

            assertEquals(listOf(500L), rail.orders, reopen)
            assertEquals(1, paid, reopen)
            assertTrue(store.topUps.isEmpty(), reopen)
            assertTrue(relaunched.state.value.open && relaunched.state.value.progress.success, "$reopen: the checkmark in the sheet")
            assertTrue(screens.isEmpty(), reopen)
        }
    }

    /** Recovery 4 from the Request screen: still short after the Dollars land, the sheet asks. */
    @Test
    fun `a short delivery from the Request screen opens the sheet's short state`() {
        useCase("s1-no-balance")
        rail.deliverMicros = 4_000_000L
        val f = flow()

        tapRequestScreenPay(f)

        assertEquals(listOf(1000L), rail.orders)
        assertEquals(0, paid)
        assertTrue(f.state.value.open)
        assertEquals(false, f.state.value.direct)
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(1, rail.orders.size, "nothing more is ordered without a tap")
    }

    @Test
    fun `closing Google Pay over the Request screen keeps nothing, and the next tap orders again`() {
        useCase("s1-no-balance")
        rail.payment = TopUpPayment.NotCharged
        val f = flow()

        tapRequestScreenPay(f)
        assertTrue(store.topUps.isEmpty())
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(false, f.state.value.open)
        assertEquals(0, paid)

        rail.payment = TopUpPayment.Succeeded
        tapRequestScreenPay(f)

        assertEquals(listOf(1000L, 1000L), rail.orders)
        assertEquals(1, paid)
    }

    @Test
    fun `the send limit is checked before the Request screen's top-up orders`() {
        useCase("s1-no-balance")
        val limit = mockk<SendLimit>(relaxed = true) { every { nextTransaction } returns 1.0 }
        every { transactionController.limits } returns MutableStateFlow<Limits?>(
            mockk<Limits>(relaxed = true) { every { sendLimitFor(any()) } returns limit },
        )
        val f = flow()

        tapRequestScreenPay(f)

        assertTrue(rail.orders.isEmpty())
        assertTrue(f.state.value.progress.isIdle)
    }

    /** Group Money off: a split's Pay is the shipped sheet, whatever the button asks for. */
    @Test
    fun `without funding, the Request screen's Pay opens the shipped sheet`() {
        useCase("s1-no-balance")
        coEvery { payer.mayProceed(any(), any(), any()) } returns true
        val f = flow()

        f.start(REQUEST_ID, fund = false, direct = true)

        assertTrue(f.state.value.open)
        assertEquals(false, f.state.value.funding)
        assertEquals(false, f.state.value.direct)
        assertTrue(rail.orders.isEmpty())
        assertEquals(null, runBlocking { f.directPay(flowOf(null)).first() }, "no amount with the flag off")
    }

    /** The wallet's tokens. A relaunch starts with Dollars alone, and the first update loads the rest. */
    private val wallet = MutableStateFlow(listOf(Token.usdf, MOONY))

    /** Whether the wallet still holds Moony: false once it can no longer be paid in. */
    private var holdsMoony = true

    /**
     * The spec's S5 case for a top-up's currency: $6.00 paid in Moony from $1.50 Moony and $2.50
     * Dollars is $2.00 short, so it tops up the $5.00 minimum. Planned in whichever token the flow
     * asks for, so the plan follows the currency it pays in.
     */
    private fun useMoonyCase() {
        dollarsMicros = 2_500_000L
        request = ShareToPay.Ready(
            request = mockk(relaxed = true) {
                every { id } returns REQUEST_ID
                every { collection } returns mockk(relaxed = true)
            },
            amount = Fiat(quarks = 6_000_000L, currencyCode = CurrencyCode.USD),
            intentId = mockk(relaxed = true),
        )
        every { tokenCoordinator.tokens } returns wallet
        coEvery { tokenCoordinator.update() } answers {
            wallet.value = if (holdsMoony) listOf(Token.usdf, MOONY) else listOf(Token.usdf)
        }
        every { payments.planCollection(any(), any()) } answers { planIn(secondArg()) }
    }

    private fun planIn(token: Token) = planCollectionFunding(
        amountMicros = 6_000_000L,
        minorDigits = 2,
        minTopUpMicros = 5_000_000L,
        dollarsId = DOLLARS,
        selected = if (token.address == Mint.usdf) DOLLARS else MOONY_ID,
        lastPaid = null,
        balances = listOf(FundingBalance(MOONY_ID, 1_500_000L, 0), FundingBalance(DOLLARS, dollarsMicros, 0)),
    )

    /**
     * Picks Moony in the sheet and taps Add and Pay, then the process dies after Google Pay charged
     * the $5.00 order, on "Finishing Payment" before the Dollars land. The relaunch reads tokens
     * before Moony's is loaded again.
     */
    private fun topUpInMoonyThenDie() {
        useMoonyCase()
        rail.delivery = CompletableDeferred()
        val f = openSheet()
        f.pickCollectionCurrency(MOONY.address)
        assertEquals(MOONY, f.token.value)

        f.onAddAndPay()

        assertEquals(listOf(500L), rail.orders)
        assertTrue(f.state.value.finishing, "Google Pay closed on a charge")
        assertTrue(store.topUps.isNotEmpty(), "kept until the Dollars land")
        scopes.forEach { it.cancel() }
        rail.delivery = null
        wallet.value = listOf(Token.usdf)
        assertEquals(0, paid)
    }

    private fun assertPaidOnceIn(token: Token) {
        assertEquals(1, paid)
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
        coVerify(exactly = 1) { payments.pay(any(), token, owner, true) }
    }

    /** Recovery 1 (spec PR #134): the relaunch replans in the currency picked before Google Pay. */
    @Test
    fun `process death between Google Pay and the landing pays in the currency picked before Google Pay`() {
        topUpInMoonyThenDie()

        val relaunched = openSheet()

        assertEquals(listOf(500L), rail.orders)
        assertTrue(store.topUps.isEmpty())
        assertEquals(7_500_000L, dollarsMicros)
        coVerify { payments.planCollection(any(), MOONY) }
        assertPaidOnceIn(MOONY)
        assertEquals(MOONY, relaunched.token.value)
    }

    @Test
    fun `the Request screen's Pay after a relaunch pays in the currency picked before Google Pay`() {
        topUpInMoonyThenDie()

        tapRequestScreenPay(flow())

        assertEquals(listOf(500L), rail.orders)
        assertPaidOnceIn(MOONY)
    }

    @Test
    fun `a top-up that timed out pays in its currency when the sheet is closed and opened again`() {
        useMoonyCase()
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = openSheet()
        f.pickCollectionCurrency(MOONY.address)
        f.onAddAndPay()
        assertEquals(0, paid)
        assertTrue(store.topUps.isNotEmpty())

        f.dismiss()
        rail.deliveryResult = TopUpDelivery.Delivered
        openSheet(f)

        assertEquals(listOf(500L), rail.orders)
        assertPaidOnceIn(MOONY)
    }

    @Test
    fun `after a relaunch the open sheet keeps the top-up's currency, so a tap once it lands pays in it`() {
        topUpInMoonyThenDie()
        rail.deliveryResult = TopUpDelivery.TimedOut
        val relaunched = openSheet()
        assertEquals(0, paid)
        assertTrue(relaunched.state.value.progress.isIdle)
        assertEquals(MOONY, relaunched.token.value)

        rail.deliveryResult = TopUpDelivery.Delivered
        relaunched.onAddAndPay()

        assertEquals(listOf(500L), rail.orders)
        assertPaidOnceIn(MOONY)
    }

    /** Spec PR #134: a currency that can no longer be paid in shows the sheet, never a silent switch. */
    @Test
    fun `a top-up whose currency can no longer be paid in pays nothing and opens the sheet`() {
        topUpInMoonyThenDie()
        holdsMoony = false

        val relaunched = flow()
        tapRequestScreenPay(relaunched)

        assertEquals(listOf(500L), rail.orders)
        assertEquals(0, paid)
        coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
        assertTrue(store.topUps.isEmpty(), "the Dollars landed and stay")
        assertEquals(7_500_000L, dollarsMicros)
        assertTrue(relaunched.state.value.open)
        assertEquals(false, relaunched.state.value.direct)
        assertTrue(relaunched.state.value.progress.isIdle)
        assertEquals(false, relaunched.state.value.finishing)
        assertEquals(Token.usdf, relaunched.token.value, "the sheet shows the currency it would now pay in")
    }

    @Test
    fun `a top-up an older build kept, with no currency, pays in the default currency`() {
        topUpInMoonyThenDie()
        store.topUps.replaceAll { _, record -> record.copy(payingCurrency = null) }

        val relaunched = openSheet()

        assertEquals(listOf(500L), rail.orders)
        assertPaidOnceIn(Token.usdf)
        assertEquals(Token.usdf, relaunched.token.value)
    }

    @Test
    fun `a short landing after a relaunch shows the short state in the top-up's currency`() {
        topUpInMoonyThenDie()
        rail.deliverMicros = 1_000_000L

        val relaunched = openSheet()

        assertEquals(0, paid)
        assertEquals(listOf(500L), rail.orders)
        assertTrue(relaunched.state.value.open)
        assertTrue(relaunched.state.value.progress.isIdle)
        assertEquals(false, planIn(MOONY).payableWithoutTopUp)
        assertEquals(MOONY, relaunched.token.value)
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map(::getJSONObject)

    /** The Pay tray (slice 5): a collection opened in the one tray, with Google Pay offered. */
    private fun openTray(f: RequestPayFlow = flow(), offersRail: Boolean = true): RequestPayFlow = f.also {
        coEvery { payer.awaitOnRampSettled() } returns offersRail
        every { payer.onRampIsOff() } returns !offersRail
        it.start(REQUEST_ID, fund = true, tray = true)
        assertTrue(it.state.value.open)
        assertTrue(it.state.value.tray)
    }

    private fun overLimit() {
        val limit = mockk<SendLimit>(relaxed = true) { every { nextTransaction } returns 1.0 }
        every { transactionController.limits } returns MutableStateFlow<Limits?>(
            mockk<Limits>(relaxed = true) { every { sendLimitFor(any()) } returns limit },
        )
    }

    @Test
    fun `the tray's Google Pay tops up and pays once, with no notice left`() {
        useCase("s8-short-over-min")
        val f = openTray()
        assertTrue(f.state.value.offersRail)

        f.onAddAndPay()

        assertEquals(listOf(1204L), rail.orders)
        assertEquals(1, paid)
        assertNull(f.state.value.topUpSafe)
        assertNull(f.state.value.topUpPending)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    /**
     * D4/R15/R18: the tray's ring (Finishing) is the payment, not Google Pay opening. It stays off
     * while Google Pay is up, though the tray is locked (loading); it starts when the charge lands.
     */
    @Test
    fun `the tray shows no ring while Google Pay is open, and starts it once the charge lands`() {
        useCase("s8-short-over-min")
        rail.googlePay = CompletableDeferred()
        rail.delivery = CompletableDeferred()
        val f = openTray()

        f.onAddAndPay()
        assertTrue(f.state.value.progress.loading)
        assertFalse(f.state.value.finishing)

        rail.googlePay!!.complete(Unit)
        assertTrue(f.state.value.finishing)
        assertEquals(0, paid)

        rail.delivery!!.complete(Unit)
        assertEquals(1, paid)
    }

    @Test
    fun `the tray's Try Again resuming a kept top-up shows the ring while it lands`() {
        useCase("s8-short-over-min")
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = openTray()
        f.onAddAndPay()
        assertEquals(1, store.topUps.size)
        assertFalse(f.state.value.finishing)

        rail.deliveryResult = TopUpDelivery.Delivered
        rail.delivery = CompletableDeferred()
        f.tryAgain()
        assertTrue(f.state.value.progress.loading)
        assertTrue(f.state.value.finishing)

        rail.delivery!!.complete(Unit)
        assertEquals(1, paid)
    }

    @Test
    fun `the tray's Try Again paying from the balances shows the ring while it pays`() {
        useCase("s3-sufficient-dollars")
        val submitted = CompletableDeferred<Unit>()
        coEvery { payments.pay(any(), any(), any(), any()) } coAnswers {
            submitted.await()
            Result.success(Unit)
        }
        val f = openTray()
        assertFalse(f.state.value.finishing)

        f.tryAgain()
        assertTrue(f.state.value.progress.loading)
        assertTrue(f.state.value.finishing)

        submitted.complete(Unit)
        assertEquals(1, paid)
    }

    private fun heldRecheck(): Pair<RequestPayFlow, CompletableDeferred<Result<ShareToPay>>> {
        useCase("s8-short-over-min")
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        val answer = CompletableDeferred<Result<ShareToPay>>()
        var attempts = 0
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            attempts++
            Result.failure(SubmitIntentError.Denied(listOf("denied")))
        }
        coEvery { payments.prepare(any(), any()) } coAnswers {
            if (attempts == FAILS_EVERY_ATTEMPT) answer.await() else Result.success(request)
        }
        val f = openTray()
        f.onAddAndPay()
        assertEquals(FAILS_EVERY_ATTEMPT, attempts)
        assertTrue(f.state.value.finishing && f.state.value.progress.loading, "keep the locked ring until the recheck returns")
        f.confirm()
        f.dismiss()
        assertTrue(f.state.value.open)
        assertEquals(FAILS_EVERY_ATTEMPT, attempts)
        return f to answer
    }

    @Test
    fun `an unpaid recheck unlocks directly on Retry`() {
        val (f, answer) = heldRecheck()
        answer.complete(Result.success(request))
        assertNotNull(f.state.value.topUpSafe)
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
    }

    @Test
    fun `a failed recheck unlocks directly on Retry`() {
        val (f, answer) = heldRecheck()
        answer.complete(Result.failure(IllegalStateException("offline")))
        assertNotNull(f.state.value.topUpSafe)
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
    }

    @Test
    fun `a silent final recheck unlocks at the delegate deadline`() {
        useCase("s8-short-over-min")
        val requests = mockk<com.flipcash.shared.chat.PaymentRequests>()
        every { request.request.collection?.amount } returns CollectionAmount.Fixed(request.amount)
        every { requests.state } returns MutableStateFlow(mapOf(REQUEST_ID to request.request))
        coEvery { requests.paymentIntentId(REQUEST_ID) } coAnswers { awaitCancellation() }
        val delegate = PaymentRequestPaymentDelegate(
            mockk(), transactionController, tokenCoordinator, mockk(), exchange, requests, mockk(),
        )
        var attempts = 0
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            attempts++
            Result.failure(SubmitIntentError.Denied(listOf("denied")))
        }
        coEvery { payments.prepare(any(), any()) } coAnswers {
            if (attempts < FAILS_EVERY_ATTEMPT) Result.success(request)
            else kotlinx.coroutines.withContext(mainCoroutineRule.dispatcher) {
                delegate.prepare(REQUEST_ID, listOf(2))
            }
        }
        val f = openTray()
        f.onAddAndPay()
        val clock = mainCoroutineRule.dispatcher.scheduler
        clock.advanceTimeBy(59_999)
        assertTrue(f.state.value.finishing && f.state.value.progress.loading)
        clock.advanceTimeBy(1)
        clock.runCurrent()
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
        assertNotNull(f.state.value.topUpSafe)
        coVerify(exactly = 1) { requests.paymentIntentId(REQUEST_ID) }
    }

    @Test
    fun `a cancelled recheck releases the tray`() {
        val (f, answer) = heldRecheck()
        answer.cancel()
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
    }

    @Test
    fun `a paid recheck closes the tray`() {
        val (f, answer) = heldRecheck()
        answer.complete(Result.success(ShareToPay.NothingToPay(request.request)))
        assertFalse(f.state.value.open)
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
    }

    @Test
    fun `an unavailable recheck closes the tray`() {
        val (f, answer) = heldRecheck()
        answer.complete(Result.success(ShareToPay.Unavailable(request.request)))
        assertFalse(f.state.value.open)
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
    }

    @Test
    fun `a closed recheck closes the tray`() {
        val (f, answer) = heldRecheck()
        answer.complete(Result.success(ShareToPay.Closed(request.request)))
        assertFalse(f.state.value.open)
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
    }

    /**
     * iOS red-team: the Dollars a top-up added are known unspent only when the server refused every
     * payment from them. The tray then says they are safe, and no error dialog shows.
     */
    @Test
    fun `a refused payment after the top-up lands says the Dollars are safe instead of an error`() {
        useCase("s8-short-over-min")
        coEvery { payments.pay(any(), any(), any(), any()) } returns
            Result.failure(SubmitIntentError.Denied(listOf("denied")))
        val f = openTray()

        f.onAddAndPay()

        assertEquals(0, paid)
        assertNotNull(f.state.value.topUpSafe)
        assertTrue(BottomBarManager.messages.value.isEmpty(), "no error dialog over the retry page")
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(listOf(1204L), rail.orders, "one order only")
    }

    @Test
    fun `a second refusal keeps the known unspent Dollars on Retry without another order`() {
        useCase("s8-short-over-min")
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        coEvery { payments.pay(any(), any(), any(), any()) } returns
            Result.failure(SubmitIntentError.Denied(listOf("denied")))
        val f = openTray()
        f.onAddAndPay()
        val safe = assertNotNull(f.state.value.topUpSafe)
        f.confirm()
        assertEquals(safe, f.state.value.topUpSafe)
        assertTrue(f.state.value.progress.isIdle && !f.state.value.finishing)
        assertTrue(BottomBarManager.messages.value.isEmpty())
        assertEquals(listOf(1204L), rail.orders)
        coVerify(exactly = FAILS_EVERY_ATTEMPT + 1) { payments.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `an uncertain retry loses the safe claim even after a later refusal`() {
        useCase("s8-short-over-min")
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        var calls = 0
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            if (++calls == FAILS_EVERY_ATTEMPT + 1) Result.failure(IllegalStateException("unknown"))
            else Result.failure(SubmitIntentError.Denied(listOf("denied")))
        }
        val f = openTray()
        f.onAddAndPay()
        assertNotNull(f.state.value.topUpSafe)
        f.confirm()
        assertNull(f.state.value.topUpSafe)
        f.confirm()
        assertNull(f.state.value.topUpSafe)
        assertEquals(listOf(1204L), rail.orders)
    }

    @Test
    fun `a payment that failed for an unknown reason never says the Dollars are safe`() {
        useCase("s8-short-over-min")
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        payFailures = FAILS_EVERY_ATTEMPT
        val f = openTray()

        f.onAddAndPay()

        assertEquals(0, paid)
        assertNull(f.state.value.topUpSafe)
        assertEquals(1, BottomBarManager.messages.value.size, "the payment error")
    }

    @Test
    fun `a refusal after an unknown failure in the same chain never says the Dollars are safe`() {
        useCase("s8-short-over-min")
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        var calls = 0
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            calls++
            Result.failure(
                if (calls == 1) IllegalStateException("timed out") else SubmitIntentError.Denied(listOf("denied")),
            )
        }
        val f = openTray()

        f.onAddAndPay()

        assertNull(f.state.value.topUpSafe)
    }

    @Test
    fun `an intent that already exists is not a refusal`() {
        useCase("s8-short-over-min")
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        coEvery { payments.pay(any(), any(), any(), any()) } returns
            Result.failure(SubmitIntentError.StaleState(listOf("intent already exists")))
        val f = openTray()

        f.onAddAndPay()

        assertNull(f.state.value.topUpSafe)
    }

    @Test
    fun `a top-up still on its way shows in the tray, not as an error`() {
        useCase("s8-short-over-min")
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = openTray()

        f.onAddAndPay()

        assertEquals(0, paid)
        assertNotNull(f.state.value.topUpPending)
        assertTrue(BottomBarManager.messages.value.isEmpty())
        assertTrue(f.state.value.progress.isIdle)
    }

    /** Try Again on "still on its way" waits on the kept top-up: it never orders a second one. */
    @Test
    fun `Try Again after a top-up still on its way orders nothing more`() {
        useCase("s8-short-over-min")
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = openTray()
        f.onAddAndPay()
        assertNotNull(f.state.value.topUpPending)

        rail.deliveryResult = TopUpDelivery.Delivered
        f.tryAgain()

        assertEquals(listOf(1204L), rail.orders)
        assertNull(f.state.value.topUpPending)
        assertEquals(1, paid)
    }

    @Test
    fun `taps while a top-up lands order and pay once, one funding at a time`() {
        useCase("s8-short-over-min")
        rail.delivery = CompletableDeferred()
        val f = openTray()

        f.onAddAndPay()
        f.onAddAndPay()
        f.confirm()
        f.tryAgain()
        rail.delivery!!.complete(Unit)

        assertEquals(listOf(1204L), rail.orders)
        assertEquals(1, paid)
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `over today's limit at open, the tray says so and alerts nothing`() {
        useCase("s8-short-over-min")
        overLimit()
        val f = openTray()

        assertTrue(f.state.value.overLimit)
        f.onAddAndPay()
        f.confirm()

        assertTrue(rail.orders.isEmpty())
        coVerify(exactly = 0) { payments.pay(any(), any(), any(), any()) }
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a limit that appears while the top-up lands turns the tray over-limit without an alert`() {
        useCase("s4-add-then-pay")
        rail.delivery = CompletableDeferred()
        val f = openTray()
        f.onAddAndPay()
        overLimit()

        rail.delivery!!.complete(Unit)

        assertEquals(0, paid)
        assertTrue(f.state.value.overLimit)
        assertTrue(BottomBarManager.messages.value.isEmpty())
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(false, f.state.value.finishing)
    }

    @Test
    fun `with no rail the tray never opens the payment method sheet`() {
        useCase("s8-short-over-min")
        val f = openTray(offersRail = false)
        assertEquals(false, f.state.value.offersRail)

        f.confirm()

        assertNull(f.state.value.paymentMethod)
        assertTrue(f.state.value.open)
        assertTrue(rail.orders.isEmpty())
    }

    @Test
    fun `the tray's swipe on a covered collection pays once and orders nothing`() {
        useCase("s3-sufficient-dollars")
        val f = openTray()

        f.confirm()

        assertEquals(1, paid)
        assertTrue(rail.orders.isEmpty())
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
    }

    /** Details and the chat each own a flow: a swipe in the second refetches and finds it paid. */
    @Test
    fun `a second flow's swipe after the first paid pays nothing`() {
        useCase("s3-sufficient-dollars")
        val topUp = CollectionTopUp(rail, store, tokenCoordinator, CollectionTopUpLocks())
        val chat = openTray(flow(topUp))
        val details = openTray(flow(topUp))

        chat.confirm()
        details.confirm()

        assertEquals(1, paid)
        coVerify(exactly = 1) { payments.pay(any(), any(), any(), any()) }
    }

    @Test
    fun `a swipe from the retry page pays from the landed Dollars without a second order`() {
        useCase("s8-short-over-min")
        var refusals = FAILS_EVERY_ATTEMPT
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            if (refusals-- > 0) Result.failure(SubmitIntentError.Denied(listOf("denied"))) else Result.success(Unit)
        }
        val f = openTray()
        f.onAddAndPay()
        assertNotNull(f.state.value.topUpSafe)

        f.confirm()

        assertEquals(1, paid)
        assertEquals(listOf(1204L), rail.orders)
        assertNull(f.state.value.topUpSafe)
    }

    /** "You won't be charged again": with the kept top-up gone, Try Again never orders another. */
    @Test
    fun `Try Again with no kept top-up and still short orders nothing`() {
        useCase("s8-short-over-min")
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = openTray()
        f.onAddAndPay()
        assertNotNull(f.state.value.topUpPending)
        store.topUps.clear()

        f.tryAgain()

        assertEquals(listOf(1204L), rail.orders)
        assertEquals(0, paid)
        assertTrue(f.state.value.progress.isIdle)
        assertNull(f.state.value.topUpPending)
    }

    @Test
    fun `a tray opened with a kept top-up resumes it and orders nothing new`() {
        useCase("s8-short-over-min")
        rail.deliveryResult = TopUpDelivery.TimedOut
        openTray().onAddAndPay()
        assertEquals(1, store.topUps.size)

        rail.deliveryResult = TopUpDelivery.Delivered
        openTray(flow(CollectionTopUp(rail, store, tokenCoordinator, CollectionTopUpLocks())))

        assertEquals(listOf(1204L), rail.orders)
        assertEquals(1, paid)
    }

    @Test
    fun `the tray's funding is drawn from the planner's inputs`() {
        useCase("s8-short-over-min")
        val inputs = CollectionFundingInputs(
            balances = listOf(FundingBalance(Mint.usdf.base58(), dollarsMicros, 0)),
            minimumTopUpMicros = input.getLong("min_top_up_micros"),
        )
        val f = flow(fundingInputs = { _, _ -> inputs })
        val seen = mutableListOf<PaymentRequestPayFunding?>()
        scopes.last().launch { f.payFunding.collect { seen += it } }

        openTray(f)

        val funding = assertNotNull(seen.lastOrNull())
        assertEquals(input.getLong("amount_micros"), funding.amountMicros)
        assertEquals(inputs.balances, funding.balances)

        f.dismiss()
        assertNull(seen.last())
    }

    @Test
    fun `closing the tray clears its state`() {
        useCase("s8-short-over-min")
        rail.deliveryResult = TopUpDelivery.TimedOut
        val f = openTray()
        f.onAddAndPay()

        f.dismiss()

        val s = f.state.value
        assertEquals(false, s.tray)
        assertEquals(false, s.overLimit)
        assertNull(s.topUpPending)
        assertNull(s.topUpSafe)
    }

    /** The tray's request, as [useCase] made it, with what the note and Pay Another Way read. */
    private fun trayRequest(
        isDm: Boolean,
        title: String? = "lift tickets",
        chatId: ChatId? = ChatId(ByteArray(32) { 7 }),
    ) {
        val amount = request.amount
        val text = if (title == null) mockk<PaymentRequestText.Encrypted>() else PaymentRequestText.Plain(title, "")
        val asked: PaymentRequest = mockk(relaxed = true) {
            every { id } returns REQUEST_ID
            every { this@mockk.isDm } returns isDm
            every { requestChatId } returns chatId
            every { collection } returns mockk(relaxed = true) {
                every { this@mockk.text } returns text
                every { this@mockk.amount } returns CollectionAmount.Fixed(amount)
            }
        }
        request = ShareToPay.Ready(request = asked, amount = amount, intentId = mockk(relaxed = true))
    }

    @Test
    fun `the tray's note is a group collection's title, and a DM has none`() {
        useCase("s8-short-over-min")
        trayRequest(isDm = false)
        val group = openTray()
        assertEquals("lift tickets", group.state.value.title)
        group.dismiss()
        assertNull(group.state.value.title)

        trayRequest(isDm = true)
        assertNull(openTray().state.value.title)
    }

    @Test
    fun `a title the viewer can't read leaves the tray without a note`() {
        useCase("s8-short-over-min")
        trayRequest(isDm = false, title = null)
        assertNull(openTray().state.value.title)
    }

    @Test
    fun `Pay Another Way is offered only where it opens something`() {
        useCase("s8-short-over-min")
        // Fixed is the only amount kind, so the "no fixed amount" branch has no test input.
        fun offered(isDm: Boolean, chatId: ChatId? = ChatId(ByteArray(32) { 7 })): Boolean {
            trayRequest(isDm = isDm, chatId = chatId)
            val f = openTray()
            return f.state.value.offersAnotherWay.also { f.dismiss() }
        }
        assertTrue(offered(isDm = false))
        assertFalse(offered(isDm = false, chatId = null))
        // A DM drafts in its own chat, which needs only the fixed amount.
        assertTrue(offered(isDm = true, chatId = null))
    }

    // R31: Pay Another Way on a tip DM's tray leaves the draft in the chat's composer.
    @Test
    fun `a DM request's Pay Another Way hands its draft to the composer`() {
        useCase("s8-short-over-min")
        trayRequest(isDm = true)
        val drafts = mutableListOf<String>()
        val f = openTray(flow(composeDraft = { drafts += it }))
        f.payAnotherWayFromTray("Sam")
        assertEquals(1, drafts.size)
        assertTrue(drafts.single().startsWith("Hey, can I send you the"), drafts.single())
        assertFalse(f.state.value.open)
    }

    @Test
    fun `the tray's swipe pays once`() {
        useCase("s3-sufficient-dollars")
        val f = openTray()
        f.confirm()
        assertEquals(1, paid)
        assertTrue(rail.orders.isEmpty())
    }

    @Test
    fun `a DM request pays from the tray with no note`() {
        useCase("s3-sufficient-dollars")
        trayRequest(isDm = true)
        val f = openTray()
        assertTrue(f.state.value.isDm)
        assertNull(f.state.value.title)
        f.confirm()
        assertEquals(1, paid)
        assertTrue(rail.orders.isEmpty())
    }

    @Test
    fun `over today's limit the tray's swipe stays on the tray unpaid`() {
        useCase("s3-sufficient-dollars")
        overLimit()
        val f = openTray()
        assertTrue(f.state.value.overLimit)
        f.confirm()
        assertTrue(f.state.value.open)
        assertTrue(f.state.value.overLimit)
        assertTrue(f.state.value.progress.isIdle)
        assertEquals(0, paid)
    }

    /**
     * A refusal in Dollars says they are safe; a later refusal in Moony must not. The claim is
     * retired by a pick, by a swipe, and by the failure itself, and the Dollars-only guard in
     * [RequestPayFlow] backs them up.
     */
    @Test
    fun `a Dollars top-up's safe claim does not carry to a refusal in another currency`() {
        useMoonyCase()
        holdsMoony = true
        every { resources.getString(any<Int>()) } answers { "string ${firstArg<Int>()}" }
        var calls = 0
        coEvery { payments.pay(any(), any(), any(), any()) } answers {
            calls++
            Result.failure(SubmitIntentError.Denied(listOf("denied")))
        }
        val f = openTray()
        f.pickCollectionCurrency(Mint.usdf)
        f.onAddAndPay()
        assertNotNull(f.state.value.topUpSafe, "the refused Dollars are safe")
        val inDollars = calls

        dollarsMicros = 10_000_000L
        f.pickCollectionCurrency(MOONY.address)
        f.tryAgain()

        assertEquals(inDollars + 1, calls, "the Moony payment was tried")
        assertNull(f.state.value.topUpSafe, "a refusal in Moony says nothing about the Dollars")
    }

    @Test
    fun `a swipe the tray blocks clears the retry page it was swiped from`() {
        useCase("s8-short-over-min")
        coEvery { payments.pay(any(), any(), any(), any()) } returns
            Result.failure(SubmitIntentError.Denied(listOf("denied")))
        val f = openTray()
        f.onAddAndPay()
        assertNotNull(f.state.value.topUpSafe)

        overLimit()
        f.confirm()

        assertNull(f.state.value.topUpSafe, "the Pay page shows the block, not a dead Retry swipe")
        assertNull(f.state.value.topUpPending)
        assertTrue(f.state.value.overLimit)
    }

    @Test
    fun `the currency pill does nothing while the tray's payment is under way`() {
        useMoonyCase()
        holdsMoony = true
        val submitted = CompletableDeferred<Unit>()
        coEvery { payments.pay(any(), any(), any(), any()) } coAnswers {
            submitted.await()
            Result.success(Unit)
        }
        val f = openTray()
        f.pickCollectionCurrency(Mint.usdf)
        f.onAddAndPay()
        assertTrue(f.state.value.progress.loading)
        val before = f.token.value

        f.pickCollectionCurrency(MOONY.address)

        assertEquals(before, f.token.value)
        submitted.complete(Unit)
    }

    @Test
    fun `the tray holds its Paid page for one second before closing`() {
        useCase("s3-sufficient-dollars")
        val dispatcher = mainCoroutineRule.dispatcher
        val f = openTray(flow(dispatcher = dispatcher))

        f.confirm()
        assertTrue(f.state.value.progress.success)

        dispatcher.scheduler.advanceTimeBy(999)
        dispatcher.scheduler.runCurrent()
        assertTrue(f.state.value.open, "the tray is still open at 999 ms")
        assertTrue(f.state.value.progress.success)

        dispatcher.scheduler.advanceTimeBy(1)
        dispatcher.scheduler.runCurrent()
        assertFalse(f.state.value.open, "the tray closes at 1 second")
    }

    @Test
    fun `Deposit USDC from an Add Money page the balances now cover refreshes them instead of doing nothing`() {
        useCase("s3-sufficient-dollars")
        every { payments.collectionDepositOffer(any(), any()) } returns DepositOffer.Covered
        val f = openTray()
        io.mockk.clearMocks(tokenCoordinator, answers = false, recordedCalls = true, childMocks = false)

        f.depositUsdcFromTray()

        coVerify(exactly = 1) { tokenCoordinator.update() }
        assertTrue(screens.isEmpty(), "no deposit screen opens")
        assertTrue(f.state.value.open, "the tray stays up for the refreshed plan")
    }

    private companion object {
        const val FIXTURE = "../../shared/tokens/src/androidHostTest/resources/collection_funding.json"
        const val DOLLARS = "dollars"
        val REQUEST_ID = listOf<Byte>(2)
        const val REQUEST_HEX = "02"
        val OTHER_REQUEST_ID = listOf<Byte>(3)
        const val MICROS_PER_CENT = 10_000L
        const val MOONY_ID = "moony"
        val MOONY = Token.usdf.copy(address = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"))
        val SECTIONS = listOf("s1-no-balance", "s2-min-top-up", "s4-add-then-pay", "s7-short-under-min", "s8-short-over-min")

        /** The first payment after a top-up and every retry it gets fail. */
        const val FAILS_EVERY_ATTEMPT = PAY_RETRIES_AFTER_TOP_UP + 1
    }
}
