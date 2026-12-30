package com.flipcash.app.messenger.internal.screens.profile

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.contacts.ContactCoordinator
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.messenger.internal.payment.DefaultStartChattingPayer
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.services.chat.E2eePolicy
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.controllers.ResolverController
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.chat.internal.ChatIdGenerator
import com.getcode.opencode.internal.manager.VerifiedState
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.accounts.AccountCluster
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The profile's "Start Chatting" payment through the real payer and tip delegate, with only the
 * transfer itself stubbed: a transfer that went out with no answer may have paid, so it must not
 * be offered again, reported as failed, or shown as a success.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatProfileUncertainPaymentTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val store = ViewModelStore()
    private val profileJobs = mutableListOf<Job>()

    private val viewer: List<Byte> = List(16) { 1 }
    private val theirId: List<Byte> = List(16) { 2 }
    private val otherId: List<Byte> = List(16) { 3 }
    private val secondAccount: List<Byte> = List(16) { 9 }

    /** The account signed in on the device right now; a switch changes it mid-payment. */
    @Volatile private var liveAccount: List<Byte> = viewer

    private fun tipDm(a: List<Byte>, b: List<Byte>) = ChatIdGenerator().generate(ChatType.TIP_DM, a, b)

    /** The viewer's DM with Sally. */
    private val dmChatId = tipDm(viewer, theirId)
    private val members = MutableStateFlow<List<ChatMember>>(emptyList())
    private val memberFlows = java.util.concurrent.ConcurrentHashMap<ChatId, MutableStateFlow<List<ChatMember>>>()
    private fun membersOf(chatId: ChatId) =
        memberFlows.getOrPut(chatId) { if (chatId == dmChatId) members else MutableStateFlow(emptyList()) }
    private val fee = MutableStateFlow<Fiat?>(Fiat(1, CurrencyCode.USD))

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        // Derived from whoever is signed in, as DmChatResolverDelegate does.
        coEvery { generateChatId(any()) } coAnswers { Result.success(tipDm(liveAccount, firstArg())) }
        every { observeMembers(any()) } answers { membersOf(firstArg()) }
        every { observeMetadata(any()) } returns flowOf(null)
    }

    // The edges of the real payment path.
    private val token = mockk<Token>(relaxed = true)
    private val tokenCoordinator = mockk<TokenCoordinator>(relaxed = true) {
        every { observeSelectedTokenMint() } returns flowOf(token.address)
        every { tokenBalances } returns flowOf(listOf(mockk<TokenWithBalance>(relaxed = true) {
            every { this@mockk.token } returns this@ChatProfileUncertainPaymentTest.token
        }))
        every { balanceForToken(any<Token>()) } returns Fiat(100, CurrencyCode.USD)
    }
    private val exchange = mockk<Exchange>(relaxed = true) { every { preferredRate } returns Rate.oneToOne }
    private val resolverController = mockk<ResolverController>(relaxed = true) {
        coEvery { resolve(userId = any()) } returns Result.success(mockk<PublicKey>(relaxed = true))
    }
    private val transactionController = mockk<TransactionController>(relaxed = true) {
        every { limits } returns MutableStateFlow(null)
    }
    private val calculator = mockk<VerifiedFiatCalculator> {
        coEvery { compute(any(), any(), any(), any()) } returns Result.success(
            VerifiedFiat(
                localFiat = LocalFiat(
                    underlyingTokenAmount = Fiat(1, CurrencyCode.USD),
                    nativeAmount = Fiat(1, CurrencyCode.USD),
                    rate = Rate.oneToOne,
                    mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"),
                ),
                verifiedState = mockk<VerifiedState>(relaxed = true),
            ),
        )
    }

    // The profile watches members too. Signal only the delegate's subscription.
    private val settlementDm = CompletableDeferred<ChatId>()
    private val cluster = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns PublicKey(List(32) { 1 })
        every { withTimelockForToken(any()) } returns this@mockk
    }
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountCluster } returns cluster
        every { accountId } answers { liveAccount }
    }
    private val tips = TipPaymentDelegate(
        resolverController,
        transactionController,
        tokenCoordinator,
        object : ChatCoordinator by chatCoordinator {
            override fun observeMembers(chatId: ChatId) = membersOf(chatId).onSubscription {
                settlementDm.complete(chatId)
            }
        },
        exchange,
        userManager,
        mockk<UserFlagsCoordinator>(relaxed = true),
    )

    /** A payer as each profile gets one, sharing [tips] as the app-wide delegate. */
    private fun payer() = DefaultStartChattingPayer(
        tokenCoordinator = tokenCoordinator,
        exchange = exchange,
        userManager = userManager,
        verifiedFiatCalculator = calculator,
        tipPaymentDelegate = tips,
        purchaseMethodController = mockk<PurchaseMethodController>(relaxed = true),
        analytics = RecordingAnalytics(),
        resources = mockk<ResourceHelper>(relaxed = true),
        chatCoordinator = chatCoordinator,
    )

    private fun viewModel(payer: DefaultStartChattingPayer = payer()) = ChatProfileViewModel(
        contactCoordinator = mockk<ContactCoordinator>(relaxed = true),
        userManager = mockk<UserManager> { every { accountId } returns viewer },
        featureFlags = mockk<FeatureFlagController>(relaxed = true),
        blocklist = mockk<BlocklistCoordinator>(relaxed = true) {
            every { observeIsBlocked(any()) } returns MutableStateFlow(false)
        },
        profiles = mockk<ProfileController>(),
        dispatchers = TestDispatcherProvider(mainCoroutineRule.dispatcher),
        resources = mockk<ResourceHelper>(relaxed = true),
        chatCoordinator = chatCoordinator,
        // The fee the sheet offers; the payment itself goes through [tips].
        tipPaymentDelegate = mockk<TipPaymentDelegate>(relaxed = true) {
            every { startChattingFee(any()) } returns fee
        },
        e2eePolicy = mockk<E2eePolicy>(),
        startChattingPayer = payer,
        analytics = RecordingAnalytics(),
    ).also { model ->
        store.put(Any(), model)
        profileJobs += model.viewModelScope.coroutineContext.job
    }

    @Before
    fun setUp() = BottomBarManager.clear()

    @After
    fun tearDown() = runTest {
        // A hold released on Default can already be resuming a profile's collectors.
        // Clearing the store cancels them, but Main must stay installed until they finish.
        store.clear()
        profileJobs.joinAll()
        BottomBarManager.clear()
    }

    private fun transferFails(cause: Throwable) {
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            Result.failure(cause)
    }

    private fun show(model: ChatProfileViewModel, id: List<Byte>) = model.dispatchEvent(
        ChatProfileViewModel.Event.OnParticipantSet(
            ChatParticipant.TipUser(
                userId = id,
                profile = UserProfile(
                    displayName = if (id == theirId) "Sally" else "Bob",
                    socialAccounts = emptyList(),
                    phoneNumber = null,
                    email = null,
                    joinedAt = Instant.fromEpochSeconds(1_710_000_000),
                    userId = id,
                    username = null,
                ),
            ),
            isFullProfile = true,
        ),
    )

    /** Slides the fee sheet as a person would: it opens if it is down, then the offer it drew is confirmed. */
    private fun ChatProfileViewModel.confirm() {
        if (!stateFlow.value.paymentSheetVisible) dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        stateFlow.value.paymentOffer?.let { dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(it)) }
    }

    private fun TestScope.events(model: ChatProfileViewModel): MutableList<ChatProfileViewModel.Event> {
        val seen = mutableListOf<ChatProfileViewModel.Event>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { model.eventFlow.toList(seen) }
        return seen
    }

    private fun List<ChatProfileViewModel.Event>.openedChat() = any { it is ChatProfileViewModel.Event.OpenChat }

    private fun transfers(times: Int) = coVerify(exactly = times) {
        transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any())
    }

    @Test
    fun `a paid opener opens the DM once its members arrive`() = runTest {
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            Result.success(mockk(relaxed = true))
        val model = viewModel()
        show(model, theirId)
        val seen = events(model)

        model.confirm()
        assertTrue(model.stateFlow.value.sendProgress.success)
        members.value = listOf(mockk())
        advanceTimeBy(1_000)

        transfers(1)
        assertTrue(seen.openedChat())
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a transfer with no answer is not offered again, even after visiting someone else`() = runTest {
        transferFails(IllegalStateException("stream timeout"))
        val model = viewModel()
        show(model, theirId)

        model.confirm()
        // Neither a success nor a failure: the sheet waits on the DM.
        assertTrue(model.stateFlow.value.sendProgress.loading)
        assertFalse(model.stateFlow.value.sendProgress.success)
        advanceTimeBy(11_000)

        show(model, otherId)
        show(model, theirId)
        model.confirm()
        advanceTimeBy(11_000)

        transfers(1)
        assertEquals(ProfilePinnedAction.OpeningChat, model.stateFlow.value.pinnedAction)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a transfer with no answer opens the DM if it turns up`() = runTest {
        transferFails(IllegalStateException("stream timeout"))
        val model = viewModel()
        show(model, theirId)
        val seen = events(model)

        model.confirm()
        advanceTimeBy(2_000)
        members.value = listOf(mockk())
        advanceTimeBy(1_000)

        transfers(1)
        // Fetched by the view model, since the delegate only loads the DM after a completed transfer.
        coVerify(exactly = 1) { chatCoordinator.loadMessages(dmChatId) }
        assertTrue(seen.single { it is ChatProfileViewModel.Event.OpenChat }
            .let { (it as ChatProfileViewModel.Event.OpenChat).chatId == dmChatId })
        assertFalse(model.stateFlow.value.paymentSheetVisible)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a DM that turns up while someone else is on screen opens nothing`() = runTest {
        transferFails(IllegalStateException("stream timeout"))
        val model = viewModel()
        show(model, theirId)
        val seen = events(model)

        model.confirm()
        show(model, otherId)
        members.value = listOf(mockk())
        advanceTimeBy(1_000)

        transfers(1)
        assertFalse(seen.openedChat())
    }

    @Test
    fun `an intent the server already holds is not paid again`() = runTest {
        transferFails(SubmitIntentError.StaleState(listOf("intent already exists")))
        val model = viewModel()
        show(model, theirId)

        model.confirm()
        advanceTimeBy(11_000)
        model.confirm()
        advanceTimeBy(11_000)

        transfers(1)
        assertEquals(ProfilePinnedAction.OpeningChat, model.stateFlow.value.pinnedAction)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a refused transfer is reported and can be tried again`() = runTest {
        for (refusal in listOf(
            SubmitIntentError.Denied(listOf("insufficient balance")),
            SubmitIntentError.InvalidIntent(listOf("bad")),
            SubmitIntentError.Signature(listOf("bad signature")),
        )) {
            BottomBarManager.clear()
            io.mockk.clearMocks(transactionController, chatCoordinator, answers = false)
            transferFails(refusal)
            val model = viewModel()
            show(model, theirId)

            model.confirm()
            assertEquals(1, BottomBarManager.messages.value.size, "$refusal")
            assertTrue(model.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting, "$refusal")
            model.confirm()

            transfers(2)
            coVerify(exactly = 0) { chatCoordinator.loadMessages(any()) }
        }
    }

    @Test
    fun `a payment that fails before any transfer is reported and can be tried again`() = runTest {
        coEvery { resolverController.resolve(userId = any()) } returns Result.failure(IllegalStateException("resolve failed"))
        val model = viewModel()
        show(model, theirId)

        model.confirm()
        assertEquals(1, BottomBarManager.messages.value.size)
        assertTrue(model.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
        model.confirm()

        transfers(0)
        coVerify(exactly = 2) { resolverController.resolve(userId = theirId) }
    }

    @Test
    fun `a profile closed while the DM is awaited opens nothing`() = runTest {
        transferFails(IllegalStateException("stream timeout"))
        val model = viewModel()
        show(model, theirId)
        val seen = events(model)

        model.confirm()
        advanceTimeBy(2_000)
        store.clear()
        members.value = listOf(mockk())
        advanceTimeBy(1_000)

        transfers(1)
        assertFalse(seen.openedChat())
    }

    /** Waits, in real time, for the delegate's own scope to settle what [payer] holds. */
    private suspend fun heldBy(payer: DefaultStartChattingPayer, until: (Set<List<Byte>>) -> Boolean) =
        withContext(Dispatchers.Default) { withTimeout(5_000) { payer.observeHeld().first(until) } }

    @Test
    fun `a profile closed mid-transfer and reopened does not pay again`() = runTest {
        val answer = CompletableDeferred<Unit>()
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            answer.await()
            Result.success(mockk(relaxed = true))
        }
        val first = viewModel()
        show(first, theirId)
        first.confirm()
        // Closed while the transfer is out: whether it landed is unknown.
        store.clear()

        val reopened = viewModel()
        show(reopened, theirId)
        assertEquals(ProfilePinnedAction.OpeningChat, reopened.stateFlow.value.pinnedAction)
        reopened.dispatchEvent(ChatProfileViewModel.Event.ShowPaymentSheet)
        reopened.stateFlow.value.paymentOffer?.let {
            reopened.dispatchEvent(ChatProfileViewModel.Event.ConfirmStartChatting(it))
        }
        advanceTimeBy(11_000)

        transfers(1)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a transfer with no answer holds the person for a reopened profile until the DM shows`() = runTest {
        transferFails(IllegalStateException("stream timeout"))
        val first = viewModel()
        show(first, theirId)
        first.confirm()
        advanceTimeBy(2_000)
        store.clear()

        val payer = payer()
        val reopened = viewModel(payer)
        show(reopened, theirId)
        reopened.confirm()
        advanceTimeBy(11_000)
        transfers(1)
        assertEquals(ProfilePinnedAction.OpeningChat, reopened.stateFlow.value.pinnedAction)

        members.value = listOf(mockk())
        heldBy(payer) { theirId !in it }
        assertTrue(reopened.stateFlow.value.pinnedAction is ProfilePinnedAction.OpenChat)
        transfers(1)
    }

    @Test
    fun `a refused transfer frees the person for a reopened profile`() = runTest {
        transferFails(SubmitIntentError.Denied(listOf("insufficient balance")))
        val first = viewModel()
        show(first, theirId)
        first.confirm()
        store.clear()

        val reopened = viewModel()
        show(reopened, theirId)
        assertTrue(reopened.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
        reopened.confirm()

        transfers(2)
    }

    @Test
    fun `a payment blocked before the transfer frees the person for a reopened profile`() = runTest {
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            Result.success(mockk(relaxed = true))
        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(0, CurrencyCode.USD)
        val first = viewModel()
        show(first, theirId)
        first.confirm()
        store.clear()
        transfers(0)

        every { tokenCoordinator.balanceForToken(any<Token>()) } returns Fiat(100, CurrencyCode.USD)
        val reopened = viewModel()
        show(reopened, theirId)
        assertTrue(reopened.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
        reopened.confirm()

        transfers(1)
    }

    @Test
    fun `another account on the device is not held by this one's payment`() = runTest {
        transferFails(IllegalStateException("stream timeout"))
        val first = viewModel()
        show(first, theirId)
        first.confirm()
        advanceTimeBy(11_000)

        liveAccount = secondAccount
        val other = viewModel(payer())
        show(other, theirId)
        assertTrue(other.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
        other.confirm()

        transfers(2)
    }

    /** The transfer as TransactionController makes it: a price with no proof is never sent. */
    private fun transfersNeedProof() {
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            if (firstArg<VerifiedFiat>().verifiedState == null) Result.failure(IllegalStateException("No verified state"))
            else Result.success(mockk(relaxed = true))
        }
    }

    private fun priced(proof: VerifiedState?) = Result.success(
        VerifiedFiat(
            localFiat = LocalFiat(
                underlyingTokenAmount = Fiat(1, CurrencyCode.USD),
                nativeAmount = Fiat(1, CurrencyCode.USD),
                rate = Rate.oneToOne,
                mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"),
            ),
            verifiedState = proof,
        ),
    )

    @Test
    fun `a price with no proof is refused before the transfer and the next payment goes through`() = runTest {
        transfersNeedProof()
        // A USDF price can come back without the proof the transfer must carry.
        coEvery { calculator.compute(any(), any(), any(), any()) } returns priced(proof = null)
        val first = viewModel()
        show(first, theirId)

        first.confirm()
        assertEquals(1, BottomBarManager.messages.value.size)
        assertTrue(first.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
        transfers(0)
        store.clear()

        BottomBarManager.clear()
        coEvery { calculator.compute(any(), any(), any(), any()) } returns priced(proof = mockk(relaxed = true))
        val reopened = viewModel()
        show(reopened, theirId)
        assertTrue(reopened.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
        reopened.confirm()

        transfers(1)
        assertTrue(reopened.stateFlow.value.sendProgress.success)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `an account switch mid-transfer is settled only by the paying account's DM`() = runTest {
        // The second account already talks to Sally, so its DM has members.
        val secondDm = tipDm(secondAccount, theirId)
        membersOf(secondDm).value = listOf(mockk())
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            liveAccount = secondAccount
            Result.failure(IllegalStateException("stream timeout"))
        }
        val first = viewModel()
        show(first, theirId)
        val seen = events(first)
        first.confirm()
        assertEquals(dmChatId, settlementDm.await())
        advanceTimeBy(11_000)
        assertFalse(seen.any { it is ChatProfileViewModel.Event.OpenChat && it.chatId == secondDm })
        store.clear()

        // Back on the paying account: the payment may have landed, so it is not offered again.
        liveAccount = viewer
        val payer = payer()
        val reopened = viewModel(payer)
        show(reopened, theirId)
        assertEquals(ProfilePinnedAction.OpeningChat, reopened.stateFlow.value.pinnedAction)
        reopened.confirm()
        advanceTimeBy(11_000)
        transfers(1)

        // Its own DM turning up is what lets it go.
        members.value = listOf(mockk())
        heldBy(payer) { theirId !in it }
        transfers(1)
    }

    @Test
    fun `a payment cancelled mid-transfer across an account switch stays held until its own DM shows`() = runTest {
        val secondDm = tipDm(secondAccount, theirId)
        membersOf(secondDm).value = listOf(mockk())
        val answer = CompletableDeferred<Unit>()
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            liveAccount = secondAccount
            answer.await()
            Result.success(mockk(relaxed = true))
        }
        val first = viewModel()
        show(first, theirId)
        first.confirm()
        // Closed while the transfer is out, after the switch: whether it landed is unknown.
        store.clear()
        assertEquals(dmChatId, settlementDm.await())

        liveAccount = viewer
        val payer = payer()
        val reopened = viewModel(payer)
        show(reopened, theirId)
        assertEquals(ProfilePinnedAction.OpeningChat, reopened.stateFlow.value.pinnedAction)
        reopened.confirm()
        advanceTimeBy(11_000)
        transfers(1)

        members.value = listOf(mockk())
        heldBy(payer) { theirId !in it }
        transfers(1)
    }

    @Test
    fun `an account switch while the recipient resolves sends nothing and frees the person`() = runTest {
        membersOf(tipDm(secondAccount, theirId)).value = listOf(mockk())
        coEvery { transactionController.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) } returns
            Result.success(mockk(relaxed = true))
        coEvery { resolverController.resolve(userId = any()) } coAnswers {
            liveAccount = secondAccount
            Result.success(mockk<PublicKey>(relaxed = true))
        }
        val first = viewModel()
        show(first, theirId)
        first.confirm()
        assertTrue(theirId !in tips.startChatHolds(viewer).first())
        store.clear()
        transfers(0)

        liveAccount = viewer
        coEvery { resolverController.resolve(userId = any()) } returns Result.success(mockk<PublicKey>(relaxed = true))
        val reopened = viewModel()
        show(reopened, theirId)
        assertTrue(reopened.stateFlow.value.pinnedAction is ProfilePinnedAction.StartChatting)
        reopened.confirm()

        transfers(1)
    }
}
