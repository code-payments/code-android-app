package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.app.messenger.internal.payment.DefaultStartChattingPayer
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.models.GetChatError
import com.flipcash.services.models.GetRosterError
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlin.test.assertIs
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.chat.ChatFeedPage
import com.flipcash.services.models.chat.ChatFolder
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.RosterPage
import com.flipcash.services.models.chat.RosterSummary
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.HostInvite
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteCreation
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.util.resources.ResourceHelper
import com.getcode.solana.keys.Mint
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.DmLookupUnavailableException
import com.flipcash.shared.chat.NoDmChatInitializedException
import com.flipcash.shared.payments.TipPaymentDelegate
import kotlinx.coroutines.flow.flowOf
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.currentCoroutineContext
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.assertSame
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class DefaultMentionInviteServicesTest {

    private val chatController = mockk<ChatController>()
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val held = MutableStateFlow<Map<ChatId, List<ChatMember>>>(emptyMap())
    private val groupRosters = mockk<GroupRosters> { every { state } returns held }
    private val hostInvites = mockk<HostInvites>()
    private val payer = mockk<StartChattingPayer>()
    private val resources = mockk<ResourceHelper> {
        every { getString(any<Int>()) } answers { firstArg<Int>().toString() }
        every { getString(any<Int>(), *anyVararg()) } answers { "short by" }
    }

    private val me: ID = id(1)
    private val userManager = mockk<UserManager> { every { accountId } answers { account } }
    private var account: ID? = me
    private val tips = mockk<TipPaymentDelegate>()
    private val metadata = mockk<ChatMetadataDataSource> {
        every { archiveMark() } returns 0L
        every { archiveUnsettledSince(any()) } returns emptySet()
    }

    private val services = services()

    private fun services(
        worker: CoroutineContext = EmptyCoroutineContext,
        payer: StartChattingPayer = this.payer,
    ) = DefaultMentionInviteServices(
        userManager = userManager,
        chatController = chatController,
        chatCoordinator = chatCoordinator,
        groupRosters = groupRosters,
        hostInvites = hostInvites,
        blocklist = mockk(),
        tipPaymentDelegate = tips,
        payer = payer,
        pushAsk = mockk(),
        resources = resources,
        metadata = metadata,
        lookUpUser = { Result.failure(IllegalStateException("unused")) },
        onAddMoney = {},
        worker = worker,
    )

    private val bob: ID = id(9)
    private val current = chatId(1)

    @After
    fun tearDown() = BottomBarManager.clear()

    @Test
    fun `roster reads run on the worker`() = runTest {
        val worker = RecordingDispatcher()
        groups(inbox = listOf(group(chatId(2), at = 10)))
        var readOn: ContinuationInterceptor? = null
        coEvery { chatController.getRoster(chatId(2), any(), any()) } coAnswers {
            readOn = currentCoroutineContext()[ContinuationInterceptor]
            Result.success(page(listOf(bob), count = 1, hasMore = false))
        }

        assertEquals(chatId(2), services(worker).sharedGroup(bob, excluding = current))
        assertSame(worker, readOn)
    }

    @Test
    fun `the shared group search reads every roster page`() = runTest {
        groups(inbox = listOf(group(chatId(2), at = 10)))
        coEvery { chatController.getRoster(chatId(2), any(), any()) } returnsMany listOf(
            Result.success(page(listOf(id(3)), count = 2, hasMore = true)),
            Result.success(page(listOf(bob), count = 2, hasMore = false)),
        )

        assertEquals(chatId(2), services.sharedGroup(bob, excluding = current))
    }

    @Test
    fun `a partial roster proves nothing and the next group is read`() = runTest {
        groups(inbox = listOf(group(chatId(2), at = 20)), archived = listOf(group(chatId(3), at = 10)))
        coEvery { chatController.getRoster(chatId(2), any(), any()) } returns
            Result.success(page(listOf(bob), count = 5, hasMore = false))
        coEvery { chatController.getRoster(chatId(3), any(), any()) } returns
            Result.success(page(listOf(bob), count = 1, hasMore = false))

        assertEquals(chatId(3), services.sharedGroup(bob, excluding = current))
    }

    @Test
    fun `a group list that fails to read never decides the route`() = runTest {
        coEvery { chatController.getGroupChatFeed(any(), ChatFolder.INBOX) } returns
            Result.failure(IllegalStateException("offline"))

        assertFailsWith<IllegalStateException> { services.sharedGroup(bob, excluding = current) }
    }

    @Test
    fun `the group list counts against the search budget`() = runTest {
        coEvery { chatController.getGroupChatFeed(any(), any()) } coAnswers {
            delay(6.seconds)
            Result.success(ChatFeedPage(emptyList(), pagingToken = null, hasMore = false))
        }

        assertFailsWith<MentionInviteRules.SearchTimedOut> { services.sharedGroup(bob, excluding = current) }
        assertEquals(MentionInviteRules.SEARCH_BUDGET.inWholeMilliseconds, currentTime)
    }

    @Test
    fun `a public group's members are unknown`() = runTest {
        val public = MentionInviteChat(current, isGroup = true, isPrivate = false, canInvite = false)

        assertEquals(Membership.Unknown, services.membership(bob, public))
        coVerify(exactly = 0) { chatController.getRoster(any(), any(), any()) }
    }

    @Test
    fun `an unreadable roster is unknown`() = runTest {
        roster(current, Result.failure(IllegalStateException("offline")))

        assertEquals(Membership.Unknown, services.membership(bob, private()))
    }

    @Test
    fun `only a complete roster says someone is not a member`() = runTest {
        roster(current, Result.success(page(listOf(id(3)), count = 1, hasMore = false)))

        assertEquals(Membership.Member, services.membership(id(3), private()))
        assertEquals(Membership.NotMember, services.membership(bob, private()))
    }

    @Test
    fun `a roster short of its count can confirm a member and deny no one`() = runTest {
        roster(current, Result.success(page(listOf(id(3)), count = 2, hasMore = false)))

        assertEquals(Membership.Member, services.membership(id(3), private()))
        assertEquals(Membership.Unknown, services.membership(bob, private()))
    }

    @Test
    fun `more pages with no token leave the roster unfinished`() = runTest {
        roster(
            current,
            Result.success(page(listOf(id(3)), count = 1, hasMore = true).copy(pagingToken = null)),
        )

        assertEquals(Membership.Unknown, services.membership(bob, private()))
    }

    @Test
    fun `a repeated row does not stand in for a missing member`() = runTest {
        coEvery { chatController.getRoster(current, any(), any()) } returnsMany listOf(
            Result.success(page(listOf(id(3)), count = 2, hasMore = true)),
            Result.success(page(listOf(id(3)), count = 2, hasMore = false)),
        )

        assertEquals(Membership.Unknown, services.membership(bob, private()))
    }

    @Test
    fun `a roster that changed between pages proves no absence`() = runTest {
        coEvery { chatController.getRoster(current, any(), any()) } returnsMany listOf(
            Result.success(page(listOf(id(3)), count = 2, hasMore = true)),
            Result.success(page(listOf(id(4)), count = 2, hasMore = false, version = 2)),
        )

        assertEquals(Membership.Unknown, services.membership(bob, private()))
    }

    @Test
    fun `a join that arrives while the roster is read still counts`() = runTest {
        val answer = CompletableDeferred<Unit>()
        coEvery { chatController.getRoster(current, any(), any()) } coAnswers {
            answer.await()
            Result.success(page(listOf(id(3)), count = 1, hasMore = false))
        }

        val membership = async { services.membership(bob, private()) }
        runCurrent()
        held.value = mapOf(current to listOf(member(bob)))
        answer.complete(Unit)

        assertEquals(Membership.Member, membership.await())
        coVerify(exactly = 0) { groupRosters.load(any()) }
    }

    @Test
    fun `a group archived between the list reads is still searched`() = runTest {
        // Unarchived after the first inbox read and before the archive read.
        coEvery { chatController.getGroupChatFeed(any(), ChatFolder.INBOX) } returnsMany listOf(
            Result.success(feed()),
            Result.success(feed(group(chatId(2), at = 10))),
        )
        coEvery { chatController.getGroupChatFeed(any(), ChatFolder.ARCHIVED) } returns Result.success(feed())
        roster(chatId(2), Result.success(page(listOf(bob), count = 1, hasMore = false)))

        assertEquals(chatId(2), services.sharedGroup(bob, excluding = current))
    }

    @Test
    fun `a group archived after the inbox read is still searched`() = runTest {
        coEvery { chatController.getGroupChatFeed(any(), ChatFolder.INBOX) } returnsMany listOf(
            Result.success(feed(group(chatId(2), at = 10))),
            Result.success(feed()),
        )
        coEvery { chatController.getGroupChatFeed(any(), ChatFolder.ARCHIVED) } returns Result.success(feed())
        roster(chatId(2), Result.success(page(listOf(bob), count = 1, hasMore = false)))

        assertEquals(chatId(2), services.sharedGroup(bob, excluding = current))
    }

    @Test
    fun `a group listed by several reads takes one place in the candidate limit`() = runTest {
        // Nineteen groups seen by both inbox reads leave one place, for the group after them.
        val recent = (2..20).map { group(chatId(it), at = 100L + it) }
        val last = group(chatId(30), at = 1)
        groups(inbox = recent + last)
        (2..20).forEach {
            roster(chatId(it), Result.success(page(listOf(id(3)), count = 1, hasMore = false)))
        }
        roster(chatId(30), Result.success(page(listOf(bob), count = 1, hasMore = false)))

        assertEquals(chatId(30), services.sharedGroup(bob, excluding = current))
    }

    @Test
    fun `a guest sends the group's plain link`() = runTest {
        val link = services.inviteLink(current, canInvite = false)

        assertEquals("https://app.flipcash.com/chat/01010101-0101-0101-0101-010101010101", link)
        coVerify(exactly = 0) { hostInvites.load(any(), any()) }
    }

    @Test
    fun `a host loads the links before asking for the current one`() = runTest {
        val invite = mockk<HostInvite> { every { url } returns "https://app.flipcash.com/chat/invite#s=abc" }
        coEvery { hostInvites.load(current, me) } returns Result.success(emptyList())
        coEvery { hostInvites.currentOrCreate(current, me) } returns InviteCreation.Created(invite)

        assertEquals("https://app.flipcash.com/chat/invite#s=abc", services.inviteLink(current, canInvite = true))
    }

    @Test
    fun `a host's link is loaded and made as the account that asked`() = runTest {
        val invite = mockk<HostInvite> { every { url } returns "https://app.flipcash.com/chat/invite#s=abc" }
        coEvery { hostInvites.load(current, any()) } returns Result.success(emptyList())
        coEvery { hostInvites.currentOrCreate(current, any()) } returns InviteCreation.Created(invite)

        services.inviteLink(current, canInvite = true)

        coVerify(exactly = 1) { hostInvites.load(current, me) }
        coVerify(exactly = 1) { hostInvites.currentOrCreate(current, me) }
    }

    @Test
    fun `nobody signed in gets no host link and asks for none`() = runTest {
        account = null

        assertNull(services.inviteLink(current, canInvite = true))

        coVerify(exactly = 0) { hostInvites.load(any(), any()) }
        coVerify(exactly = 0) { hostInvites.currentOrCreate(any(), any()) }
    }

    @Test
    fun `a host whose link can't be made sends nothing`() = runTest {
        coEvery { hostInvites.load(current, me) } returns Result.success(emptyList())
        coEvery { hostInvites.currentOrCreate(current, me) } returns InviteCreation.NotAvailable

        assertNull(services.inviteLink(current, canInvite = true))

        coEvery { hostInvites.load(current, me) } returns Result.failure(IllegalStateException("offline"))

        assertNull(services.inviteLink(current, canInvite = true))
        coVerify(exactly = 1) { hostInvites.currentOrCreate(current, me) }
    }

    @Test
    fun `the DM wait refreshes the feed and ends when the DM appears`() = runTest {
        coEvery { chatCoordinator.getChatId(bob) } returnsMany listOf(
            Result.failure(IllegalStateException("not yet")),
            Result.success(chatId(7)),
        )

        assertEquals(chatId(7), services.waitForDm(bob, 10.seconds))
        verify { chatCoordinator.refreshFeed() }
    }

    @Test
    fun `the DM wait gives up after its timeout`() = runTest {
        coEvery { chatCoordinator.getChatId(bob) } returns Result.failure(IllegalStateException("never"))

        assertNull(services.waitForDm(bob, 10.seconds))
        assertEquals(10_000, currentTime)
    }

    @Test
    fun `a DM first visible at eleven seconds is too late for the wait`() = runTest {
        coEvery { chatCoordinator.getChatId(bob) } answers {
            if (currentTime >= 11_000) {
                Result.success(chatId(7))
            } else {
                Result.failure(NoDmChatInitializedException("bob"))
            }
        }

        assertNull(services.waitForDm(bob, 10.seconds))
        assertEquals(10_000, currentTime)
    }

    @Test
    fun `B4 - a short balance raises the shortfall dialog with its own subtitle`() = runTest {
        val onShortfall = slot<(Fiat) -> Unit>()
        coEvery { payer.pay(any(), any(), any(), any(), capture(onShortfall), any()) } answers {
            onShortfall.captured(Fiat(fiat = 1.0, currencyCode = CurrencyCode.USD))
            Result.failure(StartChattingPayer.PaymentBlocked())
        }
        val person = MentionInvitePerson(bob, profile = mockk(), isOwn = false)
        val fee = Fiat(fiat = 2.0, currencyCode = CurrencyCode.USD)
        every { tips.startChattingFee(any()) } returns flowOf(fee)

        services.pay(person, PaymentQuote(me, mint = null, fee)) { true }

        val dialog = BottomBarManager.messages.value.single()
        assertEquals("short by", dialog.title)
        assertEquals(com.flipcash.core.R.string.description_addMoreCashToSendInvite.toString(), dialog.subtitle)
    }

    @Test
    fun `only an asked and empty lookup says there is no DM`() = runTest {
        coEvery { chatCoordinator.getChatId(bob) } returns Result.success(chatId(7))
        assertEquals(DmLookup.Found(chatId(7)), services.existingDm(bob))

        coEvery { chatCoordinator.getChatId(bob) } returns Result.failure(NoDmChatInitializedException("bob"))
        dmOnServer(Result.failure(GetChatError.NotFound()))
        assertEquals(DmLookup.Absent, services.existingDm(bob))

        coEvery { chatCoordinator.getChatId(bob) } returns Result.failure(DmLookupUnavailableException())
        assertEquals(DmLookup.Unavailable, services.existingDm(bob))
    }

    @Test
    fun `an empty store is not proof there is no DM`() = runTest {
        // What a fresh install holds when the TIP_DM feed failed: nothing.
        coEvery { chatCoordinator.getChatId(bob) } returns Result.failure(NoDmChatInitializedException("bob"))

        dmOnServer(Result.success(group(chatId(7), at = 1)))
        assertEquals(DmLookup.Unavailable, services.existingDm(bob))
        verify { chatCoordinator.refreshFeed() }

        dmOnServer(Result.failure(GetChatError.Other(IllegalStateException("offline"))))
        assertEquals(DmLookup.Unavailable, services.existingDm(bob))

        dmOnServer(Result.failure(GetChatError.Denied()))
        assertEquals(DmLookup.Unavailable, services.existingDm(bob))

        coEvery { chatController.getChat(chatId(7)) } coAnswers { awaitCancellation() }
        assertEquals(DmLookup.Unavailable, services.existingDm(bob))
    }

    @Test
    fun `a roster error from the server proves nothing and ends neither search`() = runTest {
        groups(inbox = listOf(group(chatId(2), at = 10)))
        listOf(GetRosterError.Denied(), GetRosterError.Other(IllegalStateException("offline"))).forEach {
            roster(current, Result.failure(it))
            roster(chatId(2), Result.failure(it))

            assertEquals(Membership.Unknown, services.membership(bob, private()))
            // Thrown as an Exception, which the offers catch and drop. Null would offer to pay.
            assertFailsWith<Exception> { services.sharedGroup(bob, excluding = current) }
        }

        roster(current, Result.success(page(listOf(id(3)), count = 1, hasMore = false)))
        roster(chatId(2), Result.success(page(listOf(bob), count = 1, hasMore = false)))

        assertEquals(Membership.NotMember, services.membership(bob, private()))
        assertEquals(chatId(2), services.sharedGroup(bob, excluding = current))
    }

    @Test
    fun `a search cancelled during the roster read answers nothing`() = runTest {
        coEvery { chatController.getRoster(current, any(), any()) } coAnswers {
            try {
                awaitCancellation()
            } catch (e: CancellationException) {
                Result.failure(e)
            }
        }
        var answered: Membership? = null

        val search = launch { answered = services.membership(bob, private()) }
        runCurrent()
        search.cancel()
        search.join()

        assertNull(answered)
    }

    @Test
    fun `a fatal error from a roster read is not swallowed`() = runTest {
        roster(current, Result.failure(object : Error("fatal") {}))

        assertFailsWith<Error> { services.membership(bob, private()) }
    }

    @Test
    fun `tokens that cycle end the roster unfinished`() = runTest {
        val a = page(listOf(id(3)), count = 2, hasMore = true).copy(pagingToken = listOf<Byte>(1))
        val b = page(listOf(id(3)), count = 2, hasMore = true).copy(pagingToken = listOf<Byte>(2))
        coEvery { chatController.getRoster(current, any(), any()) } returnsMany listOf(
            Result.success(a), Result.success(b), Result.success(a), Result.success(b),
        )

        assertEquals(Membership.Unknown, services.membership(bob, private()))
        coVerify(exactly = 3) { chatController.getRoster(current, any(), any()) }
        assertEquals(0, currentTime)
    }

    @Test
    fun `a roster read that never ends is unknown after the budget`() = runTest {
        coEvery { chatController.getRoster(current, any(), any()) } coAnswers { awaitCancellation() }

        assertEquals(Membership.Unknown, services.membership(bob, private()))
        assertEquals(MentionInviteRules.SEARCH_BUDGET.inWholeMilliseconds, currentTime)
    }

    @Test
    fun `the held roster is scanned on the worker`() = runTest {
        val worker = RecordingDispatcher()
        var scannedOnWorker = false
        roster(current, Result.success(page(listOf(id(3)), count = 1, hasMore = false)))
        val joined = mockk<ChatMember> {
            every { userId } answers {
                scannedOnWorker = worker.isRunning
                bob
            }
        }
        held.value = mapOf(current to listOf(joined))

        assertEquals(Membership.Member, services(worker).membership(bob, private()))
        assertTrue(scannedOnWorker)
    }

    @Test
    fun `a chat that moved twice during the search is not taken as absent`() = runTest {
        groups(inbox = emptyList())
        every { metadata.archiveUnsettledSince(0L) } returns setOf("moved")

        assertFailsWith<IllegalStateException> { services.sharedGroup(bob, excluding = current) }

        groups(inbox = listOf(group(chatId(2), at = 10)))
        roster(chatId(2), Result.success(page(listOf(bob), count = 1, hasMore = false)))

        // A group that was found still counts.
        assertEquals(chatId(2), services.sharedGroup(bob, excluding = current))
    }

    @Test
    fun `no link is minted for an account that signed in during the load`() = runTest {
        coEvery { hostInvites.load(current, me) } coAnswers {
            account = id(2)
            Result.success(emptyList())
        }

        assertNull(services.inviteLink(current, canInvite = true))
        coVerify(exactly = 0) { hostInvites.currentOrCreate(any(), any()) }
    }

    @Test
    fun `R1 - an account switched during the last fee read submits nothing`() {
        payWithSlowLastRead(switchAccount = true) { result, submissions ->
            assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
            assertEquals(0, submissions)
        }
    }

    /** The control: the same held read, and nothing changed while it was held. */
    @Test
    fun `R1 - the same account after the last fee read submits once`() {
        payWithSlowLastRead(switchAccount = false) { result, submissions ->
            assertTrue(result.isSuccess, "${result.exceptionOrNull()}")
            assertEquals(1, submissions)
        }
    }

    /**
     * The read has already answered with the old fee when the change lands, in the same turn it is
     * released: only the check that can't suspend sees it.
     */
    @Test
    fun `R3 - a fee changed as the last fee read returns submits nothing`() {
        val dearer = Fiat(fiat = 3.0, currencyCode = CurrencyCode.USD)
        payWithSlowLastRead(switchAccount = false, asItReturns = { feeNow = dearer }) { result, submissions ->
            assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
            assertEquals(0, submissions)
        }
    }

    /** The fee as the delegate would state it now, read at the commit point. */
    private var feeNow: Fiat? = null

    private fun payWithSlowLastRead(
        switchAccount: Boolean,
        asItReturns: (() -> Unit)? = null,
        check: (Result<ChatId?>, Int) -> Unit,
    ) = runTest {
        val fee = Fiat(fiat = 2.0, currencyCode = CurrencyCode.USD)
        val lastRead = CompletableDeferred<Unit>()
        var reads = 0
        // The first read is the wallet check; the second is the guard before the money.
        every { tips.startChattingFee(any()) } answers {
            flow {
                if (++reads == 2) lastRead.await()
                emit(fee)
            }
        }
        feeNow = fee
        every { tips.startChattingFeeNow(any()) } answers { feeNow }
        every { tips.exceedsSendLimit(any()) } returns false
        var submissions = 0
        guardedSendRunsItsGuard { submissions++ }
        val paying = services(payer = realPayer())
        val person = MentionInvitePerson(bob, profile = mockk(), isOwn = false)

        val result = async { paying.pay(person, PaymentQuote(me, heldMint, fee)) { true } }
        runCurrent()
        assertEquals(2, reads)
        if (switchAccount) account = id(2)
        lastRead.complete(Unit)
        asItReturns?.let { launch { it() } }

        check(result.await(), submissions)
    }

    /** Runs the guard as the delegate does: its suspending reads, then the check that can't suspend. */
    private fun guardedSendRunsItsGuard(before: () -> Unit = {}, submitted: () -> Unit) {
        coEvery { tips.sendGuarded(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            before()
            runCatching {
                arg<suspend () -> Unit>(7).invoke()
                arg<() -> Unit>(6).invoke()
                submitted()
                null as ChatId?
            }
        }
    }

    @Test
    fun `R1 - a tray closed during the last fee read submits nothing`() = runTest {
        val fee = Fiat(fiat = 2.0, currencyCode = CurrencyCode.USD)
        every { tips.startChattingFee(any()) } returns flowOf(fee)
        every { tips.startChattingFeeNow(any()) } returns fee
        every { tips.exceedsSendLimit(any()) } returns false
        var submissions = 0
        var offered = true
        guardedSendRunsItsGuard(before = { offered = false }) { submissions++ }
        val person = MentionInvitePerson(bob, profile = mockk(), isOwn = false)

        val result = services(payer = realPayer()).pay(person, PaymentQuote(me, heldMint, fee)) { offered }

        assertIs<StartChattingPayer.ConsentChanged>(result.exceptionOrNull())
        assertEquals(0, submissions)
    }

    private val heldMint = Mint(List(32) { 9 })

    /** The payer as shipped, holding a wallet that can cover any fee. */
    private fun realPayer(): StartChattingPayer {
        val token = mockk<Token>(relaxed = true) { every { address } returns heldMint }
        val cluster = mockk<AccountCluster>(relaxed = true)
        every { userManager.accountCluster } returns cluster
        return DefaultStartChattingPayer(
            tokenCoordinator = mockk(relaxed = true) {
                every { observeSelectedTokenMint() } returns flowOf(heldMint)
                every { selectionStamp() } returns 0L
                every { tokenBalances } returns flowOf(listOf(mockk<TokenWithBalance>(relaxed = true) {
                    every { this@mockk.token } returns token
                }))
                coEvery { hasBalance() } returns true
                every { balanceForToken(any<Token>()) } returns Fiat(fiat = 10.0, currencyCode = CurrencyCode.USD)
            },
            exchange = mockk(relaxed = true) {
                every { preferredRate } returns Rate(fx = 1.0, currency = CurrencyCode.USD)
            },
            userManager = userManager,
            verifiedFiatCalculator = mockk(relaxed = true) {
                coEvery { compute(any(), any(), any(), any()) } returns
                    Result.success(mockk<VerifiedFiat>(relaxed = true) {
                        every { verifiedState } returns mockk(relaxed = true)
                    })
            },
            tipPaymentDelegate = tips,
            purchaseMethodController = mockk(),
            analytics = mockk(relaxed = true),
            resources = resources,
        )
    }

    @Test
    fun `the consent lapses when the price changes, and is for the quoting account`() = runTest {
        val fee = Fiat(fiat = 2.0, currencyCode = CurrencyCode.USD)
        val price = MutableStateFlow<Fiat?>(fee)
        every { tips.startChattingFee(any()) } returns price
        every { tips.startChattingFeeNow(any()) } answers { price.value }
        val consent = slot<StartChattingPayer.Consent>()
        coEvery { payer.pay(any(), any(), any(), any(), any(), capture(consent)) } returns Result.success(null)

        services.pay(MentionInvitePerson(bob, profile = mockk(), isOwn = false), PaymentQuote(me, null, fee)) { true }
        assertEquals(me, consent.captured.owner)
        assertTrue(consent.captured.priceHolds.first())
        assertTrue(consent.captured.priceHoldsNow())

        price.value = Fiat(fiat = 3.0, currencyCode = CurrencyCode.USD)
        assertFalse(consent.captured.priceHolds.first())
        assertFalse(consent.captured.priceHoldsNow())
    }

    private fun dmOnServer(answer: Result<ChatMetadata>) {
        coEvery { chatCoordinator.generateChatId(bob) } returns Result.success(chatId(7))
        coEvery { chatController.getChat(chatId(7)) } returns answer
    }

    private fun private() = MentionInviteChat(current, isGroup = true, isPrivate = true, canInvite = false)

    private fun groups(inbox: List<ChatMetadata>, archived: List<ChatMetadata> = emptyList()) {
        coEvery { chatController.getGroupChatFeed(any(), ChatFolder.INBOX) } returns
            Result.success(ChatFeedPage(inbox, pagingToken = null, hasMore = false))
        coEvery { chatController.getGroupChatFeed(any(), ChatFolder.ARCHIVED) } returns
            Result.success(ChatFeedPage(archived, pagingToken = null, hasMore = false))
    }

    private fun group(chatId: ChatId, at: Long) = ChatMetadata(
        chatId = chatId,
        type = ChatType.GROUP,
        members = emptyList(),
        lastMessage = null,
        lastActivity = Instant.fromEpochSeconds(at),
        isPrivate = true,
    )

    private fun feed(vararg chats: ChatMetadata) =
        ChatFeedPage(chats.toList(), pagingToken = null, hasMore = false)

    private fun roster(chatId: ChatId, result: Result<RosterPage>) {
        coEvery { chatController.getRoster(chatId, any(), any()) } returns result
    }

    private fun page(members: List<ID>, count: Long, hasMore: Boolean, version: Long = 1) = RosterPage(
        members = members.map(::member),
        rosterSummary = RosterSummary(memberCount = count, version = version),
        pagingToken = if (hasMore) listOf<Byte>(1) else null,
        hasMore = hasMore,
    )

    private fun member(user: ID) = mockk<ChatMember> { every { userId } returns user }

    private fun id(n: Int): ID = List(16) { n.toByte() }

    private fun chatId(n: Int) = ChatId(ByteArray(16) { n.toByte() })
}
