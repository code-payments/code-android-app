package com.flipcash.app.messenger.internal.request

import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.models.CreatePaymentRequestError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.paymentrequest.NewCollectionRequest
import com.flipcash.services.models.paymentrequest.NewPaymentRequest
import com.flipcash.services.models.paymentrequest.NewSplitRequest
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.PaymentRequests
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.financial.Rate
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

/** What Create is sent: the amount the keypad shows, for the members still in the group. */
@OptIn(ExperimentalCoroutinesApi::class)
class RequestMoneySharesTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val viewer = listOf<Byte>(1)
    private val chatId = ChatId(ByteArray(1))
    private val requests = mockk<PaymentRequests>(relaxed = true)
    private val crypto = mockk<GroupContentCrypto>(relaxed = true)
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val exchange = mockk<Exchange>(relaxed = true)
    private val userManager = mockk<UserManager>(relaxed = true)
    private val rosters = mockk<GroupRosters>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true)
    private val roster = MutableStateFlow(mapOf(chatId to listOf(member(1), member(2), member(3))))
    private val sent = mutableListOf<NewPaymentRequest>()

    private fun member(n: Int) = mockk<ChatMember>(relaxed = true) { every { userId } returns listOf(n.toByte()) }

    @Before
    fun setUp() {
        every { userManager.accountId } returns viewer
        every { exchange.preferredRate } returns Rate.oneToOne
        every { exchange.observePreferredRate() } returns emptyFlow()
        every { exchange.getCurrency(any()) } returns Currency(code = "USD", name = "US Dollar", symbol = "$")
        every { resources.getString(any<Int>()) } returns "text"
        every { resources.getString(any<Int>(), *anyVararg()) } returns "text"
        every { rosters.state } returns roster
        coEvery { requests.resolvedPage(any(), any()) } returns Result.failure(IllegalStateException("no history"))
        coEvery { crypto.sealPaymentRequestText(any(), any(), any(), any()) } returns Result.success(mockk(relaxed = true))
        coEvery { requests.create(capture(sent), any()) } returns Result.success(mockk(relaxed = true))
    }

    private fun viewModel(collections: Boolean = false) = RequestMoneyViewModel(
        exchange = exchange,
        resources = resources,
        requests = requests,
        rosters = rosters,
        crypto = crypto,
        chatCoordinator = chatCoordinator,
        userManager = userManager,
        analytics = RecordingAnalytics(),
    ).also { vm ->
        vm.open(chatId, collections)
        if (!collections) vm.newRequest()
    }

    // 2.01 as a Double is 2.00999…, one of the cent amounts that lands a quark short when truncated.
    private fun RequestMoneyViewModel.enter201() {
        amountDelegate.onNumber(2)
        amountDelegate.onDecimal()
        amountDelegate.onNumber(0)
        amountDelegate.onNumber(1)
        amountEntered()
    }

    @Test
    fun `each share is the cent amount entered, not a quark short of it`() {
        val vm = viewModel()
        vm.enter201()
        vm.requestConfirm()

        vm.send()

        val split = sent.single() as NewSplitRequest
        assertEquals(listOf(2_010_000L, 2_010_000L, 2_010_000L), split.shares.map { it.amount.quarks })
    }

    @Test
    fun `a collection asks for the cent amount entered, not a quark short of it`() {
        val vm = viewModel(collections = true)
        vm.collectionTitleChanged("Dinner")
        vm.enter201()

        vm.send()

        assertEquals(2_010_000L, (sent.single() as NewCollectionRequest).amount.quarks)
    }

    @Test
    fun `after Invalid Shares, the retry leaves out the member the reloaded roster no longer has`() {
        coEvery { requests.create(capture(sent), any()) } returns
            Result.failure(CreatePaymentRequestError.InvalidShares()) andThen
            Result.success(mockk(relaxed = true))
        val vm = viewModel()
        vm.amountDelegate.onNumber(5)
        vm.amountEntered()
        vm.requestConfirm()
        // Member 3 leaves after the draft is built; the reload after the rejection is the first to see it.
        coEvery { rosters.load(chatId) } answers {
            val members = listOf(member(1), member(2))
            roster.value = mapOf(chatId to members)
            Result.success(members)
        }
        vm.send()

        vm.requestConfirm()
        vm.send()

        val (first, retry) = sent.map { (it as NewSplitRequest).shares.map { share -> share.userId } }
        assertEquals(listOf(viewer, listOf<Byte>(2), listOf<Byte>(3)), first)
        assertEquals(listOf(viewer, listOf<Byte>(2)), retry)
    }
}
