package com.flipcash.app.messenger.internal.request

import com.flipcash.analytics.ChatKind
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.PaymentRequestEvents
import com.flipcash.app.analytics.RecordingAnalytics
import androidx.compose.ui.geometry.Rect
import com.flipcash.app.core.backup.FirstMessagePushAsk
import com.flipcash.app.core.backup.MessageSendObserver
import com.flipcash.app.core.backup.PushPromptStore
import com.flipcash.shared.chat.ui.request.FlightPhase
import com.flipcash.shared.chat.ui.request.RequestSendFlight
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.features.messenger.R
import com.flipcash.services.models.CreatePaymentRequestError
import com.flipcash.services.models.paymentrequest.NewCollectionRequest
import com.flipcash.services.models.paymentrequest.NewDmCollectionRequest
import com.flipcash.services.models.paymentrequest.NewPaymentRequest
import com.flipcash.services.models.paymentrequest.NewSplitRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.PaymentRequests
import androidx.lifecycle.viewModelScope
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Request Money under Group Money's flag: Amount Per Person, the confirm sheet, then a collection. */
@OptIn(ExperimentalCoroutinesApi::class)
class RequestMoneyCollectionTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val viewer = listOf<Byte>(1)
    private val chatId = ChatId(ByteArray(1))
    private val analytics = RecordingAnalytics()
    private val requests = mockk<PaymentRequests>(relaxed = true)
    private val crypto = mockk<GroupContentCrypto>(relaxed = true)
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)
    private val rosters = mockk<GroupRosters>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true)

    private data class SealCall(val chatId: ChatId, val creator: ID, val title: String, val description: String)

    private val sealCalls = mutableListOf<SealCall>()
    private var nonceCounter = 0

    // The "ciphertext" is the title's UTF-8, so a test reads which title a request carries.
    private fun sealed(title: String, nonce: Int) =
        PaymentRequestText.Encrypted(1, byteArrayOf(nonce.toByte()), title.toByteArray())

    private fun NewPaymentRequest.sealedTitle(): String? =
        (this as NewCollectionRequest).text?.ciphertext?.decodeToString()

    private fun NewPaymentRequest.nonce(): Int = (this as NewCollectionRequest).text!!.nonce.single().toInt()

    private val sent = mutableListOf<NewPaymentRequest>()
    private val keys = mutableListOf<IdempotencyKey>()

    private fun member(n: Int) = mockk<ChatMember>(relaxed = true) { every { userId } returns listOf(n.toByte()) }

    private val createdId = listOf<Byte>(0xaa.toByte(), 0xbb.toByte())

    @Before
    fun setUp() {
        every { userManager.accountId } returns viewer
        every { exchange.preferredRate } returns Rate.oneToOne
        every { exchange.observePreferredRate() } returns emptyFlow()
        every { exchange.getCurrency(any()) } returns Currency(code = "USD", name = "US Dollar", symbol = "$")
        BottomBarManager.clear()
        every { resources.getString(any<Int>()) } answers { "string ${arg<Int>(0)}" }
        every { resources.getString(any<Int>(), *anyVararg()) } answers { "string ${arg<Int>(0)}" }
        every { rosters.state } returns MutableStateFlow(mapOf(chatId to listOf(member(1), member(2), member(3))))
        coEvery { requests.resolvedPage(any(), any()) } returns Result.failure(IllegalStateException("no history"))
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } answers {
            sealCalls += SealCall(arg(0), arg(1), arg(2), arg(3))
            // A fresh nonce per call, like the real seal, so a reused seal is told from a re-seal.
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.success(
            mockk<PaymentRequest>(relaxed = true) { every { id } returns createdId }
        )
    }

    private fun viewModel(sendObserver: MessageSendObserver = MessageSendObserver.None) = RequestMoneyViewModel(
        exchange = exchange,
        resources = resources,
        requests = requests,
        rosters = rosters,
        crypto = crypto,
        chatCoordinator = chatCoordinator,
        userManager = userManager,
        analytics = analytics,
        sendObserver = sendObserver,
    )

    private val ten = Fiat(quarks = 10_000_000L, currencyCode = CurrencyCode.USD)

    private fun RequestMoneyViewModel.enter(amount: Int) {
        amountDelegate.reset()
        amount.toString().forEach { amountDelegate.onNumber(it.digitToInt()) }
        amountEntered()
    }

    @Test
    fun `with the flag on, Request Money opens Amount Per Person and Next opens the confirm sheet`() {
        val vm = viewModel()

        vm.open(chatId, collections = true)

        vm.collectionTitleChanged("Dinner")
        assertEquals(RequestMoneyViewModel.Stage.Amount, vm.state.value.stage)
        assertEquals(listOf<RequestStep>(RequestStep.Amount), stackFor(vm.state.value.stage, collections = true))

        vm.enter(10)

        assertEquals(RequestMoneyViewModel.Sheet.Confirm, vm.state.value.sheet)
        assertEquals(ten, vm.state.value.collection?.amount)
    }

    @Test
    fun `zero stays on Amount Per Person`() {
        val vm = viewModel()
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged("Dinner")

        vm.amountEntered()

        assertEquals(RequestMoneyViewModel.Sheet.None, vm.state.value.sheet)
    }

    @Test
    fun `Send Request creates a collection of the amount entered and its sealed title, with no deadline or people`() {
        val vm = viewModel()
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged("Dinner")
        vm.enter(10)

        vm.send()

        val request = sent.single() as NewCollectionRequest
        assertEquals(chatId, request.chatId)
        assertEquals(ten, request.amount)
        assertEquals("Dinner", request.sealedTitle())
        // Sealed as the viewer, under the chat, with no description.
        assertEquals(listOf(SealCall(chatId, viewer, "Dinner", "")), sealCalls)
        coVerify(exactly = 1) { chatCoordinator.sendPaymentRequest(chatId, any()) }
        assertEquals(
            listOf(
                PaymentRequestEvents.created(
                    payerCount = 0,
                    state = AnalyticsState.SUCCESS,
                    amount = null,
                    error = null,
                    requestId = createdId.analyticsId,
                    chatId = chatId.analyticsId,
                    chat = ChatKind.PRIVATE_GROUP,
                )
            ),
            analytics.events,
        )
    }

    @Test
    fun `Send Request in a community group reports Chat Community`() {
        val vm = viewModel()
        vm.open(chatId, collections = true, chatKind = ChatKind.COMMUNITY)
        vm.collectionTitleChanged("Dinner")
        vm.enter(10)

        vm.send()

        assertEquals(
            listOf(
                PaymentRequestEvents.created(
                    payerCount = 0,
                    state = AnalyticsState.SUCCESS,
                    amount = null,
                    error = null,
                    requestId = createdId.analyticsId,
                    chatId = chatId.analyticsId,
                    chat = ChatKind.COMMUNITY,
                )
            ),
            analytics.events,
        )
    }

    @Test
    fun `with the flag off, Send Request still creates a split`() {
        val vm = viewModel()
        vm.open(chatId)
        vm.newRequest()
        vm.enter(5)
        vm.requestConfirm()

        vm.send()

        assertIs<NewSplitRequest>(sent.single())
    }

    @Test
    fun `back from the confirm sheet keeps Amount, and back from Amount leaves the flow`() {
        val vm = viewModel()
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged("Dinner")
        vm.enter(10)

        assertEquals(true, vm.back())
        assertEquals(RequestMoneyViewModel.Sheet.None, vm.state.value.sheet)
        assertEquals(RequestMoneyViewModel.Stage.Amount, vm.state.value.stage)
        assertFalse(vm.back())
    }

    @Test
    fun `a retry after a failed create reuses the key while the amount is unchanged, and a new amount mints one`() {
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.failure(IllegalStateException("offline"))
        val vm = viewModel()
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged("Dinner")

        vm.enter(10)
        vm.send()
        vm.enter(10)
        vm.send()
        vm.enter(12)
        vm.send()

        assertContentEquals(keys[0].bytes, keys[1].bytes)
        assertFalse(keys[1].bytes.contentEquals(keys[2].bytes))
    }

    @Test
    fun `a retry after the message failed sends the message again without creating again`() {
        val vm = viewModel()
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged("Dinner")
        vm.enter(10)

        vm.send()
        vm.send()

        coVerify(exactly = 1) { requests.create(any(), any()) }
        coVerify(exactly = 2) { chatCoordinator.sendPaymentRequest(chatId, any()) }
    }

    // T1 to T6, T14, T15, T17 and T18: a DM's request is a one-payer collection whatever the
    // Group Money flag says, straight to amount entry, with payer count 1.

    @Test
    fun `a DM opens straight to amount entry without reading history or the roster`() {
        val vm = viewModel()

        vm.open(chatId, collections = false, counterpartName = "Sam")

        assertEquals(RequestMoneyViewModel.Stage.Amount, vm.state.value.stage)
        assertEquals("Sam", vm.state.value.counterpartName)
        coVerify(exactly = 0) { requests.resolvedPage(any(), any()) }
        coVerify(exactly = 0) { rosters.load(any()) }
    }

    @Test
    fun `Next in a DM opens the confirm sheet for the amount entered`() {
        val vm = viewModel()
        vm.open(chatId, counterpartName = "Sam")

        vm.enter(10)

        assertEquals(RequestMoneyViewModel.Sheet.Confirm, vm.state.value.sheet)
        assertEquals(ten, vm.state.value.collection?.amount)
    }

    @Test
    fun `Send Request in a DM creates the dm arm with the amount, and counts one payer`() {
        val vm = viewModel()
        vm.open(chatId, counterpartName = "Sam")
        vm.enter(10)

        vm.send()

        assertEquals(listOf<NewPaymentRequest>(NewDmCollectionRequest(chatId, ten)), sent)
        assertEquals(emptyList(), sealCalls)
        coVerify(exactly = 1) { chatCoordinator.sendPaymentRequest(chatId, any()) }
        assertEquals(
            listOf(
                PaymentRequestEvents.created(
                    payerCount = 1,
                    state = AnalyticsState.SUCCESS,
                    amount = ten.analytics,
                    error = null,
                    requestId = createdId.analyticsId,
                    chatId = chatId.analyticsId,
                    chat = ChatKind.DM,
                )
            ),
            analytics.events,
        )
    }

    @Test
    fun `a DM retry after a failed create reuses the key, and one after a failed message does not create again`() {
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.failure(IllegalStateException("offline"))
        val vm = viewModel()
        vm.open(chatId, counterpartName = "Sam")
        vm.enter(10)

        vm.send()
        vm.enter(10)
        vm.send()

        assertContentEquals(keys[0].bytes, keys[1].bytes)

        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.success(
            mockk<PaymentRequest>(relaxed = true) { every { id } returns createdId }
        )
        vm.send()
        vm.send()

        coVerify(exactly = 3) { requests.create(any(), any()) }
        coVerify(exactly = 2) { chatCoordinator.sendPaymentRequest(chatId, any()) }
    }

    @Test
    fun `Message Not Sent retry still runs via conversation handler after the request sheet closes`() {
        BottomBarManager.clear()
        try {
            val createdId: ID = List(16) { 42 }
            coEvery { requests.create(any(), any()) } returns Result.success(
                mockk(relaxed = true) { every { id } returns createdId },
            )
            coEvery { chatCoordinator.sendPaymentRequest(chatId, createdId) } returns Result.failure(
                com.flipcash.shared.chat.PaymentRequestNotSent("deadbeef", RuntimeException("offline")),
            )
            val retried = mutableListOf<Triple<ChatId, ID, String>>()
            val vm = viewModel()
            vm.open(chatId, counterpartName = "Sam") { c, r, p -> retried += Triple(c, r, p) }
            vm.enter(10)

            vm.send()
            // Simulate sheet dismissal cancelling RequestMoneyViewModel's own scope before Retry is tapped.
            vm.viewModelScope.cancel()
            BottomBarManager.messages.value.last().actions.first().onClick()

            assertEquals(listOf(Triple(chatId, createdId, "deadbeef")), retried)
        } finally {
            BottomBarManager.clear()
        }
    }

    @Test
    fun `DENIED in a DM says so in the DM wording and tracks a failure with payer count 1 and amount`() {
        val error = CreatePaymentRequestError.Denied()
        coEvery { requests.create(any(), any()) } returns Result.failure(error)
        val vm = viewModel()
        vm.open(chatId, counterpartName = "Sam")
        vm.enter(10)

        vm.send()

        io.mockk.verify { resources.getString(R.string.error_description_requestDenied_dm) }
        coVerify(exactly = 0) { chatCoordinator.sendPaymentRequest(any(), any()) }
        assertEquals(
            listOf(
                PaymentRequestEvents.created(
                    payerCount = 1,
                    state = AnalyticsState.FAILURE,
                    amount = ten.analytics,
                    error = error.analytics,
                    requestId = null,
                    chatId = chatId.analyticsId,
                    chat = ChatKind.DM,
                )
            ),
            analytics.events,
        )
    }

    private fun dmCreateFails(error: Throwable) {
        coEvery { requests.create(any(), any()) } returns Result.failure(error)
        val vm = viewModel()
        vm.open(chatId, counterpartName = "Sam")
        vm.enter(10)
        vm.send()
    }

    @Test
    fun `results a DM request cannot produce show the generic error, not the network alert or group copy`() {
        listOf(
            CreatePaymentRequestError.InvalidAmount(),
            CreatePaymentRequestError.ChatNotSupported(),
            CreatePaymentRequestError.EncryptionNotAllowed(),
            CreatePaymentRequestError.EncryptionRequired(),
            CreatePaymentRequestError.InvalidEndsAt(),
            CreatePaymentRequestError.InvalidShares(),
            CreatePaymentRequestError.Unrecognized(),
        ).forEach { error ->
            io.mockk.clearMocks(resources, answers = false)
            dmCreateFails(error)

            io.mockk.verify { resources.getString(com.flipcash.core.R.string.error_title_generic) }
            io.mockk.verify { resources.getString(com.flipcash.core.R.string.error_description_generic) }
            io.mockk.verify(exactly = 0) { resources.getString(com.flipcash.core.R.string.error_description_noInternet) }
            io.mockk.verify(exactly = 0) { resources.getString(R.string.error_description_requestEndsAt) }
            io.mockk.verify(exactly = 0) { resources.getString(R.string.error_description_requestShares) }
        }
    }

    @Test
    fun `a network failure in a DM request still shows the network alert`() {
        dmCreateFails(IllegalStateException("offline"))

        io.mockk.verify { resources.getString(com.flipcash.core.R.string.error_description_noInternet) }
        io.mockk.verify(exactly = 0) { resources.getString(com.flipcash.core.R.string.error_description_generic) }
    }

    @Test
    fun `a group still shows its deadline and roster copy`() {
        val error = CreatePaymentRequestError.InvalidEndsAt()
        coEvery { requests.create(any(), any()) } returns Result.failure(error)
        val vm = viewModel()
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged("Dinner")
        vm.enter(10)
        vm.send()

        io.mockk.verify { resources.getString(R.string.error_description_requestEndsAt) }
        assertEquals(
            listOf(
                PaymentRequestEvents.created(
                    payerCount = 0,
                    state = AnalyticsState.FAILURE,
                    amount = null,
                    error = error.analytics,
                    requestId = null,
                    chatId = chatId.analyticsId,
                    chat = ChatKind.PRIVATE_GROUP,
                )
            ),
            analytics.events,
        )
    }

    // Slice 1: a group collection's title, sealed with the chat key.

    private fun groupVm(title: String = "Dinner"): RequestMoneyViewModel {
        val vm = viewModel()
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged(title)
        return vm
    }

    // A failure on this device (no title, no seal) is not a network failure, so it shows the
    // generic error as iOS does, not the no-internet alert.
    private fun assertGenericErrorShown() {
        val shown = BottomBarManager.messages.value.single()
        assertEquals("string ${com.flipcash.core.R.string.error_title_generic}", shown.title)
        assertEquals("string ${com.flipcash.core.R.string.error_description_generic}", shown.subtitle)
    }

    private fun assertNothingSent() {
        coVerify(exactly = 0) { requests.create(any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendPaymentRequest(any(), any()) }
    }

    @Test
    fun `the title is trimmed, never prefilled, and at most 100 scalars`() {
        assertEquals(null, CollectionTitle.validated(""))
        assertEquals(null, CollectionTitle.validated(" \n\t "))
        assertEquals("Dinner", CollectionTitle.validated("  Dinner \n"))
        assertEquals("a".repeat(100), CollectionTitle.validated("a".repeat(100)))
        assertEquals(null, CollectionTitle.validated("a".repeat(101)))
        // The limit counts scalars, as the contract does: 100 emoji are 200 UTF-16 units.
        assertEquals("\uD83C\uDF55".repeat(100), CollectionTitle.validated("\uD83C\uDF55".repeat(100)))
        assertEquals(null, CollectionTitle.validated("\uD83C\uDF55".repeat(101)))
        // Whitespace around the title doesn't count toward it.
        assertEquals("a".repeat(100), CollectionTitle.validated("  " + "a".repeat(100) + "  "))
    }

    @Test
    fun `a group asks for a title, empty to begin with, and a tip DM does not`() {
        val group = viewModel()
        group.open(chatId, collections = true)
        assertEquals(true, group.state.value.asksForTitle)
        assertEquals("", group.state.value.collectionTitle)
        assertFalse(group.state.value.canContinueFromTitle)
        group.collectionTitleChanged("   ")
        assertFalse(group.state.value.canContinueFromTitle)
        group.collectionTitleChanged(" Dinner ")
        assertEquals(true, group.state.value.canContinueFromTitle)
        assertEquals("Dinner", group.state.value.validCollectionTitle)

        val dm = viewModel()
        dm.open(chatId, counterpartName = "Sam")
        assertFalse(dm.state.value.asksForTitle)
        assertEquals(true, dm.state.value.canContinueFromTitle)
    }

    @Test
    fun `the title sent is the trimmed one`() {
        val vm = groupVm()
        vm.collectionTitleChanged("  Dinner \n")
        vm.enter(10)

        vm.send()

        assertEquals("Dinner", sent.single().sealedTitle())
    }

    @Test
    fun `a group collection with no usable title fails before create with the generic error, never sends plaintext and is not Sent`() {
        listOf("", "   \n", "a".repeat(101)).forEach { title ->
            io.mockk.clearMocks(requests, chatCoordinator, answers = false, recordedCalls = true)
            sealCalls.clear()
            BottomBarManager.clear()
            val vm = groupVm(title)
            vm.enter(10)

            vm.send()

            assertNothingSent()
            assertEquals(emptyList(), sealCalls)
            assertFalse(vm.state.value.sendProgress.success)
            assertFalse(vm.state.value.sendProgress.loading)
            assertGenericErrorShown()
        }
    }

    @Test
    fun `a seal that fails sends nothing, shows the generic error and is not Sent, and the next send seals again`() {
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("key unavailable"))
        val vm = groupVm()
        vm.enter(10)

        vm.send()

        assertNothingSent()
        assertFalse(vm.state.value.sendProgress.success)
        assertFalse(vm.state.value.sendProgress.loading)
        assertGenericErrorShown()
        assertEquals(null, vm.state.value.collection?.sealed)

        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } answers {
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        BottomBarManager.clear()
        vm.enter(10)
        vm.send()

        assertEquals("Dinner", sent.single().sealedTitle())
        assertEquals(true, vm.state.value.sendProgress.success)
    }

    @Test
    fun `a retry under the same key seals once and sends the same nonce and ciphertext`() {
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.failure(IllegalStateException("offline"))
        val vm = groupVm()

        repeat(3) {
            vm.enter(10)
            vm.send()
        }

        assertEquals(3, sent.size)
        assertEquals(1, sealCalls.size)
        val first = (sent[0] as NewCollectionRequest).text!!
        sent.forEach { request ->
            val text = (request as NewCollectionRequest).text!!
            assertContentEquals(first.nonce, text.nonce)
            assertContentEquals(first.ciphertext, text.ciphertext)
        }
        assertEquals(1, keys.map { it.bytes.toList() }.distinct().size)
    }

    @Test
    fun `a title edited between sends mints a new key and seals the new title, not the cached one`() {
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.failure(IllegalStateException("offline"))
        val vm = groupVm()
        vm.enter(10)
        vm.send()

        vm.collectionTitleChanged("Lunch")
        vm.enter(10)
        vm.send()

        assertEquals(listOf("Dinner", "Lunch"), sent.map { it.sealedTitle() })
        assertEquals(listOf("Dinner", "Lunch"), sealCalls.map { it.title })
        assertFalse(keys[0].bytes.contentEquals(keys[1].bytes))
        assertFalse(sent[0].nonce() == sent[1].nonce())
    }

    @Test
    fun `an edited title drops the created request id, so the new request is created`() {
        val vm = groupVm()
        vm.enter(10)
        vm.send()
        assertEquals(createdId, vm.state.value.collection?.createdRequestId)

        vm.collectionTitleChanged("Lunch")
        vm.enter(10)
        assertEquals(null, vm.state.value.collection?.createdRequestId)
        vm.send()

        coVerify(exactly = 2) { requests.create(any(), any()) }
        assertEquals(listOf("Dinner", "Lunch"), sent.map { it.sealedTitle() })
    }

    @Test
    fun `an unchanged title keeps the key and the seal across Next`() {
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.failure(IllegalStateException("offline"))
        val vm = groupVm()
        vm.enter(10)
        vm.send()

        vm.collectionTitleChanged(" Dinner ")
        vm.enter(10)
        vm.send()

        assertEquals(1, sealCalls.size)
        assertContentEquals(keys[0].bytes, keys[1].bytes)
    }

    @Test
    fun `a title or amount edited while the seal is in flight is ignored, and the send goes out as confirmed`() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } coAnswers {
            sealCalls += SealCall(arg(0), arg(1), arg(2), arg(3))
            gate.await()
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        val vm = groupVm()
        vm.enter(10)
        val confirmed = vm.state.value.collection!!
        vm.send()
        assertEquals(true, vm.state.value.sendProgress.loading)

        // The creator edits the title and presses Next again while the first seal is still pending.
        vm.collectionTitleChanged("Lunch")
        vm.enter(20)
        assertEquals("Dinner", vm.state.value.collectionTitle)
        assertContentEquals(confirmed.idempotencyKey.bytes, vm.state.value.collection!!.idempotencyKey.bytes)
        gate.complete(Unit)

        assertEquals("Dinner", sent.single().sealedTitle())
        assertEquals(ten, sent.single().let { (it as NewCollectionRequest).amount })
        assertContentEquals(confirmed.idempotencyKey.bytes, keys.single().bytes)
        assertEquals(listOf("Dinner"), sealCalls.map { it.title })
    }

    @Test
    fun `an edit while Create is in flight is ignored, so the created id lands on the draft it was for`() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { requests.create(capture(sent), capture(keys)) } coAnswers {
            gate.await()
            Result.success(mockk<PaymentRequest>(relaxed = true) { every { id } returns createdId })
        }
        val vm = groupVm()
        vm.enter(10)
        vm.send()

        vm.collectionTitleChanged("Lunch")
        vm.enter(10)
        gate.complete(Unit)

        assertEquals(createdId, vm.state.value.collection?.createdRequestId)
        coVerify(exactly = 1) { chatCoordinator.sendPaymentRequest(chatId, createdId) }
    }

    @Test
    fun `a second Send while the first is sealing does not seal or create twice`() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } coAnswers {
            sealCalls += SealCall(arg(0), arg(1), arg(2), arg(3))
            gate.await()
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        val vm = groupVm()
        vm.enter(10)

        vm.send()
        vm.send()
        gate.complete(Unit)

        assertEquals(1, sealCalls.size)
        coVerify(exactly = 1) { requests.create(any(), any()) }
    }

    @Test
    fun `a moderated title shows Can't Send Request with the generic copy and is not Sent`() {
        coEvery { requests.create(any(), any()) } returns Result.failure(
            CreatePaymentRequestError.TextModerated(com.flipcash.services.models.ModerationResult.FlaggedCategory.NSFW),
        )
        val vm = groupVm()
        vm.enter(10)

        vm.send()

        val shown = BottomBarManager.messages.value.single()
        assertEquals("string ${R.string.error_title_cantSendRequest}", shown.title)
        assertEquals("string ${R.string.error_description_generic}", shown.subtitle)
        coVerify(exactly = 0) { chatCoordinator.sendPaymentRequest(any(), any()) }
        assertFalse(vm.state.value.sendProgress.success)
    }

    @Test
    fun `a tip DM sends no text and never seals, whatever the title field holds`() {
        val vm = viewModel()
        vm.open(chatId, counterpartName = "Sam")
        vm.collectionTitleChanged("Dinner")
        vm.enter(10)

        vm.send()

        assertEquals(listOf<NewPaymentRequest>(NewDmCollectionRequest(chatId, ten)), sent)
        assertEquals(emptyList(), sealCalls)
        assertEquals(null, vm.state.value.collection?.title)
    }

    // The creation tray: the keypad and title field feed the swipe directly, with no confirm sheet.

    private fun RequestMoneyViewModel.key(amount: Int) {
        amountDelegate.reset()
        amount.toString().forEach { amountDelegate.onNumber(it.digitToInt()) }
    }

    @Test
    fun `the tray sends the title as it stands at the swipe, under a new key when it changed after review`() = kotlinx.coroutines.test.runTest {
        val vm = groupVm("Dinner")
        vm.key(10)
        assertEquals(true, vm.reviewCollection())
        val reviewed = vm.state.value.collection!!.idempotencyKey

        vm.collectionTitleChanged("Lunch")
        val outcome = vm.sendFromTray()

        assertIs<RequestMoneyViewModel.CreateOutcome.Sent>(outcome)
        assertEquals(listOf("Lunch"), sent.map { it.sealedTitle() })
        assertEquals(listOf("Lunch"), sealCalls.map { it.title })
        assertFalse(reviewed.bytes.contentEquals(keys.single().bytes))
        coVerify(exactly = 1) { chatCoordinator.sendPaymentRequest(chatId, createdId) }
    }

    @Test
    fun `a tray retry with nothing changed keeps the key and the seal`() = kotlinx.coroutines.test.runTest {
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.failure(IllegalStateException("offline"))
        val vm = groupVm()
        vm.key(10)

        vm.sendFromTray()
        vm.sendFromTray()

        assertEquals(2, sent.size)
        assertEquals(1, sealCalls.size)
        assertEquals(1, keys.map { it.bytes.toList() }.distinct().size)
    }

    @Test
    fun `edits while a tray send is in flight are ignored, and a second swipe does not send twice`() = kotlinx.coroutines.test.runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } coAnswers {
            sealCalls += SealCall(arg(0), arg(1), arg(2), arg(3))
            gate.await()
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        val vm = groupVm("Dinner")
        vm.key(10)

        val first = backgroundScope.async(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { vm.sendFromTray() }
        assertEquals(true, vm.state.value.sendProgress.loading)
        vm.collectionTitleChanged("Lunch")
        vm.amountEntered()
        assertFalse(vm.reviewCollection())
        assertEquals(RequestMoneyViewModel.CreateOutcome.Skipped, vm.sendFromTray())
        gate.complete(Unit)

        assertIs<RequestMoneyViewModel.CreateOutcome.Sent>(first.await())
        assertEquals("Dinner", vm.state.value.collectionTitle)
        assertEquals(RequestMoneyViewModel.Sheet.None, vm.state.value.sheet)
        assertEquals(listOf("Dinner"), sent.map { it.sealedTitle() })
        assertEquals(1, sealCalls.size)
    }

    @Test
    fun `a tray seal failure comes back as generic copy with no alert, keeping the amount and title`() = kotlinx.coroutines.test.runTest {
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("key unavailable"))
        val vm = groupVm("Dinner")
        vm.key(10)

        val outcome = vm.sendFromTray()

        assertEquals(
            RequestMoneyViewModel.CreateOutcome.Failed(
                RequestMoneyViewModel.ErrorCopy(
                    "string ${com.flipcash.core.R.string.error_title_generic}",
                    "string ${com.flipcash.core.R.string.error_description_generic}",
                ),
            ),
            outcome,
        )
        assertNothingSent()
        assertEquals(emptyList(), BottomBarManager.messages.value)
        assertFalse(vm.state.value.sendProgress.loading)
        assertEquals("Dinner", vm.state.value.collectionTitle)
        assertEquals(ten, vm.enteredAmount())
    }

    @Test
    fun `a tray network failure comes back as the no-internet copy with no alert`() = kotlinx.coroutines.test.runTest {
        coEvery { requests.create(any(), any()) } returns Result.failure(IllegalStateException("offline"))
        val vm = groupVm()
        vm.key(10)

        val outcome = vm.sendFromTray()

        assertEquals(
            RequestMoneyViewModel.CreateOutcome.Failed(
                RequestMoneyViewModel.ErrorCopy(
                    "string ${com.flipcash.core.R.string.error_title_noInternet}",
                    "string ${com.flipcash.core.R.string.error_description_noInternet}",
                ),
            ),
            outcome,
        )
        assertEquals(emptyList(), BottomBarManager.messages.value)
        coVerify(exactly = 0) { chatCoordinator.sendPaymentRequest(any(), any()) }
    }

    @Test
    fun `the tray sends nothing at zero or with a blank group title`() = kotlinx.coroutines.test.runTest {
        val vm = groupVm("   ")
        vm.key(10)
        assertEquals(RequestMoneyViewModel.CreateOutcome.Skipped, vm.sendFromTray())

        vm.collectionTitleChanged("Dinner")
        vm.amountDelegate.reset()
        assertEquals(RequestMoneyViewModel.CreateOutcome.Skipped, vm.sendFromTray())

        assertNothingSent()
        assertEquals(emptyList(), sealCalls)
    }

    @Test
    fun `a tip DM tray send creates the dm arm with no text`() = kotlinx.coroutines.test.runTest {
        val vm = viewModel()
        vm.open(chatId, counterpartName = "Sam")
        vm.key(10)

        assertIs<RequestMoneyViewModel.CreateOutcome.Sent>(vm.sendFromTray())

        assertEquals(listOf<NewPaymentRequest>(NewDmCollectionRequest(chatId, ten)), sent)
        assertEquals(emptyList(), sealCalls)
    }

    @Test
    fun `the tray steps are Amount, Title, Review for a group and Amount, Review for a tip DM`() {
        assertEquals(RequestCreateStep.Title, RequestCreateStep.Amount.next(asksForTitle = true))
        assertEquals(RequestCreateStep.Review, RequestCreateStep.Title.next(asksForTitle = true))
        assertEquals(RequestCreateStep.Review, RequestCreateStep.Amount.next(asksForTitle = false))
        assertEquals(null, RequestCreateStep.Review.next(asksForTitle = true))
    }

    @Test
    fun `the title field drops line breaks and stops at 100 scalars`() {
        assertEquals("Dinner out", cappedTitle("Dinner\r\n out"))
        assertEquals("a".repeat(100), cappedTitle("a".repeat(120)))
        val emoji = "\uD83C\uDF55"
        assertEquals(emoji.repeat(100), cappedTitle(emoji.repeat(101)))
    }

    @Test
    fun `a tray swipe cancelled mid-seal still creates once, sends the message and clears loading`() = kotlinx.coroutines.test.runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } coAnswers {
            sealCalls += SealCall(arg(0), arg(1), arg(2), arg(3))
            gate.await()
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        val vm = groupVm()
        vm.key(10)

        val swipe = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { vm.sendFromTray() }
        swipe.cancel()
        gate.complete(Unit)

        coVerify(exactly = 1) { requests.create(any(), any()) }
        coVerify(exactly = 1) { chatCoordinator.sendPaymentRequest(chatId, createdId) }
        assertFalse(vm.state.value.sendProgress.loading)
    }

    @Test
    fun `a tray send whose message fails is Sent and offers Message Not Sent's retry`() = kotlinx.coroutines.test.runTest {
        coEvery { chatCoordinator.sendPaymentRequest(chatId, createdId) } returns Result.failure(
            com.flipcash.shared.chat.PaymentRequestNotSent("deadbeef", RuntimeException("offline")),
        )
        val vm = groupVm()
        vm.key(10)

        assertIs<RequestMoneyViewModel.CreateOutcome.Sent>(vm.sendFromTray())

        coVerify(exactly = 1) { requests.create(any(), any()) }
        assertEquals("string ${R.string.title_messageNotSent}", BottomBarManager.messages.value.single().title)
    }

    @Test
    fun `the ticket shows amounts with two decimals`() {
        assertEquals("$10.00", ten.ticketAmount())
        assertEquals("$0.00", Fiat(quarks = 0, currencyCode = CurrencyCode.USD).ticketAmount())
        assertEquals("$2.50", Fiat(quarks = 2_500_000L, currencyCode = CurrencyCode.USD).ticketAmount())
    }

    // The first-message push ask waits for the tray's ticket to settle in the chat.

    /** Records the hold and release calls in order, with the chat send between them. */
    private val ticketEvents = mutableListOf<String>()

    private val ticketObserver = object : MessageSendObserver {
        override suspend fun messageAccepted() = Unit
        override fun holdForTicket(requestId: List<Byte>) { ticketEvents += "hold" }
        override fun ticketSettled(requestId: List<Byte>) { ticketEvents += "settle" }
    }

    private fun recordSends() {
        coEvery { chatCoordinator.sendPaymentRequest(chatId, createdId) } coAnswers {
            ticketEvents += "send"
            Result.success(mockk(relaxed = true))
        }
    }

    @Test
    fun `a tray send arms the ticket hold before the chat message goes out`() = kotlinx.coroutines.test.runTest {
        recordSends()
        val vm = viewModel(ticketObserver).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)

        assertIs<RequestMoneyViewModel.CreateOutcome.Sent>(vm.sendFromTray())

        // Acceptance lands inside the send, before any flight exists, so the hold comes first and
        // nothing releases it until the flight (or the tray closing) does.
        assertEquals(listOf("hold", "send"), ticketEvents)
    }

    @Test
    fun `a flown ticket is released by its flight, not by the tray closing`() = kotlinx.coroutines.test.runTest {
        recordSends()
        val vm = viewModel(ticketObserver).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)
        vm.sendFromTray()

        vm.trayClosed(flownRequestId = createdId)

        assertEquals(listOf("hold", "send"), ticketEvents)
    }

    @Test
    fun `a tray that closes with no flight releases the ticket once`() = kotlinx.coroutines.test.runTest {
        recordSends()
        val vm = viewModel(ticketObserver).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)
        vm.sendFromTray()

        vm.trayClosed(flownRequestId = null)
        vm.trayClosed(flownRequestId = null)

        assertEquals(listOf("hold", "send", "settle"), ticketEvents)
    }

    @Test
    fun `a send that is not from the tray never holds`() = kotlinx.coroutines.test.runTest {
        recordSends()
        val vm = viewModel(ticketObserver)
        vm.open(chatId, collections = true)
        vm.collectionTitleChanged("Dinner")
        vm.enter(10)

        vm.send()
        vm.trayClosed(flownRequestId = null)

        assertEquals(listOf("send"), ticketEvents)
    }

    @Test
    fun `a failed Create holds nothing`() = kotlinx.coroutines.test.runTest {
        recordSends()
        coEvery { requests.create(capture(sent), capture(keys)) } returns Result.failure(IllegalStateException("offline"))
        val vm = viewModel(ticketObserver).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)

        vm.sendFromTray()
        vm.trayClosed(flownRequestId = null)

        assertEquals(emptyList(), ticketEvents)
    }

    @Test
    fun `a tray swipe cancelled before the hold is armed never arms it`() = kotlinx.coroutines.test.runTest {
        recordSends()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } coAnswers {
            gate.await()
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        val vm = viewModel(ticketObserver).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)

        val swipe = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { vm.sendFromTray() }
        swipe.cancel()
        assertEquals(emptyList(), ticketEvents, "the send has not reached the hold yet")
        gate.complete(Unit)

        // No ticket will fly for a cancelled swipe, so nothing is held: the message still goes out.
        assertEquals(listOf("send"), ticketEvents)
    }

    @Test
    fun `a tray swipe cancelled after the hold is armed releases it once the send finishes`() = kotlinx.coroutines.test.runTest {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { chatCoordinator.sendPaymentRequest(chatId, createdId) } coAnswers {
            ticketEvents += "send"
            gate.await()
            Result.success(mockk(relaxed = true))
        }
        val vm = viewModel(ticketObserver).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)

        val swipe = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) { vm.sendFromTray() }
        assertEquals(listOf("hold", "send"), ticketEvents, "armed, the message is in flight")
        swipe.cancel()
        assertEquals(listOf("hold", "send"), ticketEvents, "the send is still running")
        gate.complete(Unit)

        assertEquals(listOf("hold", "send", "settle"), ticketEvents)
    }

    // The whole seam: a real ask, the tray's send, and the real flight's phases in the order the
    // overlay drives them (accept, launch, settle, finish).

    private class MemoryPushPromptStore : PushPromptStore {
        override suspend fun firstMessageAskDone() = false
        override suspend fun markFirstMessageAskDone() = Unit
        override suspend fun deniedAt(): Long? = null
        override suspend fun setDeniedAt(time: Long) = Unit
        override suspend fun dismissedAt(): Long? = null
        override suspend fun setDismissedAt(time: Long) = Unit
        override suspend fun reset() = Unit
    }

    private suspend fun assertAskWaitsForTheFlight(reducedMotion: Boolean) {
        val ask = FirstMessagePushAsk(MemoryPushPromptStore(), allowsPushAsk = { true })
        val flight = RequestSendFlight(onSettled = ask::ticketSettled)
        // The chat send reports server acceptance from inside sendMessage, as MessagingDelegate does.
        coEvery { chatCoordinator.sendPaymentRequest(chatId, createdId) } coAnswers {
            ask.messageAccepted()
            Result.success(mockk(relaxed = true))
        }
        val vm = viewModel(ask).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)

        val outcome = assertIs<RequestMoneyViewModel.CreateOutcome.Sent>(vm.sendFromTray())
        assertFalse(ask.pending.value, "accepted, but the ticket is still in the tray")

        val bounds = Rect(0f, 0f, 100f, 100f)
        assertTrue(flight.launch(outcome.requestId, bounds, reducedMotion))
        assertFalse(ask.pending.value, "launched, not landed")

        if (!reducedMotion) {
            flight.reportSlot(outcome.requestId, bounds)
            assertTrue(flight.beginSettle())
            assertFalse(ask.pending.value, "settling into the thread")
        }
        flight.land()
        assertEquals(FlightPhase.Landed, flight.phase)
        assertFalse(ask.pending.value, "landed, receipt label still arriving")

        flight.finish()
        assertTrue(ask.pending.value, "settled: the prompt is now due")
        assertTrue(ask.begin(), "the gate recheck still passes")

        // The release is spent: the trailing tray-close signal does nothing.
        vm.trayClosed(flownRequestId = outcome.requestId)
        flight.finish()
        assertFalse(ask.pending.value, "the ask was taken by begin(); nothing re-raises it")
        assertFalse(ask.begin(), "and it is offered once")
    }

    @Test
    fun `the push ask waits for the ticket to settle in normal motion`() = kotlinx.coroutines.test.runTest {
        assertAskWaitsForTheFlight(reducedMotion = false)
    }

    @Test
    fun `the push ask waits for the ticket to settle in reduced motion`() = kotlinx.coroutines.test.runTest {
        assertAskWaitsForTheFlight(reducedMotion = true)
    }

    @Test
    fun `a send that throws releases the hold at once`() = kotlinx.coroutines.test.runTest {
        coEvery { chatCoordinator.sendPaymentRequest(chatId, createdId) } coAnswers {
            ticketEvents += "send"
            throw IllegalStateException("db write failed")
        }
        val vm = viewModel(ticketObserver).also { it.open(chatId, collections = true); it.collectionTitleChanged("Dinner") }
        vm.key(10)

        runCatching { vm.sendFromTray() }

        assertEquals(listOf("hold", "send", "settle"), ticketEvents)
    }
}
