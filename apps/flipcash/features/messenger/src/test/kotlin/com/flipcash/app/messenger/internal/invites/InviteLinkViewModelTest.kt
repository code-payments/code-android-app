package com.flipcash.app.messenger.internal.invites

import com.flipcash.analytics.GroupInviteMethod
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analyticsId
import android.content.ClipboardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.core.extensions.SensitiveClipKey
import com.flipcash.services.models.GetChatInvitesError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Invite
import com.flipcash.services.models.chat.InviteId
import com.flipcash.shared.chat.GroupCardLinks
import com.flipcash.shared.chat.HostInvite
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteAccess
import com.flipcash.shared.chat.InviteCreation
import com.getcode.manager.BottomBarManager
import com.getcode.manager.SelectedBottomBarAction
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.verify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import kotlin.time.Instant

/**
 * The invite variant of the share sheet (frames 1b, 1f, 1c, 1e). The sheet opens from the tap on
 * Share Invite Link, so opening with no current link makes one; each way CreateInvite can end maps
 * to its own alert; a specific invite from Manage Invites never creates.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class InviteLinkViewModelTest {

    private val chatId = ChatId(ByteArray(32) { 5 })
    private val hostInvites = mockk<HostInvites>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true) {
        every { getString(any<Int>()) } returns "text"
    }
    private val clipboard =
        ApplicationProvider.getApplicationContext<Context>().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val listed = MutableStateFlow<Map<ChatId, List<HostInvite>>>(emptyMap())

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        BottomBarManager.clear()
        every { hostInvites.state } returns listed
        coEvery { hostInvites.load(chatId) } returns Result.success(emptyList())
        every { hostInvites.current(chatId) } returns null
        every { hostInvites.access } returns access
        coEvery { hostInvites.refreshAccess(chatId) } returns Result.success(true)
    }

    /** The server's `can_invite` answers, as [HostInvites] holds them: a yes at viewer state 5. */
    private val access = MutableStateFlow(mapOf(chatId to InviteAccess(allowed = true, version = 5)))

    /** A manager at viewer state 5, and the same viewer once the grant is taken away at 6. */
    private val manager = InviteAccessKey(chatId, localGrant = true, revision = 5)
    private val demoted = InviteAccessKey(chatId, localGrant = false, revision = 6)

    private fun TestScope.effectsOf(model: InviteLinkViewModel): Channel<InviteLinkViewModel.Effect> {
        val effects = Channel<InviteLinkViewModel.Effect>(Channel.UNLIMITED)
        backgroundScope.launch { model.effects.collect { effects.send(it) } }
        runCurrent()
        return effects
    }

    private fun Channel<InviteLinkViewModel.Effect>.drain(): List<InviteLinkViewModel.Effect> =
        generateSequence { tryReceive().getOrNull() }.toList()

    /** Offline: the list fails, and the invite picked in Manage Invites is still in memory. */
    private fun cachedOffline(): HostInvite {
        val picked = hostInvite("https://x/chat/invite#s=picked")
        listed.value = mapOf(chatId to listOf(picked))
        coEvery { hostInvites.load(chatId) } returns Result.failure(IOException("offline"))
        return picked
    }

    @After
    fun tearDown() {
        BottomBarManager.clear()
        Dispatchers.resetMain()
    }

    private val analytics = RecordingAnalytics()

    private fun viewModel() =
        InviteLinkViewModel(hostInvites, resources, clipboard, analytics, GroupCardLinks())

    private var seed = 1
    private fun hostInvite(url: String?, useCount: Long = 0, maxUses: Long = 0): HostInvite {
        val n = seed++
        val invite = mockk<Invite>(relaxed = true) {
            every { id } returns InviteId(ByteArray(32) { n.toByte() })
            every { expiresAt } returns Instant.fromEpochSeconds(1_800_000_000)
            every { this@mockk.useCount } returns useCount
            every { this@mockk.maxUses } returns maxUses
        }
        return HostInvite(invite, url)
    }

    @Test
    fun `opening with no current link creates at once and goes through creating to ready`() = runTest {
        val gate = CompletableDeferred<InviteCreation>()
        coEvery { hostInvites.currentOrCreate(chatId) } coAnswers { gate.await() }
        val model = viewModel()

        model.open(chatId, null)
        assertEquals(InviteLinkState.Creating, model.state.value.link)
        coVerify(exactly = 1) { hostInvites.currentOrCreate(chatId) }

        gate.complete(InviteCreation.Created(hostInvite("https://x/chat/invite#s=new", maxUses = 5)))
        val ready = model.state.value.link as InviteLinkState.Ready
        assertEquals("https://x/chat/invite#s=new", ready.url)
        assertEquals(5L, ready.maxUses)
    }

    @Test
    fun `tiles do nothing while the link is being made`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val model = viewModel()
        model.open(chatId, null)

        model.onShare(null)
        model.onCopy(null)
        model.onSend()

        assertEquals(InviteLinkState.Creating, model.state.value.link)
        assertEquals(null, clipboard.primaryClip)
        coVerify(exactly = 1) { hostInvites.currentOrCreate(chatId) }
    }

    @Test
    fun `an existing current link opens ready without creating`() = runTest {
        every { hostInvites.current(chatId) } returns hostInvite("https://x/chat/invite#s=a", useCount = 2, maxUses = 10)
        val model = viewModel()
        model.open(chatId, null)

        val ready = model.state.value.link as InviteLinkState.Ready
        assertEquals(2L, ready.useCount)
        model.onShare(null)

        assertEquals("https://x/chat/invite#s=a", (model.effects.first() as InviteLinkViewModel.Effect.Share).url)
        coVerify(exactly = 0) { hostInvites.currentOrCreate(any()) }
    }

    @Test
    fun `copy puts the link on the clipboard marked sensitive and says copied`() = runTest {
        every { hostInvites.current(chatId) } returns hostInvite("https://x/chat/invite#s=a")
        val model = viewModel()
        model.open(chatId, null)

        model.onCopy(null)

        val clip = clipboard.primaryClip!!
        assertEquals("https://x/chat/invite#s=a", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras!!.getBoolean(SensitiveClipKey))
        assertEquals(InviteLinkViewModel.Effect.Copied, model.effects.first())
    }

    @Test
    fun `send hands the link to the picked chats`() = runTest {
        every { hostInvites.current(chatId) } returns hostInvite("https://x/chat/invite#s=a")
        val model = viewModel()
        model.open(chatId, null)

        model.onSend()

        assertEquals("https://x/chat/invite#s=a", (model.effects.first() as InviteLinkViewModel.Effect.Send).url)
    }

    @Test
    fun `denied shows 1e with the join link on offer and closes behind it`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } returns InviteCreation.NotAvailable
        val model = viewModel()
        model.open(chatId, null)

        assertEquals(InviteLinkState.None, model.state.value.link)
        val message = BottomBarManager.messages.value.single()
        assertTrue(message.showCancel)
        message.actions.first().onClick()
        assertEquals(InviteLinkViewModel.Effect.OpenJoinLink, model.effects.first())
        coVerify(exactly = 1) { hostInvites.currentOrCreate(chatId) }
    }

    @Test
    fun `dismissing 1e closes the sheet`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } returns InviteCreation.NotAvailable
        val model = viewModel()
        model.open(chatId, null)

        BottomBarManager.messages.value.single().onClose(SelectedBottomBarAction(-1))

        assertEquals(InviteLinkViewModel.Effect.Close, model.effects.first())
    }

    @Test
    fun `too many offers Manage Invites and Cancel`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } returns InviteCreation.TooMany
        val model = viewModel()
        model.open(chatId, null)

        val message = BottomBarManager.messages.value.single()
        assertTrue(message.showCancel)
        message.actions.first().onClick()
        assertEquals(InviteLinkViewModel.Effect.OpenManageInvites, model.effects.first())
        assertEquals(InviteLinkState.None, model.state.value.link)
    }

    @Test
    fun `any other failure shows the generic error and closes behind it`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } returns InviteCreation.Failed(IllegalStateException())
        val model = viewModel()
        model.open(chatId, null)

        assertEquals(InviteLinkState.None, model.state.value.link)
        BottomBarManager.messages.value.single().onClose(SelectedBottomBarAction(-1))
        assertEquals(InviteLinkViewModel.Effect.Close, model.effects.first())
    }

    @Test
    fun `a denied list at open takes the access away and closes`() = runTest {
        coEvery { hostInvites.load(chatId) } returns Result.failure(GetChatInvitesError.Denied())
        val model = viewModel()
        model.onViewer(manager)

        model.open(chatId, null)

        // Recorded against the viewer state the sheet was open under.
        verify { hostInvites.revokeAccess(chatId, 5) }
        assertEquals(InviteLinkViewModel.Effect.Close, model.effects.first())
        assertEquals(InviteLinkState.None, model.state.value.link)
        coVerify(exactly = 0) { hostInvites.currentOrCreate(any()) }
    }

    @Test
    fun `a cached link is not shared, copied or put on the card once the permission is gone`() = runTest {
        val picked = cachedOffline()
        val cards = GroupCardLinks()
        val model = InviteLinkViewModel(hostInvites, resources, clipboard, analytics, cards)
        model.onViewer(manager)
        model.open(chatId, picked.invite.id.toHex())
        assertTrue(model.state.value.link is InviteLinkState.Ready)
        val effects = effectsOf(model)

        // The chat's viewer state moves to 6 without the grant, with the sheet up.
        model.onViewer(demoted)
        runCurrent()
        assertEquals(InviteLinkState.None, model.state.value.link)
        assertEquals(listOf<InviteLinkViewModel.Effect>(InviteLinkViewModel.Effect.Close), effects.drain())

        model.onShare(demoted)
        model.onCopy(demoted)
        model.onSend()
        runCurrent()

        assertFalse(model.handOverCard(demoted))
        assertEquals(null, cards.take(chatId))
        assertFalse(clipboard.hasPrimaryClip())
        assertEquals(emptyList<InviteLinkViewModel.Effect>(), effects.drain())
    }

    /** The list loads, and the invite picked in Manage Invites comes back with its link. */
    private fun listedOnline(): HostInvite {
        val picked = hostInvite("https://x/chat/invite#s=picked")
        listed.value = mapOf(chatId to listOf(picked))
        coEvery { hostInvites.load(chatId) } returns Result.success(listOf(picked))
        return picked
    }

    /** No `can_invite` answer is held, and [getChat] is how every ask for one ends. */
    private fun nothingHeld(getChat: suspend () -> Result<Boolean>) {
        access.value = emptyMap()
        coEvery { hostInvites.refreshAccess(chatId) } coAnswers { getChat() }
    }

    /**
     * What the sheet lets out from here: its link, what it sent on the way, and each action tried
     * after, at taps that read [viewer] as the chat's state.
     */
    private fun TestScope.letOut(
        model: InviteLinkViewModel,
        cards: GroupCardLinks,
        effects: Channel<InviteLinkViewModel.Effect>,
        viewer: InviteAccessKey?,
    ): List<String> {
        runCurrent()
        val before = effects.drain().map { it.toString() }
        model.onShare(viewer)
        model.onCopy(viewer)
        model.onSend()
        runCurrent()
        val actions = effects.drain().map { it.toString() }
        val handed = model.handOverCard(viewer)
        return listOf(
            "link=${model.state.value.link::class.simpleName}",
            "before=$before",
            "actions=$actions",
            "clipboard=${clipboard.hasPrimaryClip()}",
            "card=$handed/${cards.take(chatId) != null}",
        )
    }

    private val nothingOut = listOf("link=None", "before=[Close]", "actions=[]", "clipboard=false", "card=false/false")
    private val everythingOut =
        listOf("link=Ready", "before=[]", "actions=[Share, Copied, Send]", "clipboard=true", "card=true/true")

    @Test
    fun `a listed link is not shared, copied or put on the card once the grant goes and GetChat failed`() = runTest {
        nothingHeld { Result.failure(IOException("offline")) }
        val picked = listedOnline()
        val cards = GroupCardLinks()
        val model = InviteLinkViewModel(hostInvites, resources, clipboard, analytics, cards)
        model.onViewer(manager)
        model.open(chatId, picked.invite.id.toHex())
        assertTrue(model.state.value.link is InviteLinkState.Ready)
        val effects = effectsOf(model)
        coVerify(exactly = 1) { hostInvites.refreshAccess(chatId) }
        assertEquals("no answer was ever held", emptyMap<ChatId, InviteAccess>(), access.value)

        // The stored viewer state moves from the grant at 5 to none at 6, with the sheet up.
        model.onViewer(demoted)

        assertEquals(nothingOut, letOut(model, cards, effects, demoted))
    }

    @Test
    fun `a listed link is not shared, copied or put on the card once the grant goes and GetChat has not answered`() = runTest {
        nothingHeld { kotlinx.coroutines.awaitCancellation() }
        val picked = listedOnline()
        val cards = GroupCardLinks()
        val model = InviteLinkViewModel(hostInvites, resources, clipboard, analytics, cards)
        model.onViewer(manager)
        model.open(chatId, picked.invite.id.toHex())
        assertTrue(model.state.value.link is InviteLinkState.Ready)
        val effects = effectsOf(model)
        assertEquals("no answer was ever held", emptyMap<ChatId, InviteAccess>(), access.value)

        // The stored viewer state moves from the grant at 5 to none at 6, with that call still out.
        model.onViewer(demoted)

        assertEquals(nothingOut, letOut(model, cards, effects, demoted))
    }

    @Test
    fun `Manage Invites is not opened from a sheet whose grant went with no answer held`() = runTest {
        nothingHeld { Result.failure(IOException("offline")) }
        val picked = listedOnline()
        val model = viewModel()
        model.onViewer(manager)
        model.open(chatId, picked.invite.id.toHex())
        assertFalse(model.isDenied(manager))

        // The screen reads the chat's newest state at the tap, which the sheet may not have been given yet.
        assertTrue(model.isDenied(demoted))
        model.onViewer(demoted)
        assertTrue(model.isDenied(demoted))
    }

    /**
     * One tap on a sheet showing a listed link with no `can_invite` answer held. The sheet was last
     * given [bound]. The chat's state is [live] by the time of the tap, which reads it there, and
     * the sheet is given it only afterwards.
     */
    private fun TestScope.tapAhead(
        bound: InviteAccessKey,
        live: InviteAccessKey,
        getChat: suspend () -> Result<Boolean>,
        tap: InviteLinkViewModel.(InviteAccessKey?) -> Any?,
    ): List<String> {
        var asked = 0
        nothingHeld {
            asked++
            getChat()
        }
        val picked = listedOnline()
        val cards = GroupCardLinks()
        val model = InviteLinkViewModel(hostInvites, resources, clipboard, analytics, cards)
        model.onViewer(bound)
        model.open(chatId, picked.invite.id.toHex())
        assertTrue(model.state.value.link is InviteLinkState.Ready)
        val effects = effectsOf(model)
        assertEquals("no answer was ever held", emptyMap<ChatId, InviteAccess>(), access.value)

        val handed = model.tap(live) == true
        runCurrent()
        val atTap = listOf(
            "link=${model.state.value.link::class.simpleName}",
            "effects=${effects.drain().map { it.toString() }}",
            "clipboard=${clipboard.hasPrimaryClip()}",
            "card=$handed/${cards.take(chatId) != null}",
            "asked=$asked",
        )
        // The sheet is given the same state a frame later.
        model.onViewer(live)
        runCurrent()
        return atTap + "later=${effects.drain().map { it.toString() }}"
    }

    /** Each tile tapped once on its own sheet, the copy last because the clipboard outlives a sheet. */
    private fun TestScope.tilesAhead(
        bound: InviteAccessKey,
        live: InviteAccessKey,
        getChat: suspend () -> Result<Boolean> = { Result.failure(IOException("offline")) },
    ): Map<String, List<String>> = mapOf(
        "share" to tapAhead(bound, live, getChat) { onShare(it) },
        "card" to tapAhead(bound, live, getChat) { handOverCard(it) },
        "copy" to tapAhead(bound, live, getChat) { onCopy(it) },
    )

    /** The tap closed the sheet and let nothing out, and being given the state later added nothing. */
    private val shutAtTheTap =
        listOf("link=None", "effects=[Close]", "clipboard=false", "card=false/false", "asked=1", "later=[]")

    @Test
    fun `a tap that reads the grant gone before the sheet is given it lets nothing out, GetChat failed`() = runTest {
        // The stored viewer state has moved from the grant at 5 to none at 6. The sheet still holds 5.
        val out = tilesAhead(bound = manager, live = demoted)

        assertEquals(mapOf("share" to shutAtTheTap, "card" to shutAtTheTap, "copy" to shutAtTheTap), out)
    }

    @Test
    fun `a tap that reads the grant gone before the sheet is given it lets nothing out, GetChat not answered`() = runTest {
        val out = tilesAhead(bound = manager, live = demoted) { kotlinx.coroutines.awaitCancellation() }

        assertEquals(mapOf("share" to shutAtTheTap, "card" to shutAtTheTap, "copy" to shutAtTheTap), out)
    }

    @Test
    fun `a manager whose state moved on before the sheet was given it still shares, copies and opens the card`() = runTest {
        // A mute moves the version and nothing about inviting. The second ask is the sheet being given 7.
        val out = tilesAhead(bound = manager, live = InviteAccessKey(chatId, localGrant = true, revision = 7))

        assertEquals(
            mapOf(
                "share" to listOf("link=Ready", "effects=[Share]", "clipboard=false", "card=false/false", "asked=1", "later=[]"),
                "card" to listOf("link=Ready", "effects=[]", "clipboard=false", "card=true/true", "asked=1", "later=[]"),
                "copy" to listOf("link=Ready", "effects=[Copied]", "clipboard=true", "card=false/false", "asked=1", "later=[]"),
            ),
            out,
        )
    }

    @Test
    fun `a viewer first seen without the grant whose state moved on before the sheet was given it keeps the tiles`() = runTest {
        // No grant was ever seen here: the stored no may be one the server has granted over.
        val out = tilesAhead(bound = demoted, live = InviteAccessKey(chatId, localGrant = false, revision = 7))

        assertEquals(
            mapOf(
                "share" to listOf("link=Ready", "effects=[Share]", "clipboard=false", "card=false/false", "asked=1", "later=[]"),
                "card" to listOf("link=Ready", "effects=[]", "clipboard=false", "card=true/true", "asked=1", "later=[]"),
                "copy" to listOf("link=Ready", "effects=[Copied]", "clipboard=true", "card=false/false", "asked=1", "later=[]"),
            ),
            out,
        )
    }

    @Test
    fun `a sheet opened by a viewer first seen without the grant and never answered for keeps its link`() = runTest {
        nothingHeld { Result.failure(IOException("offline")) }
        val picked = listedOnline()
        val cards = GroupCardLinks()
        val model = InviteLinkViewModel(hostInvites, resources, clipboard, analytics, cards)
        // No grant was ever seen here: the stored no may be one the server has granted over.
        model.onViewer(demoted)
        model.open(chatId, picked.invite.id.toHex())
        val effects = effectsOf(model)
        // The state moves on for another reason, still without the grant.
        val moved = InviteAccessKey(chatId, localGrant = false, revision = 7)
        model.onViewer(moved)

        assertEquals(everythingOut, letOut(model, cards, effects, moved))
        assertFalse(model.isDenied(demoted))
    }

    @Test
    fun `a manager nobody answered for still shares, copies and opens the card as their state moves on`() = runTest {
        nothingHeld { Result.failure(IOException("offline")) }
        val picked = listedOnline()
        val cards = GroupCardLinks()
        val model = InviteLinkViewModel(hostInvites, resources, clipboard, analytics, cards)
        model.onViewer(manager)
        model.open(chatId, picked.invite.id.toHex())
        val effects = effectsOf(model)
        // A mute moves the version and nothing about inviting.
        val muted = InviteAccessKey(chatId, localGrant = true, revision = 7)
        model.onViewer(muted)

        assertEquals(everythingOut, letOut(model, cards, effects, muted))
    }

    @Test
    fun `a sheet opened by a viewer already refused shows no cached link`() = runTest {
        val picked = cachedOffline()
        access.value = mapOf(chatId to InviteAccess(allowed = false, version = 6))
        val model = viewModel()
        model.onViewer(demoted)
        model.open(chatId, picked.invite.id.toHex())
        val effects = effectsOf(model)

        model.onShare(demoted)
        model.onCopy(demoted)
        runCurrent()

        assertEquals(InviteLinkState.None, model.state.value.link)
        assertEquals(listOf<InviteLinkViewModel.Effect>(InviteLinkViewModel.Effect.Close), effects.drain())
        assertFalse(clipboard.hasPrimaryClip())
        assertFalse(model.handOverCard(demoted))
    }

    @Test
    fun `a manager still shares, copies and opens the card as their state moves on`() = runTest {
        val picked = cachedOffline()
        val model = viewModel()
        model.onViewer(manager)
        model.open(chatId, picked.invite.id.toHex())
        // A mute moves the version and nothing about inviting.
        val muted = InviteAccessKey(chatId, localGrant = true, revision = 7)
        model.onViewer(muted)
        val effects = effectsOf(model)

        model.onShare(muted)
        model.onCopy(muted)
        runCurrent()

        assertEquals(listOf("Share", "Copied"), effects.drain().map { it.toString() })
        assertEquals("https://x/chat/invite#s=picked", clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertTrue(model.handOverCard(muted))
    }

    @Test
    fun `a list that fails to load makes nothing`() = runTest {
        coEvery { hostInvites.load(chatId) } returns Result.failure(IllegalStateException())
        val model = viewModel()

        model.open(chatId, null)

        assertEquals(InviteLinkState.None, model.state.value.link)
        coVerify(exactly = 0) { hostInvites.currentOrCreate(any()) }
    }

    @Test
    fun `an invite picked in Manage Invites that can't be opened closes the sheet`() = runTest {
        val picked = hostInvite(url = null)
        listed.value = mapOf(chatId to listOf(picked))
        val model = viewModel()

        model.open(chatId, picked.invite.id.toHex())

        assertTrue(model.effects.first() is InviteLinkViewModel.Effect.Close)
    }

    @Test
    fun `a specific invite shares its own link and never creates`() = runTest {
        val picked = hostInvite("https://x/chat/invite#s=picked")
        listed.value = mapOf(chatId to listOf(picked))
        val model = viewModel()
        model.open(chatId, picked.invite.id.toHex())

        model.onShare(null)

        assertEquals("https://x/chat/invite#s=picked", (model.effects.first() as InviteLinkViewModel.Effect.Share).url)
        coVerify(exactly = 0) { hostInvites.currentOrCreate(any()) }
    }

    @Test
    fun `reopening on a different invite reloads and on the same one does nothing`() = runTest {
        val first = hostInvite("https://x/chat/invite#s=one")
        val second = hostInvite("https://x/chat/invite#s=two")
        listed.value = mapOf(chatId to listOf(first, second))
        val model = viewModel()

        model.open(chatId, first.invite.id.toHex())
        model.open(chatId, first.invite.id.toHex())
        coVerify(exactly = 1) { hostInvites.load(chatId) }
        assertEquals("https://x/chat/invite#s=one", (model.state.value.link as InviteLinkState.Ready).url)

        model.open(chatId, second.invite.id.toHex())
        coVerify(exactly = 2) { hostInvites.load(chatId) }
        assertEquals("https://x/chat/invite#s=two", (model.state.value.link as InviteLinkState.Ready).url)
    }

    @Test
    fun `state and effects never print the link`() {
        val ready = InviteLinkState.Ready("https://x/chat/invite#s=secret", null, 0, 0)
        assertFalse(ready.toString().contains("secret"))
        assertFalse(InviteLinkViewModel.Effect.Share("https://x/chat/invite#s=secret").toString().contains("secret"))
        assertFalse(InviteLinkViewModel.Effect.Send("https://x/chat/invite#s=secret").toString().contains("secret"))
    }

    @Test
    fun `making the link because none exists sends Invite Link Created`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } returns
            InviteCreation.Created(hostInvite("https://x/chat/invite#s=new"))
        val model = viewModel()
        model.open(chatId, null)

        assertEquals(
            listOf(GroupEvents.inviteLinkCreated(state = AnalyticsState.SUCCESS, error = null, chatId = chatId.analyticsId)),
            analytics.events,
        )
    }

    @Test
    fun `a refused create sends Invite Link Created with its error`() = runTest {
        coEvery { hostInvites.currentOrCreate(chatId) } returns InviteCreation.TooMany
        viewModel().open(chatId, null)

        assertEquals(
            listOf(GroupEvents.inviteLinkCreated(state = AnalyticsState.FAILURE, error = "TooManyInvites", chatId = chatId.analyticsId)),
            analytics.events,
        )
    }

    @Test
    fun `opening on a link that exists makes none and sends nothing`() = runTest {
        every { hostInvites.current(chatId) } returns hostInvite("https://x/chat/invite#s=a")
        viewModel().open(chatId, null)

        assertTrue(analytics.events.isEmpty())
    }

    @Test
    fun `share and copy send Invite Shared with Chat ID while send to chats does not`() = runTest {
        every { hostInvites.current(chatId) } returns hostInvite("https://x/chat/invite#s=a")
        val model = viewModel()
        model.open(chatId, null)

        model.onShare(null)
        model.onCopy(null)
        model.onSend()

        assertEquals(
            listOf(
                GroupEvents.inviteShared(GroupInviteMethod.SHARE, chatId = chatId.analyticsId),
                GroupEvents.inviteShared(GroupInviteMethod.COPY, chatId = chatId.analyticsId),
            ),
            analytics.events,
        )
    }
}
