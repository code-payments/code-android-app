package com.flipcash.app.messenger.internal.screens.components

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.contacts.DeviceContact
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.UnreadDividerLifetime
import com.flipcash.app.messenger.internal.withSeparators
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.ChatRules
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.shared.chat.ChatMembership
import com.flipcash.shared.chat.GroupAccess
import com.flipcash.shared.chat.UnreadBoundary
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.ChatQuoteSnippet
import com.flipcash.shared.chat.models.LinkCard
import com.flipcash.shared.chat.models.LinkCardResolution
import com.flipcash.shared.chat.models.SeparatorConfig
import com.getcode.theme.CodeTheme
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.theme.ScaffoldBarPlacement
import dev.chrisbanes.haze.HazeState
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A stored chat opens with its rows drawn from disk while the input bar's state is still arriving.
 * The bar overlays a bottom-anchored transcript and pads it by its own height, so any change in
 * that height moves every row on screen. These host the bar and the transcript as MessengerScreen
 * does, build each state with the real reducers in the order the open dispatches them, and check
 * that a row drawn before the late events stays where it was through every frame after them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xxhdpi")
class ChatBarReserveTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val chatId = ChatId(byteArrayOf(3))
    private val start = Instant.fromEpochMilliseconds(1_700_000_000_000)

    private fun ChatViewModel.State.after(vararg events: ChatViewModel.Event): ChatViewModel.State =
        events.fold(this) { state, event ->
            ChatViewModel.stateReducer(event, UnreadDividerLifetime.UntilClose)(state)
        }

    private fun membership(isMember: Boolean, rules: ChatRules?) = ChatMembership(
        metadata = mockk<ChatMetadata>(relaxed = true) {
            every { this@mockk.chatId } returns this@ChatBarReserveTest.chatId
            every { this@mockk.rules } returns rules
            every { rosterSummary.memberCount } returns 3L
        },
        isMember = isMember,
    )

    /** What the view model dispatches when it opens a group the feed holds: the row, then the open. */
    private fun openedFromFeed(isMember: Boolean = true, rules: ChatRules? = null) = ChatViewModel.State().after(
        ChatViewModel.Event.OnGroupResolved(membership(isMember, rules)),
        ChatViewModel.Event.OnChatOpened(ChatIdentifier.ByChatId(chatId)),
    )

    /** The typing flow's answer for a group, which lands about half a second after the rows on a device. */
    private val typingResolved = ChatViewModel.Event.TypingEnabled(true)
    private val staffOnly = ChatRules(listener = emptyList(), speaker = listOf(ChatRuleRequirement.Staff))

    /** The newest message's bounds. It sits on the bar, since the transcript fills the screen. */
    private val newestRow: Rect
        get() = composeRule.onAllNodesWithText(NEWEST).fetchSemanticsNodes().first().boundsInRoot

    /** The input field's bounds. */
    private val inputField: Rect
        get() = composeRule.onAllNodesWithTag("chat_message_input").fetchSemanticsNodes().first().boundsInRoot

    /** The theme's `grid.x2` in pixels and the hosting view, both from the last [host]. */
    private var gridX2Px = 0
    private var hostView: View? = null

    /**
     * Hosts [state] over a transcript longer than the screen, as a stored chat opens, and settles
     * it with a navigation bar of [navPx] and a keyboard of [imePx]. Returns the newest row's bounds.
     */
    private fun host(
        state: MutableState<ChatViewModel.State>,
        navPx: Int = NAV_PX,
        imePx: Int = 0,
        withBottomBar: MutableState<Boolean> = mutableStateOf(true),
    ): Rect {
        // Newest first, as the transcript pages: in this reverse layout the first item is the bottom one.
        val bubbles = (0 until ROWS).map { age ->
            ChatListItem.ContentBubble(
                messageId = (ROWS - age).toLong(),
                contentIndex = 0,
                content = MessageContent.Text(if (age == 0) NEWEST else "older $age"),
                isFromSelf = true,
                timestamp = start - age.minutes,
            )
        }
        val loaded = LoadState.NotLoading(endOfPaginationReached = true)
        val page = PagingData.from<ChatListItem.TranscriptMessage>(bubbles, LoadStates(loaded, loaded, loaded))
        val paged = flowOf(page.withSeparators(UnreadBoundary.None, SeparatorConfig.DayOnly))
        var view: View? = null
        composeRule.setContent {
            view = LocalView.current
            hostView = view
            FlipcashThemeWrapper().Wrap {
                // As MessengerScreen lays it out: the bar rides the keyboard by an offset and the
                // list follows it through the shared insets, with no keyboard padding on the scaffold.
                val composerInsets = rememberComposerInsets()
                gridX2Px = with(LocalDensity.current) { CodeTheme.dimens.grid.x2.roundToPx() }
                CodeScaffold(
                    barPlacement = ScaffoldBarPlacement.Overlay,
                    bottomBar = {
                        if (withBottomBar.value) {
                            Box(modifier = Modifier.liftedWithKeyboard(composerInsets)) {
                                UserControlBottomBar(
                                    state = state.value,
                                    hazeState = remember { HazeState() },
                                    onAction = {},
                                    dispatch = {},
                                    insets = composerInsets,
                                )
                            }
                        }
                    },
                ) { padding ->
                    MessageList(
                        composerInsets = composerInsets,
                        contentPadding = padding,
                        state = state.value,
                        messages = paged.collectAsLazyPagingItems(),
                        separatorConfig = SeparatorConfig.DayOnly,
                        onAction = {},
                        linkCardResolution = Unresolved,
                    )
                }
            }
        }
        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                view!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navPx))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                    .setVisible(WindowInsetsCompat.Type.ime(), imePx > 0)
                    .build(),
            )
        }
        composeRule.waitUntil(5_000) { composeRule.onAllNodesWithText(NEWEST).fetchSemanticsNodes().isNotEmpty() }
        settle()
        return newestRow
    }

    private fun settle() {
        composeRule.mainClock.advanceTimeBy(1_000)
        composeRule.waitForIdle()
    }

    /**
     * Applies [events] to [state] and returns every distinct position the newest row takes over the next
     * second, frame by frame, so a move that springs back still shows.
     */
    private fun positionsAfter(
        state: MutableState<ChatViewModel.State>,
        vararg events: ChatViewModel.Event,
    ): Set<Rect> {
        composeRule.mainClock.autoAdvance = false
        state.value = state.value.after(*events)
        val seen = linkedSetOf<Rect>()
        repeat(FRAMES) {
            composeRule.mainClock.advanceTimeByFrame()
            seen += newestRow
        }
        composeRule.mainClock.autoAdvance = true
        return seen
    }

    @Test
    fun `a group opened from the feed keeps its rows still when typing resolves`() {
        val state = mutableStateOf(openedFromFeed())
        val drawn = host(state)

        assertEquals(setOf(drawn), positionsAfter(state, typingResolved))
    }

    @Test
    fun `a restored multi-line draft keeps the rows still when typing resolves`() {
        val opened = openedFromFeed()
        opened.chatInputState.setTextAndPlaceCursorAtEnd("one\ntwo\nthree")
        val state = mutableStateOf(opened)
        val drawn = host(state)

        assertEquals(setOf(drawn), positionsAfter(state, typingResolved))
    }

    @Test
    fun `a reply strip keeps the rows still when typing resolves`() {
        val quote = ChatQuote(
            messageId = 1,
            authorName = "Ada",
            snippet = ChatQuoteSnippet.Text("hi"),
            accent = null,
            nameAccent = null,
        )
        val state = mutableStateOf(openedFromFeed().after(ChatViewModel.Event.ReplyToMessage(quote)))
        val drawn = host(state)

        assertEquals(setOf(drawn), positionsAfter(state, typingResolved))
    }

    @Test
    fun `with the keyboard up the rows stay still when typing resolves`() {
        val state = mutableStateOf(openedFromFeed())
        val drawn = host(state, imePx = IME_PX)

        assertEquals(setOf(drawn), positionsAfter(state, typingResolved))
    }

    @Test
    fun `with the keyboard up the newest message rides on the composer`() {
        val state = mutableStateOf(openedFromFeed().after(typingResolved))
        host(state)
        val restingGap = inputField.top - newestRow.bottom

        composeRule.runOnIdle {
            ViewCompat.dispatchApplyWindowInsets(
                hostView!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, NAV_PX))
                    .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, IME_PX))
                    .setVisible(WindowInsetsCompat.Type.ime(), true)
                    .build(),
            )
        }
        settle()

        // The input clears the keyboard, and the newest message closes up by the x2 margin the
        // composer gave up when it stopped resting into the navigation bar.
        assertTrue(inputField.bottom <= hostView!!.height - IME_PX)
        assertEquals(restingGap - gridX2Px, inputField.top - newestRow.bottom)
    }

    @Test
    fun `a contact DM whose composer stays closed keeps its rows still when typing resolves`() {
        val contact = DeviceContact(
            e164 = "+15551234567",
            androidContactId = 1L,
            displayName = "Ada Lovelace",
            photoUri = null,
            displayNumber = "(555) 123-4567",
        )
        // A contact DM has no answer until the typing flow reads the transcript for a payment.
        val state = mutableStateOf(
            ChatViewModel.State().after(ChatViewModel.Event.OnChatOpened(ChatIdentifier.ByContact(contact, chatId))),
        )
        val drawn = host(state)

        assertEquals(setOf(drawn), positionsAfter(state, ChatViewModel.Event.TypingEnabled(false)))
    }

    @Test
    fun `a bar with nothing to draw leaves no gap under the rows and none when typing resolves`() {
        // Outside the group with the rate still undecided: the gate withholds the composer and
        // draws no panel yet, so the bar is empty.
        val undecided = openedFromFeed(isMember = false)
            .after(ChatViewModel.Event.OnGroupAccessResolved(GroupAccess.Undetermined))
        val state = mutableStateOf(undecided)
        val withBar = mutableStateOf(true)
        val drawn = host(state, withBottomBar = withBar)

        assertEquals(setOf(drawn), positionsAfter(state, typingResolved))

        withBar.value = false
        settle()
        assertEquals(drawn, newestRow)
    }

    @Test
    fun `a group with no speaker rules shows its composer from the first frame`() {
        assertTrue(openedFromFeed().composerRevealed)
    }

    @Test
    fun `a group with speaker rules holds its composer hidden but measured until they are checked`() {
        // Until the balance and staff flag are read, a member the rules keep from speaking would see
        // the composer before the gate took its place.
        val opened = openedFromFeed(rules = staffOnly)
        assertFalse(opened.composerRevealed)

        val state = mutableStateOf(opened)
        val drawn = host(state)
        val checked = ChatViewModel.Event.OnSpeakerBlockResolved(block = null)

        assertEquals(setOf(drawn), positionsAfter(state, checked, typingResolved))
        assertTrue(state.value.composerRevealed)
    }

    @Test
    fun `a speaker check that runs out of time shows the composer without moving rows`() {
        val state = mutableStateOf(openedFromFeed(rules = staffOnly))
        val drawn = host(state)

        assertEquals(setOf(drawn), positionsAfter(state, ChatViewModel.Event.OnSpeakerCheckTimedOut, typingResolved))
        assertTrue(state.value.composerRevealed)
    }

    @Test
    fun `a group whose rules hold no requirement shows its composer from the first frame`() {
        assertTrue(openedFromFeed(rules = ChatRules(listener = emptyList(), speaker = emptyList())).composerRevealed)
    }

    private object Unresolved : LinkCardResolution {
        override val revision: StateFlow<Int> = MutableStateFlow(0)
        override fun peek(card: LinkCard): LinkCard = card
        override suspend fun resolve(card: LinkCard): LinkCard = card
    }

    private companion object {
        /** A 24 dp gesture navigation bar at xxhdpi. */
        const val NAV_PX = 72
        const val IME_PX = 900
        const val FRAMES = 60
        const val ROWS = 30
        const val NEWEST = "newest"
    }
}
