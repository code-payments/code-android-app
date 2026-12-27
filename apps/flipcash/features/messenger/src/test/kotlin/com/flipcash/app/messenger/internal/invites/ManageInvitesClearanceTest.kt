package com.flipcash.app.messenger.internal.invites

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.flipcash.app.messenger.internal.ScreenshotTheme
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Invite
import com.flipcash.services.models.chat.InviteId
import com.flipcash.shared.chat.HostInvite
import kotlin.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** At the end of the list, the last invite rests above the pinned button for each navigation mode. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ManageInvitesClearanceTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `gesture navigation leaves the last invite clear of the button`() =
        assertClearance(navigation = 24.dp, tappable = 0.dp)

    @Test
    fun `3-button navigation leaves the last invite clear of the button`() =
        assertClearance(navigation = 48.dp, tappable = 48.dp)

    private fun assertClearance(navigation: Dp, tappable: Dp) {
        var view: View? = null
        composeRule.setContent {
            view = LocalView.current
            ScreenshotTheme(dark = true) {
                ManageInvitesContent(
                    state = ManageInvitesViewModel.State(
                        loading = false,
                        active = List(20) { invite(it + 1) },
                    ),
                    onBack = {},
                    onRow = {},
                    onNewLink = {},
                )
            }
        }
        composeRule.runOnIdle {
            val density = composeRule.activity.resources.displayMetrics.density
            fun bottom(dp: Dp) = Insets.of(0, 0, 0, (dp.value * density).toInt())
            ViewCompat.dispatchApplyWindowInsets(
                view!!,
                WindowInsetsCompat.Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), bottom(navigation))
                    .setInsets(WindowInsetsCompat.Type.tappableElement(), bottom(tappable))
                    .build(),
            )
        }
        repeat(5) { composeRule.onNode(hasScrollAction()).performTouchInput { swipeUp() } }
        composeRule.waitForIdle()

        val row = composeRule.onAllNodesWithTag("manage_invites_row").onLast().getUnclippedBoundsInRoot()
        val button = composeRule.onNode(hasClickAction() and hasText("New Link")).getUnclippedBoundsInRoot()
        // The list's own 15 dp end padding, above the button however tall its bottom gap is.
        assertEquals(15f, (button.top - row.bottom).value, 0.5f)
    }

    private fun invite(n: Int) = HostInvite(
        Invite(
            id = InviteId(ByteArray(32) { n.toByte() }),
            chatId = ChatId(ByteArray(32) { 9 }),
            createdBy = List(32) { 1 },
            maxUses = 0,
            useCount = 0,
            createdAt = Instant.fromEpochSeconds(1_790_000_000L - n * 86_400L),
            expiresAt = null,
            status = Invite.Status.ACTIVE,
            secretEnvelope = null,
        ),
        url = "https://example.com/$n",
    )
}
