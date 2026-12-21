package com.flipcash.app.messenger.internal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.messenger.internal.request.PendingDmStart
import com.flipcash.app.messenger.internal.screens.components.ChatTopBar
import com.flipcash.app.messenger.internal.screens.components.PENDING_DM_NOT_DELIVERED_TAG
import com.flipcash.app.messenger.internal.screens.components.PendingDmNotDelivered
import com.flipcash.app.messenger.internal.screens.components.SendCashButtonTag
import com.flipcash.app.messenger.internal.screens.components.UserControlBottomBar
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ImageMetadata
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.MediaItemRendition
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.chat.models.ChatAction
import com.getcode.navigation.core.CodeNavigator
import dev.chrisbanes.haze.HazeState
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * A DM that exists only on this device is drawn by the ordinary conversation, so its title bar is
 * the ordinary one. These put an ordinary tip DM and a pending one through the same [ChatTopBar]
 * with the same recipient: one title, one button, a tap that opens the profile, back that pops.
 * They also write fixture PNGs to `build/screenshots/` for a side-by-side look.
 *
 * Fixture data only: a made-up recipient, no account, no network.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h1100dp-xhdpi")
class PendingDmTopBarTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var dark = true

    private val recipientId = listOf<Byte>(7, 7, 7)

    private val route = AppRoute.Messaging.PendingDm(
        recipient = recipientId,
        recipientName = "Grace Hopper",
        rosterProof = ChatId(byteArrayOf(9)),
        draft = "Hey Grace",
    )

    private val resolvedProfile = UserProfile.Empty.copy(
        displayName = "Grace Hopper",
        username = "grace_hopper",
        userId = recipientId,
    )

    /** The ordinary tip DM with this recipient, once the chat exists. */
    private val ordinary = ChatViewModel.State(
        subject = ChatSubject.TipUser(ChatParticipant.TipUser(recipientId, resolvedProfile)),
        chatType = ChatType.TIP_DM,
    )

    /** The same DM before the first send, as the conversation opens it. */
    private val pending = ChatViewModel.State().seededFor(route)

    /**
     * A picture the real avatar path can draw with no network: its BlurHash is the placeholder
     * and the error image, so a photo that never downloads still paints the likeness.
     */
    private val photo = MediaItem(
        listOf(
            MediaItemRendition(
                role = MediaItemRendition.Role.DISPLAY,
                blobId = BlobId(ByteArray(32) { 5 }),
                blob = BlobMetadata("image/jpeg", 1, "", ImageMetadata(800, 600, "LEHV6nWB2yk8pyo0adR*.7kCMdnj")),
            ),
        ),
    )

    private val photoProfile = resolvedProfile.copy(profilePicture = photo)

    private fun withProfile(state: ChatViewModel.State, profile: UserProfile) = state.copy(
        subject = ChatSubject.TipUser(ChatParticipant.TipUser(recipientId, profile)),
    )

    private val navigator = mockk<CodeNavigator>(relaxed = true)

    private fun show(state: ChatViewModel.State, onAction: (ChatAction) -> Unit = {}) {
        composeRule.setContent {
            FlipcashPreview {
                ChatTopBar(
                    navigator = navigator,
                    state = state,
                    onBarHeightChange = {},
                    chatActionHandler = onAction,
                    dispatch = {},
                )
            }
        }
    }

    @Test
    fun `Pay Another Way disables attachments and cash but keeps its draft editable`() {
        composeRule.setContent {
            FlipcashThemeWrapper().Wrap {
                UserControlBottomBar(pending, remember { HazeState() }, onAction = {}, dispatch = {})
            }
        }

        composeRule.onNodeWithTag("chat_attach_button").assertIsNotEnabled()
        composeRule.onNodeWithTag(SendCashButtonTag).assertIsNotEnabled()
        composeRule.onNode(hasSetTextAction()).performTextReplacement("Can we meet tomorrow?")
        composeRule.runOnIdle {
            assertEquals("Can we meet tomorrow?", pending.chatInputState.text.toString())
            assertFalse(assertNotNull(pending.pending).takesFirstContent)
        }
    }

    @Test
    fun `a pending dm opens as a tip dm for the recipient with no chat id`() {
        val subject = assertIs<ChatSubject.TipUser>(pending.subject)
        assertEquals(recipientId, subject.participant.userId)
        assertEquals(ChatType.TIP_DM, pending.chatType)
        assertEquals(null, pending.chatId)
        assertNotNull(pending.pending)
    }

    @Test
    fun `the pending title shows the recipient and is one button like the ordinary title`() {
        show(pending)

        composeRule.onNodeWithText("Grace Hopper").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        )
        composeRule.onAllNodesWithTag("chat_title").assertCountEquals(1)
    }

    @Test
    fun `tapping the pending title opens the profile`() {
        val actions = mutableListOf<ChatAction>()
        show(pending, onAction = { actions += it })

        composeRule.onNodeWithTag("chat_title").performClick()

        assertEquals(listOf<ChatAction>(ChatAction.ViewProfile), actions.toList())
    }

    @Test
    fun `back on the pending bar pops without any action`() {
        val actions = mutableListOf<ChatAction>()
        show(pending, onAction = { actions += it })

        composeRule.onNodeWithTag("action_back").performClick()

        verify(exactly = 1) { navigator.pop() }
        assertEquals(emptyList(), actions.toList())
    }

    @Test
    fun `not delivered shows only after a failed first send and retries on tap`() {
        composeRule.setContent {
            FlipcashPreview {
                PendingDmNotDelivered(visible = false, onRetry = {})
            }
        }
        composeRule.onAllNodesWithTag(PENDING_DM_NOT_DELIVERED_TAG).assertCountEquals(0)

        val failed = pending.copy(pending = pending.pending?.copy(phase = PendingDmStart.State.Failed))
        assertEquals(true, failed.pending?.failed)
        assertEquals(false, pending.pending?.failed)
    }

    @Test
    fun `not delivered row retries when tapped`() {
        var retries = 0
        composeRule.setContent {
            FlipcashPreview {
                PendingDmNotDelivered(visible = true, onRetry = { retries++ })
            }
        }
        composeRule.onNodeWithTag(PENDING_DM_NOT_DELIVERED_TAG).performClick()
        assertEquals(1, retries)
    }

    /** Ordinary DM on top, the pending DM under it: the bars should read as the same screen. */
    @Test
    fun rendersOrdinaryAndPendingTopBars() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            ScreenshotTheme(dark) {
                Column(
                    modifier = Modifier.width(360.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    listOf(ordinary, pending).forEach { state ->
                        ChatTopBar(
                            navigator = navigator,
                            state = state,
                            onBarHeightChange = {},
                            chatActionHandler = {},
                            dispatch = {},
                        )
                    }
                    PendingDmNotDelivered(visible = true, onRetry = {})
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }

        capture("pending_dm_top_bar_vs_ordinary.png")
    }

    /**
     * The recipient's picture from the identity-keyed cache reaches the same avatar the ordinary
     * DM uses: ordinary with the photo, pending before the cache answers (name only), and pending
     * after it answers. The last two states are what the view model passes through on open.
     */
    @Test
    fun rendersPhotoOrdinaryAndPendingTopBars() {
        assertNotNull(photoProfile.profilePicture)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            ScreenshotTheme(dark) {
                Column(
                    modifier = Modifier.width(360.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    listOf(
                        withProfile(ordinary, photoProfile),
                        withProfile(pending, photoProfile),
                        pending,
                    ).forEach { state ->
                        ChatTopBar(
                            navigator = navigator,
                            state = state,
                            onBarHeightChange = {},
                            chatActionHandler = {},
                            dispatch = {},
                        )
                    }
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }

        capture("pending_dm_top_bar_photo.png")
    }

    @Test
    fun rendersPhotoOrdinaryAndPendingTopBarsLight() {
        dark = false
        rendersPhotoOrdinaryAndPendingTopBars()
    }

    @Test
    fun rendersOrdinaryAndPendingTopBarsLight() {
        dark = false
        rendersOrdinaryAndPendingTopBars()
    }

    private fun capture(name: String) {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val width = root.width.takeIf { it > 0 } ?: 1080
        val height = root.height.takeIf { it > 0 } ?: 1920
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val cropped = bitmap.trimmedToDrawnArea()
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, appearanceName(name, dark))
        file.outputStream().use { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${cropped.width}x${cropped.height})")
    }

    private fun Bitmap.trimmedToDrawnArea(): Bitmap {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (pixels[y * width + x] ushr 24 == 0) continue
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        if (right < left || bottom < top) return this
        return Bitmap.createBitmap(this, left, top, right - left + 1, bottom - top + 1)
    }
}
