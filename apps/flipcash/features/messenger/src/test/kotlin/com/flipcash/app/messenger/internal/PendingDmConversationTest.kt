package com.flipcash.app.messenger.internal

import android.net.Uri
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.lifecycle.ViewModelStore
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.messenger.internal.ChatViewModel.Event
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.messenger.internal.request.PendingDmStart
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.controllers.BlocklistController
import com.flipcash.services.controllers.ResolverController
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.chat.StartChatParameters
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.media.ChatMediaUploadState
import com.flipcash.shared.chat.media.DmPhotoBinding
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import java.io.File
import java.util.concurrent.TimeoutException
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A DM with someone the viewer has no chat with is drawn by the ordinary conversation, seeded with
 * the recipient and no chat id. These hold what makes that safe: nothing that needs a real chat runs
 * before the first send, and the first send is the one thing that creates it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PendingDmConversationTest {

    @get:Rule
    var instantExecutorRule = InstantTaskExecutorRule()

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val recipient: ID = List(32) { 3.toByte() }
    private val roster = ChatId(ByteArray(32) { 5 })
    private val created = ChatId(ByteArray(32) { 9 })
    private val viewer: ID = List(32) { 4.toByte() }
    private val senderProfiles = MutableSharedFlow<Map<String, UserProfile>>(replay = 1)
    private val userManager = mockk<UserManager>(relaxed = true) {
        every { accountId } returns viewer
        every { authState } returns AuthState.Ready
    }
    private val blocked = MutableStateFlow(false)
    private val blocklist = mockk<BlocklistCoordinator>(relaxed = true) {
        every { observeIsBlocked(any()) } returns blocked
    }
    private val blocklistController = mockk<BlocklistController>(relaxed = true) {
        coEvery { isBlocked(any()) } returns Result.success(false)
    }

    private val keys = mutableListOf<IdempotencyKey>()
    private var createFailures = 0

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        every { observeSenderProfiles() } returns senderProfiles
        every { currentSenderProfiles() } returns null
        every { observeMediaSendProgress() } returns emptyFlow()
        every { transcriptCatchUps() } returns MutableSharedFlow()
        coEvery { create(any(), capture(keys)) } coAnswers {
            if (createFailures > 0) {
                createFailures -= 1
                Result.failure(IllegalStateException("DENIED"))
            } else {
                Result.success(mockk<ChatMetadata>(relaxed = true) { every { chatId } returns created })
            }
        }
        coEvery { sendMessage(any(), any(), any(), any(), any()) } returns
            Result.success(mockk<ChatMessage>(relaxed = true))
        // No chat with the recipient yet, so the first send starts one.
        coEvery { getChatId(recipient) } returns Result.failure(IllegalStateException("NOT_FOUND"))
        coEvery { generateChatId(recipient) } returns Result.success(created)
    }

    private fun route(draft: String = "Hey") = AppRoute.Messaging.PendingDm(
        recipient = recipient,
        recipientName = "Ted",
        rosterProof = roster,
        draft = draft,
    )

    private fun viewModel(draft: String = "Hey") = chatViewModel(
        dispatcher = mainCoroutineRule.dispatcher,
        chatCoordinator = chatCoordinator,
        userManager = userManager,
        blocklist = blocklist,
        blocklistController = blocklistController,
        pendingDm = route(draft),
    )

    private val members = listOf(viewer, recipient).map { ChatMember(it, UserProfile.Empty, emptyList()) }
    private val group = ChatMetadata(roster, ChatType.GROUP, members, null, Instant.fromEpochSeconds(0), isPrivate = true)
    private val dm = ChatMetadata(created, ChatType.TIP_DM, members, null, Instant.fromEpochSeconds(0), useE2ee = true)
    private val rosters = mockk<GroupRosters>(relaxed = true) {
        every { state } returns MutableStateFlow(emptyMap())
        every { confirmedRoster(roster) } returns members
        coEvery { load(roster) } returns Result.success(members)
    }
    private val payer = mockk<StartChattingPayer>(relaxed = true)
    private val resolver = mockk<ResolverController>()
    private val transactions = mockk<TransactionController>(relaxed = true)
    private val uploads = noMediaUploads()
    private val amount = Fiat(5.0)
    private val token = mockk<Token>(relaxed = true)
    private val confirm = Event.OnSendRequested(amount, token)
    private val destination = mockk<PublicKey>()

    @After
    fun clearAlerts() {
        BottomBarManager.clear()
    }

    private fun trayViewModel(withProof: Boolean = true, withReserve: Boolean = true): ChatViewModel {
        every { chatCoordinator.observeMetadata(roster) } returns flowOf(ChatMembership(group, isMember = true))
        every { chatCoordinator.observeMembers(created) } returns flowOf(members)
        every { chatCoordinator.observeMetadata(created) } returns flowOf(ChatMembership(dm, isMember = true))
        every { uploads.stage(created, any<String>(), any(), any(), any()) } returns "upload"
        coEvery { chatCoordinator.sendMedia(created, any(), any(), null) } returns Result.success(listOf("message"))

        val exchange = mockk<Exchange>(relaxed = true) { every { preferredRate } returns Rate.oneToOne }
        val tokens = mockk<TokenCoordinator>(relaxed = true) {
            every { balanceForToken(any<Token>()) } returns Fiat(10.0)
        }
        val proof = mockk<VerifiedState> { every { reserveSupplyFromBonding } returns if (withReserve) 1L else null }
        val price = VerifiedFiat(LocalFiat(amount, amount), if (withProof) proof else null)
        val calculator = mockk<VerifiedFiatCalculator>(relaxed = true) {
            coEvery { compute(any(), any(), any(), any(), any()) } returns Result.success(price)
        }
        every { userManager.accountCluster } returns mockk<AccountCluster>(relaxed = true) {
            every { authorityPublicKey } returns PublicKey(List(32) { 1 })
            every { withTimelockForToken(any()) } returns this@mockk
        }
        every { transactions.limits } returns MutableStateFlow(null)
        coEvery { resolver.resolve(userId = recipient) } returns Result.success(destination)
        coEvery {
            transactions.directTransfer(any(), any(), any(), destination, any(), any(), any(), any())
        } returns Result.failure(IllegalStateException("response lost"))

        return chatViewModel(
            dispatcher = mainCoroutineRule.dispatcher,
            chatCoordinator = chatCoordinator,
            userManager = userManager,
            blocklist = blocklist,
            blocklistController = blocklistController,
            pendingDm = route().copy(fromTray = true),
            mediaUploads = uploads,
            groupRosters = rosters,
            startChattingPayer = payer,
            verifiedFiatCalculator = calculator,
            exchange = exchange,
            tokenCoordinator = tokens,
            transactionController = transactions,
            tipPaymentDelegate = TipPaymentDelegate(
                resolver, transactions, tokens, chatCoordinator, exchange, userManager, mockk(relaxed = true),
            ),
        )
    }

    private fun assertNoTransfer() {
        coVerify(exactly = 0) { transactions.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    private fun binding(rosterProof: ChatId?) =
        DmPhotoBinding(owner = viewer, recipient = recipient, chatId = created, mustSeal = true, rosterProof = rosterProof)

    private fun ChatViewModel.attachPhoto() {
        dispatchEvent(Event.StagePhotos(listOf(mockk<Uri>(relaxed = true))))
        assertEquals(1, stateFlow.value.composerPhotos.size)
    }

    @Test
    fun `a delayed Add Money opens the deposit and leaves the original recipient for confirmation`() = runTest {
        val addMoney = slot<() -> Unit>()
        val deposit = CompletableDeferred<AppRoute>()
        coEvery { payer.mayProceed(capture(addMoney), any()) } returns false
        coEvery { payer.depositRoute() } coAnswers { deposit.await() }
        val vm = trayViewModel()
        val events = mutableListOf<Event>()
        backgroundScope.launch(mainCoroutineRule.dispatcher) { vm.eventFlow.toList(events) }

        vm.dispatchEvent(Event.OnSendCash)
        addMoney.captured.invoke()
        coVerify { payer.depositRoute() }
        assertTrue(events.none { it is Event.OpenScreen || it is Event.NavigateToAmountEntry })
        val route = AppRoute.Transfers.Deposit()
        deposit.complete(route)

        assertEquals(listOf(Event.OpenScreen(route)), events.filterIsInstance<Event.OpenScreen>())
        assertEquals(recipient, vm.stateFlow.value.pending?.recipient)
        assertEquals("Hey", vm.stateFlow.value.chatInputState.text.toString())
        coEvery { payer.mayProceed(any(), any()) } returns true
        vm.dispatchEvent(Event.OnSendCash)
        assertTrue(Event.NavigateToAmountEntry(toMembers = false) in events)
        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        assertNoTransfer()

        vm.dispatchEvent(confirm)
        coVerifyOrder {
            chatCoordinator.create(StartChatParameters.Dm(recipient, roster), any())
            resolver.resolve(userId = recipient)
            transactions.directTransfer(any(), token, any(), destination, any(), any(), any(), any())
        }
    }

    @Test
    fun `a successful price with no proof cannot start a chat`() = runTest {
        val vm = trayViewModel(withProof = false)
        vm.dispatchEvent(confirm)

        assertTrue(vm.stateFlow.value.sendProgress.isIdle)
        assertTrue(vm.stateFlow.value.pending!!.takesFirstContent)
        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        assertNoTransfer()
    }

    @Test
    fun `a launchpad price without a signed reserve cannot start a chat`() = runTest {
        val vm = trayViewModel(withReserve = false)
        vm.dispatchEvent(confirm)

        assertEquals(1, BottomBarManager.messages.value.size)
        assertTrue(vm.stateFlow.value.sendProgress.isIdle)
        assertTrue(vm.stateFlow.value.pending!!.takesFirstContent)
        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        assertNoTransfer()
    }

    @Test
    fun `a USDF price needs no reserve to start a chat`() = runTest {
        every { token.address } returns Mint.usdf
        val vm = trayViewModel(withReserve = false)
        vm.dispatchEvent(confirm)

        coVerify(exactly = 1) { chatCoordinator.create(StartChatParameters.Dm(recipient, roster), any()) }
        coVerify(exactly = 1) { transactions.directTransfer(any(), token, any(), destination, any(), any(), any(), any()) }
    }

    @Test
    fun `a lost transfer response opens the chat without a failure prompt`() = runTest {
        val vm = trayViewModel()
        coEvery { resolver.resolve(userId = recipient) } returns
            Result.failure(IllegalStateException("offline")) andThen Result.success(destination)

        // Stopped before the transfer: the viewer is told and stays in the composer.
        vm.dispatchEvent(confirm)
        assertEquals(1, BottomBarManager.messages.value.size)
        assertTrue(vm.stateFlow.value.pending!!.takesFirstContent)
        assertEquals("Hey", vm.stateFlow.value.chatInputState.text.toString())
        BottomBarManager.clear()

        // The transfer was tried and may have landed: the DM opens with no prompt to send again.
        vm.dispatchEvent(confirm)
        coVerify(exactly = 1) { transactions.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) }
        assertEquals(created, vm.stateFlow.value.pending?.startedChatId)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a transfer the server denied stays in the composer with one failure prompt`() = runTest {
        val vm = trayViewModel()
        coEvery {
            transactions.directTransfer(any(), any(), any(), destination, any(), any(), any(), any())
        } returns Result.failure(SubmitIntentError.Denied(listOf("insufficient balance")))

        vm.dispatchEvent(confirm)

        // Nothing moved, so the viewer is told, keeps the composer and is not sent to the DM.
        coVerify(exactly = 1) { transactions.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) }
        assertEquals(1, BottomBarManager.messages.value.size)
        val pending = assertNotNull(vm.stateFlow.value.pending)
        assertTrue(pending.takesFirstContent)
        assertNull(pending.startedChatId)
        assertEquals("Hey", vm.stateFlow.value.chatInputState.text.toString())
    }

    @Test
    fun `invalid intent, signature and stale state refusals each report once without a retry`() = runTest {
        val refusals = listOf(
            SubmitIntentError.InvalidIntent(listOf("payment is a no-op")),
            SubmitIntentError.Signature(listOf("action=0")),
            SubmitIntentError.StaleState(listOf("race detected: nonce")),
        )
        refusals.forEachIndexed { index, refusal ->
            BottomBarManager.clear()
            val vm = trayViewModel()
            coEvery {
                transactions.directTransfer(any(), any(), any(), destination, any(), any(), any(), any())
            } returns Result.failure(refusal)

            vm.dispatchEvent(confirm)

            coVerify(exactly = index + 1) {
                transactions.directTransfer(any(), any(), any(), any(), any(), any(), any(), any())
            }
            assertEquals(1, BottomBarManager.messages.value.size, "$refusal")
            assertNull(vm.stateFlow.value.pending?.startedChatId, "$refusal")
            assertTrue(vm.stateFlow.value.pending!!.takesFirstContent, "$refusal")
        }
    }

    @Test
    fun `a timeout or an existing intent opens the chat without a failure prompt`() = runTest {
        val uncertain = listOf(
            SubmitIntentError.Other(TimeoutException("stream timed out")),
            SubmitIntentError.StaleState(listOf("intent already exists")),
            SubmitIntentError.Unrecognized(),
        )
        uncertain.forEach { outcome ->
            BottomBarManager.clear()
            val vm = trayViewModel()
            coEvery {
                transactions.directTransfer(any(), any(), any(), destination, any(), any(), any(), any())
            } returns Result.failure(outcome)

            vm.dispatchEvent(confirm)

            assertEquals(created, vm.stateFlow.value.pending?.startedChatId, "$outcome")
            assertTrue(BottomBarManager.messages.value.isEmpty(), "$outcome")
        }
    }

    @Test
    fun `a local block during the roster lookup stops StartChat`() = runTest {
        val read = CompletableDeferred<List<ChatMember>>()
        coEvery { rosters.load(roster) } coAnswers { Result.success(read.await()) }
        val vm = trayViewModel()
        vm.dispatchEvent(confirm)
        coVerify { rosters.load(roster) }
        blocked.value = true
        read.complete(members)

        assertTrue(vm.stateFlow.value.pending!!.takesFirstContent)
        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        assertNoTransfer()
    }

    @Test
    fun `a block during the last roster read after destination resolution prevents transfer`() = runTest {
        val vm = trayViewModel()
        val read = CompletableDeferred<List<ChatMember>>()
        coEvery { resolver.resolve(userId = recipient) } coAnswers {
            coEvery { rosters.load(roster) } coAnswers { Result.success(read.await()) }
            Result.success(destination)
        }
        vm.dispatchEvent(confirm)
        coVerifyOrder {
            resolver.resolve(userId = recipient)
            rosters.load(roster)
        }
        blocked.value = true
        read.complete(members)

        assertNoTransfer()
        val pending = assertNotNull(vm.stateFlow.value.pending)
        assertTrue(pending.takesFirstContent)
        assertNull(pending.startedChatId)
    }

    @Test
    fun `a block after the screen is gone still prevents the first transfer`() = runTest {
        val vm = trayViewModel()
        val store = ViewModelStore()
        store.put("pending", vm)
        val read = CompletableDeferred<List<ChatMember>>()
        coEvery { resolver.resolve(userId = recipient) } coAnswers {
            coEvery { rosters.load(roster) } coAnswers { Result.success(read.await()) }
            Result.success(destination)
        }
        vm.dispatchEvent(confirm)
        coVerifyOrder {
            resolver.resolve(userId = recipient)
            rosters.load(roster)
        }
        store.clear()
        blocked.value = true
        read.complete(members)

        assertNoTransfer()
    }

    @Test
    fun `a failed lookup keeps the composer but a lost transfer response opens the chat once`() = runTest {
        val vm = trayViewModel()
        coEvery { resolver.resolve(userId = recipient) } returns
            Result.failure(IllegalStateException("offline")) andThen Result.success(destination)

        vm.dispatchEvent(confirm)
        coVerify(exactly = 1) { resolver.resolve(userId = recipient) }
        assertNoTransfer()
        val pending = assertNotNull(vm.stateFlow.value.pending)
        assertTrue(pending.takesFirstContent)
        assertNull(pending.startedChatId)

        vm.dispatchEvent(confirm)
        assertEquals(created, vm.stateFlow.value.pending?.startedChatId)
        coVerify(exactly = 1) { transactions.directTransfer(any(), token, any(), destination, any(), any(), any(), any()) }

        // A late confirmation from the pending composer must be ignored once the chat has started.
        vm.dispatchEvent(confirm)
        coVerify(exactly = 1) { chatCoordinator.create(any(), any()) }
        coVerify(exactly = 1) { transactions.directTransfer(any(), any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a wrong chat from a photo start is never reused by a later text send`() = runTest {
        val vm = trayViewModel()
        val wrong = dm.copy(chatId = ChatId(ByteArray(32) { 8 }))
        coEvery { chatCoordinator.create(any(), any()) } returns Result.success(wrong)
        vm.attachPhoto()
        vm.dispatchEvent(Event.SendMessage)
        assertTrue(vm.stateFlow.value.pending!!.failed)
        coVerify(exactly = 0) { chatCoordinator.sendMedia(any(), any(), any(), any()) }

        vm.dispatchEvent(Event.RemovePhoto(vm.stateFlow.value.composerPhotos.single().id))
        coEvery { chatCoordinator.getChatId(recipient) } returns Result.success(created)
        vm.dispatchEvent(Event.SendMessage)
        coVerify(exactly = 1) { chatCoordinator.sendMessage(created, "Hey", any(), any(), true) }
        assertEquals(created, vm.stateFlow.value.pending?.startedChatId)
    }

    @Test
    fun `a text send rejects a feed chat belonging to another recipient`() = runTest {
        coEvery { chatCoordinator.getChatId(recipient) } returns Result.success(roster)
        val vm = viewModel()
        vm.dispatchEvent(Event.SendMessage)

        assertTrue(vm.stateFlow.value.pending!!.failed)
        assertEquals("Hey", vm.stateFlow.value.chatInputState.text.toString())
        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `after a lost start response a DM found in the feed still requires both members and encryption`() = runTest {
        createFailures = 1
        val vm = trayViewModel()
        vm.attachPhoto()
        vm.dispatchEvent(Event.SendMessage)
        assertTrue(vm.stateFlow.value.pending!!.failed)

        coEvery { chatCoordinator.getChatId(recipient) } returns Result.success(created)
        coEvery { rosters.load(roster) } returns Result.success(members.take(1))
        vm.dispatchEvent(Event.SendMessage)
        verify(exactly = 0) { chatCoordinator.observeMembers(created) }
        assertTrue(vm.stateFlow.value.pending!!.failed)

        coEvery { rosters.load(roster) } returns Result.success(members)
        val plaintext = ChatMembership(dm.copy(useE2ee = false), isMember = true)
        every { chatCoordinator.observeMetadata(created) } returns flowOf(plaintext)
        vm.dispatchEvent(Event.SendMessage)
        verify { chatCoordinator.observeMetadata(created) }
        verify(exactly = 0) { uploads.stage(any(), any<String>(), any(), any(), any()) }
        assertTrue(vm.stateFlow.value.pending!!.failed)

        every { chatCoordinator.observeMetadata(created) } returns flowOf(ChatMembership(dm, isMember = true))
        vm.dispatchEvent(Event.SendMessage)
        coVerify(exactly = 1) { chatCoordinator.create(any(), any()) }
        // The photo must stay sealed for the new DM through every upload attempt.
        verify(exactly = 1) { uploads.stage(created, any<String>(), any(), true, binding(rosterProof = roster)) }
        coVerify(exactly = 1) { chatCoordinator.sendMedia(created, listOf("upload"), "Hey", null) }
    }

    @Test
    fun `a pre-existing DM keeps its own access when group membership expires`() = runTest {
        val vm = trayViewModel()
        coEvery { chatCoordinator.getChatId(recipient) } returns Result.success(created)
        every { rosters.confirmedRoster(roster) } returns null
        coEvery { rosters.load(roster) } returns Result.success(emptyList())
        vm.attachPhoto()
        vm.dispatchEvent(Event.SendMessage)

        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        // An existing DM needs no group proof, so its binding carries none.
        verify(exactly = 1) { uploads.stage(created, any<String>(), any(), true, binding(rosterProof = null)) }
        coVerify(exactly = 1) { chatCoordinator.sendMedia(created, listOf("upload"), "Hey", null) }
    }

    @Test
    fun `a started DM binds its first photo to the viewer, the recipient, the chat and the roster proof`() = runTest {
        val vm = trayViewModel()
        vm.attachPhoto()
        vm.dispatchEvent(Event.SendMessage)

        verify(exactly = 1) { uploads.stage(created, any<String>(), any(), true, binding(rosterProof = roster)) }
        coVerify(exactly = 1) { chatCoordinator.sendMedia(created, listOf("upload"), "Hey", null) }
    }

    @Test
    fun `a DM with a third member gets no first photo`() = runTest {
        val vm = trayViewModel()
        val extra = members + ChatMember(List(32) { 6.toByte() }, UserProfile.Empty, emptyList())
        every { chatCoordinator.observeMembers(created) } returns flowOf(extra)
        every { chatCoordinator.observeMetadata(created) } returns
            flowOf(ChatMembership(dm.copy(members = extra), isMember = true))
        vm.attachPhoto()
        vm.dispatchEvent(Event.SendMessage)

        verify(exactly = 0) { uploads.stage(any(), any<String>(), any(), any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendMedia(any(), any(), any(), any()) }
        assertTrue(vm.stateFlow.value.pending!!.failed)
    }

    @Test
    fun `a canonical id that changes after the chat is accepted gets no first photo`() = runTest {
        val vm = trayViewModel()
        coEvery { chatCoordinator.getChatId(recipient) } returns Result.success(created)
        // The chat is accepted as the pair's DM, then the canonical id reads differently by the time
        // the photo is bound, as after an account switch.
        coEvery { chatCoordinator.generateChatId(recipient) } returnsMany
            listOf(Result.success(created), Result.success(ChatId(ByteArray(32) { 8 })))
        vm.attachPhoto()
        vm.dispatchEvent(Event.SendMessage)

        verify(exactly = 0) { uploads.stage(any(), any<String>(), any(), any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendMedia(any(), any(), any(), any()) }
    }

    @Test
    fun `teardown keeps a camera file through a pending start and deletes it on failure`() = runTest {
        val vm = trayViewModel()
        val store = ViewModelStore()
        store.put("pending", vm)
        val file = File.createTempFile("pending-dm", ".jpg")
        val start = CompletableDeferred<Result<ChatMetadata>>()
        coEvery { chatCoordinator.create(any(), any()) } coAnswers { start.await() }
        try {
            val uri = mockk<Uri>(relaxed = true) { every { path } returns file.path }
            vm.dispatchEvent(Event.StagePhotos(listOf(uri), captured = true))
            vm.dispatchEvent(Event.SendMessage)
            coVerify { chatCoordinator.create(any(), any()) }

            store.clear()
            assertTrue(file.exists())
            start.complete(Result.failure(IllegalStateException("denied")))
            assertFalse(file.exists())
        } finally {
            start.cancel()
            file.delete()
        }
    }

    @Test
    fun `a written shot staged after teardown is deleted only once its upload has encoded it`() =
        shotStagedAfterTeardown(written = true)

    @Test
    fun `a shot still being written when the screen closes reaches its upload as not written`() =
        shotStagedAfterTeardown(written = false)

    /** The start is still out when the screen closes, so the shot is staged by a view model already cleared. */
    private fun shotStagedAfterTeardown(written: Boolean) = runTest {
        val vm = trayViewModel()
        val store = ViewModelStore()
        store.put("pending", vm)
        val file = File.createTempFile("pending-dm", ".jpg")
        val start = CompletableDeferred<Result<ChatMetadata>>()
        coEvery { chatCoordinator.create(any(), any()) } coAnswers { start.await() }
        val readies = mutableListOf<Deferred<Boolean>?>()
        every { uploads.stage(created, any<String>(), captureNullable(readies), any(), any()) } returns "upload"
        val cleanup = slot<() -> Unit>()
        every { uploads.afterEncoded("upload", capture(cleanup)) } just Runs
        try {
            val uri = mockk<Uri>(relaxed = true) { every { path } returns file.path }
            vm.dispatchEvent(Event.CaptureStarted(uri, preview = null))
            if (written) vm.dispatchEvent(Event.CaptureFinished(uri, saved = true))
            vm.dispatchEvent(Event.SendMessage)
            coVerify { chatCoordinator.create(any(), any()) }

            store.clear()
            start.complete(Result.success(dm))

            coVerify(exactly = 1) { chatCoordinator.sendMedia(created, listOf("upload"), any(), null) }
            val shot = assertNotNull(readies.single())
            assertTrue(shot.isCompleted)
            assertEquals(written, shot.getCompleted())
            assertTrue(file.exists())
            assertTrue(cleanup.isCaptured)
            cleanup.captured()
            assertFalse(file.exists())
        } finally {
            start.cancel()
            file.delete()
        }
    }

    @Test
    fun `a written shot sent before teardown is deleted only once its upload has encoded it`() =
        sentShotAcrossTeardown(written = true)

    @Test
    fun `teardown fails a shot still being written instead of leaving its upload waiting`() =
        sentShotAcrossTeardown(written = false)

    private fun sentShotAcrossTeardown(written: Boolean) = runTest {
        val vm = trayViewModel()
        val store = ViewModelStore()
        store.put("pending", vm)
        val file = File.createTempFile("pending-dm", ".jpg")
        val readies = mutableListOf<Deferred<Boolean>?>()
        every { uploads.stage(created, any<String>(), captureNullable(readies), any(), any()) } returns "upload"
        val cleanup = slot<() -> Unit>()
        every { uploads.afterEncoded("upload", capture(cleanup)) } just Runs
        try {
            val uri = mockk<Uri>(relaxed = true) { every { path } returns file.path }
            vm.dispatchEvent(Event.CaptureStarted(uri, preview = null))
            if (written) vm.dispatchEvent(Event.CaptureFinished(uri, saved = true))
            vm.dispatchEvent(Event.SendMessage)
            coVerify(exactly = 1) { chatCoordinator.sendMedia(created, listOf("upload"), any(), null) }

            store.clear()

            // The shot's readiness is settled either way: a write that never reported reads as
            // failed, so the upload fails retryably instead of preparing forever.
            val shot = assertNotNull(readies.single())
            assertTrue(shot.isCompleted)
            assertEquals(written, shot.getCompleted())
            // The camera file outlives the screen, and the upload deletes it once encoded.
            assertTrue(file.exists())
            assertTrue(cleanup.isCaptured)
            cleanup.captured()
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `removal during the photo metadata wait prevents staging`() = deniedDuringMetadataRead {
        every { rosters.confirmedRoster(roster) } returns members.take(1)
    }

    @Test
    fun `changing viewer during the photo metadata wait prevents staging`() = deniedDuringMetadataRead {
        every { userManager.accountId } returns List<Byte>(32) { 7 }
    }

    @Test
    fun `a block after the screen is gone prevents staging the first photo`() =
        deniedDuringMetadataRead(teardown = true) { blocked.value = true }

    private fun deniedDuringMetadataRead(teardown: Boolean = false, change: () -> Unit) = runTest {
        val vm = trayViewModel()
        val store = ViewModelStore()
        store.put("pending", vm)
        val metadata = MutableSharedFlow<ChatMembership>()
        every { chatCoordinator.observeMetadata(created) } returns metadata
        vm.attachPhoto()
        vm.dispatchEvent(Event.SendMessage)
        assertEquals(1, metadata.subscriptionCount.value)
        if (teardown) store.clear()
        change()
        metadata.emit(ChatMembership(dm, isMember = true))

        verify(exactly = 0) { uploads.stage(any(), any<String>(), any(), any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendMedia(any(), any(), any(), any()) }
        // A torn-down screen has no state left to show the failure in.
        if (!teardown) assertTrue(vm.stateFlow.value.pending!!.failed)
    }

    @Test
    fun `a failed remote block check stops cash even when the local cache is clear`() = runTest {
        val vm = trayViewModel()
        coEvery { blocklistController.isBlocked(recipient) } returns Result.failure(IllegalStateException("offline"))
        vm.dispatchEvent(confirm)

        coVerify { blocklistController.isBlocked(recipient) }
        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        assertNoTransfer()
    }

    @Test
    fun `a camera file survives a failed start and retry until encoding finishes`() = runTest {
        val states = MutableStateFlow<Map<String, ChatMediaUploadState>>(emptyMap())
        every { uploads.allStates } returns states
        val vm = trayViewModel()
        createFailures = 1
        val file = File.createTempFile("pending-dm", ".jpg")
        try {
            val uri = mockk<Uri>(relaxed = true) { every { path } returns file.path }
            vm.dispatchEvent(Event.StagePhotos(listOf(uri), captured = true))
            vm.dispatchEvent(Event.SendMessage)
            assertTrue(vm.stateFlow.value.pending!!.failed)
            assertTrue(file.exists())

            vm.dispatchEvent(Event.SendMessage)
            coVerify { chatCoordinator.sendMedia(created, listOf("upload"), "Hey", null) }
            assertTrue(file.exists())
            states.value = mapOf("upload" to ChatMediaUploadState.Uploading(0.1f))
            assertFalse(file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `it opens as an ordinary DM with the recipient and no chat`() {
        val state = viewModel().stateFlow.value

        assertNull(state.chatId)
        assertEquals(ChatType.TIP_DM, state.chatType)
        val subject = assertIs<ChatSubject.TipUser>(state.subject)
        assertEquals("Ted", subject.participant.profile.displayName)
        assertEquals(recipient, subject.participant.userId)
        // The title is what opens the profile, as in any DM.
        assertTrue(state.canViewProfile)
        assertEquals("Hey", state.chatInputState.text.toString())
        assertEquals(PendingDmStart.State.Idle, state.pending?.phase)
    }

    @Test
    fun `the recipient's cached profile replaces the name-only seed`() = runTest {
        val vm = viewModel()
        senderProfiles.emit(
            mapOf(
                recipient.joinToString("") { "%02x".format(it) } to
                    UserProfile.Empty.copy(displayName = "Ted Lasso", username = "ted"),
            ),
        )

        val participant = vm.stateFlow.value.participant
        assertEquals("Ted Lasso", (participant as com.flipcash.app.core.chat.ChatParticipant.TipUser).profile.displayName)
        verify { chatCoordinator.requestSenderProfile(recipient) }
        assertNull(vm.stateFlow.value.chatId)
    }

    @Test
    fun `nothing that needs a chat runs before the first send`() = runTest {
        val vm = viewModel()

        vm.dispatchEvent(ChatViewModel.Event.OnStartMessageInput)
        vm.stateFlow.value.chatInputState.setTextAndPlaceCursorAtEnd("Hey there")
        vm.dispatchEvent(ChatViewModel.Event.OnStopMessageInput)
        vm.dispatchEvent(ChatViewModel.Event.OnSendCash)

        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.hydrateChat(any()) }
        coVerify(exactly = 0) { chatCoordinator.setActiveChatId(any()) }
        assertNull(vm.stateFlow.value.chatId)
        // The edit stays local.
        assertEquals("Hey there", vm.stateFlow.value.chatInputState.text.toString())
    }

    @Test
    fun `the first send starts the chat and then sends the text into it`() = runTest {
        val vm = viewModel(draft = "  Hey Ted  ")

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        coVerifyOrder {
            chatCoordinator.create(any(), any())
            chatCoordinator.sendMessage(created, "Hey Ted", any(), any(), true)
        }
        val pending = assertNotNull(vm.stateFlow.value.pending)
        assertEquals(PendingDmStart.State.Started, pending.phase)
        assertEquals(created, pending.startedChatId)
        assertTrue(pending.locked)
        assertFalse(vm.stateFlow.value.canSendComposer(hasText = true))
    }

    @Test
    fun `an empty composer sends nothing and starts nothing`() = runTest {
        val vm = viewModel(draft = "   ")

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        assertEquals(PendingDmStart.State.Idle, vm.stateFlow.value.pending?.phase)
    }

    @Test
    fun `a failed start keeps the draft and retries under the same key`() = runTest {
        createFailures = 1
        val vm = viewModel(draft = "Hey Ted")

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        assertTrue(vm.stateFlow.value.pending?.failed == true)
        assertEquals("Hey Ted", vm.stateFlow.value.chatInputState.text.toString())
        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        assertEquals(2, keys.size)
        assertEquals(keys[0].bytes.toList(), keys[1].bytes.toList())
        assertEquals(created, vm.stateFlow.value.pending?.startedChatId)
        coVerify(exactly = 1) { chatCoordinator.sendMessage(created, "Hey Ted", any(), any(), true) }
    }

    @Test
    fun `a second send after the start does not enqueue the text again`() = runTest {
        val vm = viewModel()

        vm.dispatchEvent(ChatViewModel.Event.SendMessage)
        vm.dispatchEvent(ChatViewModel.Event.SendMessage)

        coVerify(exactly = 1) { chatCoordinator.create(any(), any()) }
        coVerify(exactly = 1) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `edits survive a trip to the recipient's profile and nothing starts on the way`() = runTest {
        val vm = viewModel(draft = "Hey")
        vm.stateFlow.value.chatInputState.edit { append(" Ted") }

        // What the title tap dispatches; the host pushes the profile over this entry.
        vm.dispatchEvent(
            ChatViewModel.Event.OpenScreen(
                AppRoute.Messaging.Profile(ProfileAddress.ById(recipient)),
            ),
        )

        assertEquals("Hey Ted", vm.stateFlow.value.chatInputState.text.toString())
        assertEquals(PendingDmStart.State.Idle, vm.stateFlow.value.pending?.phase)
        assertNull(vm.stateFlow.value.pending?.startedChatId)
        coVerify(exactly = 0) { chatCoordinator.create(any(), any()) }
        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a chat opened by id carries no pending state`() {
        val vm = chatViewModel(dispatcher = mainCoroutineRule.dispatcher, chatCoordinator = chatCoordinator)

        assertNull(vm.stateFlow.value.pending)
    }
}
