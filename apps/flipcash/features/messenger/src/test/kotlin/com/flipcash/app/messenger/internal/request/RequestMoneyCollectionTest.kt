package com.flipcash.app.messenger.internal.request

import com.flipcash.analytics.ChatKind
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.PaymentRequestEvents
import com.flipcash.app.analytics.RecordingAnalytics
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
import kotlinx.coroutines.cancel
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

    private fun viewModel() = RequestMoneyViewModel(
        exchange = exchange,
        resources = resources,
        requests = requests,
        rosters = rosters,
        crypto = crypto,
        chatCoordinator = chatCoordinator,
        userManager = userManager,
        analytics = analytics,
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

    private fun assertNetworkAlertShown() {
        val shown = BottomBarManager.messages.value.single()
        assertEquals("string ${com.flipcash.core.R.string.error_title_noInternet}", shown.title)
        assertEquals("string ${com.flipcash.core.R.string.error_description_noInternet}", shown.subtitle)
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
    fun `a group collection with no usable title fails before create, never sends plaintext and is not Sent`() {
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
            assertNetworkAlertShown()
        }
    }

    @Test
    fun `a seal that fails sends nothing and is not Sent, and the next send seals again`() {
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } returns
            Result.failure(java.io.IOException("key unavailable"))
        val vm = groupVm()
        vm.enter(10)

        vm.send()

        assertNothingSent()
        assertFalse(vm.state.value.sendProgress.success)
        assertFalse(vm.state.value.sendProgress.loading)
        assertNetworkAlertShown()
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
    fun `a title edited while the seal is in flight is not stored under the new key, and nothing is created for the old one`() {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } coAnswers {
            sealCalls += SealCall(arg(0), arg(1), arg(2), arg(3))
            gate.await()
            Result.success(sealed(arg(2), nonce = ++nonceCounter))
        }
        val vm = groupVm()
        vm.enter(10)
        vm.send()
        assertEquals(true, vm.state.value.sendProgress.loading)

        // The creator edits the title and presses Next again while the first seal is still pending.
        vm.collectionTitleChanged("Lunch")
        vm.enter(10)
        val rekeyed = vm.state.value.collection!!
        gate.complete(Unit)

        assertNothingSent()
        assertEquals(null, vm.state.value.collection?.sealed)
        assertContentEquals(rekeyed.idempotencyKey.bytes, vm.state.value.collection!!.idempotencyKey.bytes)
        assertFalse(vm.state.value.sendProgress.loading)
        assertFalse(vm.state.value.sendProgress.success)

        // Sending the new draft seals and sends the new title, under the new key.
        vm.send()

        assertEquals("Lunch", sent.single().sealedTitle())
        assertContentEquals(rekeyed.idempotencyKey.bytes, keys.single().bytes)
        assertEquals(listOf("Dinner", "Lunch"), sealCalls.map { it.title })
    }

    @Test
    fun `a request created while the draft was re-keyed does not become the new draft's created id`() {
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

        assertEquals(null, vm.state.value.collection?.createdRequestId)
        // The first request is live whatever happened to the draft, so its message still goes out.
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
}
