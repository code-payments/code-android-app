package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.messenger.internal.MemberActions
import com.flipcash.app.messenger.internal.MembershipCheck
import com.flipcash.app.messenger.internal.ScreenshotTheme
import com.flipcash.app.messenger.internal.MentionDestination
import com.flipcash.services.models.UserProfile
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The group transcript's avatar tray: where a tap leads, what Message does for each resolver
 * answer, which rows the ⋯ offers, and that the hooks tying it to the transcript are in place.
 * The member sheet's own routes stay as they were (T16, T17).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class GroupAvatarTrayTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val viewer: ID = listOf(1)
    private val member: ID = listOf(3)
    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val profile = UserProfile.Empty.copy(displayName = "Sam", username = "sam", userId = member)
    private val sam = ChatParticipant.TipUser(member, profile)

    // -- where the transcript avatar leads --

    @Test
    fun `another member's avatar opens the tray with the chat origin`() {
        val step = avatarTapStep(sam, viewer)
        assertIs<ChatStep.GroupAvatarTray>(step)
        assertEquals(sam, step.contact)
        assertEquals(ProfileOrigin.Chat, step.origin)
    }

    @Test
    fun `your own avatar keeps the full profile`() {
        val step = avatarTapStep(ChatParticipant.TipUser(viewer, profile), viewer)
        assertIs<ChatStep.Profile>(step)
        assertEquals(ProfileOrigin.Chat, step.origin)
    }

    @Test
    fun `an unknown viewer still gets the tray rather than a profile`() {
        assertIs<ChatStep.GroupAvatarTray>(avatarTapStep(sam, null))
    }

    @Test
    fun `a Members row or grid keeps the member sheet`() {
        assertIs<ChatStep.MemberSheet>(memberTapStep(sam, ProfileOrigin.GroupMember, viewer))
        assertIs<ChatStep.MemberSheet>(memberTapStep(sam, ProfileOrigin.Chat, viewer))
    }

    @Test
    fun `a mention keeps the member sheet`() {
        val destination = MentionDestination.Profile(sam, ProfileOrigin.Mention)
        assertIs<ChatStep.MemberSheet>(mentionStep(destination, inGroup = true, viewerId = viewer))
    }

    @Test
    fun `both member surfaces read the roster`() {
        assertTrue(ChatStep.MemberSheet(sam, ProfileOrigin.Chat).readsMemberRoster())
        assertTrue(ChatStep.GroupAvatarTray(sam, ProfileOrigin.Chat).readsMemberRoster())
        assertFalse(ChatStep.Profile(sam, ProfileOrigin.Chat).readsMemberRoster())
    }

    // -- the Message capsule --

    @Test
    fun `an existing DM or a fee to pay is Message`() {
        assertEquals(TrayMessage.Enabled, trayMessage(ProfilePinnedAction.OpenChat))
        assertEquals(TrayMessage.Enabled, trayMessage(ProfilePinnedAction.StartChatting(Fiat(1.0))))
    }

    @Test
    fun `a blocked member has no Message`() {
        assertEquals(TrayMessage.Hidden, trayMessage(ProfilePinnedAction.Unblock))
    }

    @Test
    fun `Message waits while the resolver has no action or the DM is opening`() {
        assertEquals(TrayMessage.Disabled, trayMessage(null))
        assertEquals(TrayMessage.Disabled, trayMessage(ProfilePinnedAction.OpeningChat))
    }

    // -- the ⋯ menu --

    @Test
    fun `a regular member gets Report alone`() {
        assertEquals(listOf(TrayMenuRow.Report), trayMenuRows(MemberActions.None))
    }

    @Test
    fun `a host gets Restrict and Remove in place of Report`() {
        assertEquals(
            listOf(TrayMenuRow.Restrict, TrayMenuRow.Remove),
            trayMenuRows(MemberActions(restrict = true, remove = true)),
        )
    }

    @Test
    fun `a host on a restricted member gets Lift in place of Restrict`() {
        assertEquals(
            listOf(TrayMenuRow.Lift, TrayMenuRow.Remove),
            trayMenuRows(MemberActions(lift = true, remove = true, showsRestriction = true)),
        )
    }

    @Test
    fun `a host holding one grant gets only that row`() {
        assertEquals(listOf(TrayMenuRow.Remove), trayMenuRows(MemberActions(remove = true)))
        assertEquals(listOf(TrayMenuRow.Restrict), trayMenuRows(MemberActions(restrict = true)))
    }

    // -- the rendered tray --

    private class Taps {
        var message = 0
        var report = 0
        var restrict = 0
        var lift = 0
        var remove = 0
    }

    private fun render(
        actions: MemberActions = MemberActions.None,
        message: TrayMessage = TrayMessage.Enabled,
        taps: Taps = Taps(),
    ): Taps {
        composeRule.setContent {
            ScreenshotTheme(true) {
                GroupAvatarTrayContent(
                    profile = profile,
                    name = "Sam",
                    handle = "@sam",
                    groupTitle = "Book Club",
                    actions = actions,
                    silence = null,
                    now = now,
                    message = message,
                    onMessage = { taps.message++ },
                    onReport = { taps.report++ },
                    onRestrict = { taps.restrict++ },
                    onLift = { taps.lift++ },
                    onRemove = { taps.remove++ },
                    onDismiss = {},
                )
            }
        }
        return taps
    }

    @Test
    fun `Message is the only capsule`() {
        val taps = render()
        composeRule.onNodeWithTag("tray_message").performClick()
        assertEquals(1, taps.message)
        composeRule.onNodeWithTag("tray_view_profile").assertDoesNotExist()
        composeRule.onNodeWithText("View Profile").assertDoesNotExist()
    }

    @Test
    fun `a disabled Message does not fire`() {
        val taps = render(message = TrayMessage.Disabled)
        composeRule.onNodeWithTag("tray_message").assertIsNotEnabled().performClick()
        assertEquals(0, taps.message)
    }

    @Test
    fun `a blocked member's tray has no capsule at all`() {
        render(message = TrayMessage.Hidden)
        composeRule.onNodeWithTag("tray_message").assertDoesNotExist()
        composeRule.onNodeWithTag("tray_view_profile").assertDoesNotExist()
        composeRule.onNodeWithText("View Profile").assertDoesNotExist()
    }

    private fun assertNoViewProfile() {
        composeRule.onNodeWithTag("tray_view_profile").assertDoesNotExist()
        composeRule.onNodeWithText("View Profile").assertDoesNotExist()
    }

    @Test
    fun `a member's tray, menu open, has no View Profile`() {
        render()
        composeRule.onNodeWithTag("tray_more").performClick()
        assertNoViewProfile()
    }

    @Test
    fun `a host's tray, menu open, has no View Profile`() {
        render(MemberActions(restrict = true, remove = true))
        composeRule.onNodeWithTag("tray_more").performClick()
        assertNoViewProfile()
    }

    @Test
    fun `a host's tray on a restricted member, menu open, has no View Profile`() {
        render(MemberActions(lift = true, remove = true, showsRestriction = true))
        composeRule.onNodeWithTag("tray_more").performClick()
        assertNoViewProfile()
    }

    // -- a tap before the tray receives a revoked grant --

    @Test
    fun `a row is allowed only while the live grants still hold it`() {
        val host = MemberActions(restrict = true, remove = true)
        assertTrue(hostRowAllowed(TrayMenuRow.Restrict, host))
        assertTrue(hostRowAllowed(TrayMenuRow.Remove, host))
        assertFalse(hostRowAllowed(TrayMenuRow.Lift, host))
        assertTrue(hostRowAllowed(TrayMenuRow.Lift, MemberActions(lift = true)))
        assertFalse(hostRowAllowed(TrayMenuRow.Restrict, MemberActions.None))
        assertFalse(hostRowAllowed(TrayMenuRow.Remove, MemberActions.None))
        assertFalse(hostRowAllowed(TrayMenuRow.Lift, MemberActions.None))
        assertTrue(hostRowAllowed(TrayMenuRow.Report, MemberActions.None))
    }

    @Test
    fun `a row is refused while the roster check is not confirmed`() {
        val pending = MemberActions(restrict = true, remove = true, check = MembershipCheck.Pending)
        assertFalse(hostRowAllowed(TrayMenuRow.Restrict, pending))
        assertFalse(hostRowAllowed(TrayMenuRow.Remove, pending))
    }

    /**
     * The chat drops the viewer's grants after the tray drew its host rows and before the tray
     * recomposes: the rows are still on screen, so the tap lands. The gate reads [live], which is
     * plain state here, so nothing recomposes between the revocation and the tap.
     */
    @Test
    fun `a host row tapped before the tray sees the revocation does nothing`() {
        var live = MemberActions(restrict = true, remove = true)
        val performed = Taps()
        composeRule.setContent {
            ScreenshotTheme(true) {
                GroupAvatarTrayContent(
                    profile = profile,
                    name = "Sam",
                    handle = "@sam",
                    groupTitle = "Book Club",
                    actions = MemberActions(restrict = true, remove = true),
                    silence = null,
                    now = now,
                    message = TrayMessage.Enabled,
                    onMessage = {},
                    onReport = { performed.report++ },
                    onRestrict = { if (hostRowAllowed(TrayMenuRow.Restrict, live)) performed.restrict++ },
                    onLift = { if (hostRowAllowed(TrayMenuRow.Lift, live)) performed.lift++ },
                    onRemove = { if (hostRowAllowed(TrayMenuRow.Remove, live)) performed.remove++ },
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithTag("tray_more").performClick()
        live = MemberActions.None // the chat's grants are gone; the tray has not recomposed
        composeRule.onNodeWithTag("tray_menu_restrict").performClick()
        assertEquals(0, performed.restrict)

        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.onNodeWithTag("tray_menu_remove").performClick()
        assertEquals(0, performed.remove)
    }

    @Test
    fun `the tray's host handlers read the live grants at tap time`() {
        val tray = source("internal/screens/profile/GroupAvatarTray.kt")
        for (row in listOf("Restrict", "Lift", "Remove")) {
            assertTrue(
                "hostRowAllowed(TrayMenuRow.$row, liveActions())" in tray,
                "$row must be gated on liveActions()",
            )
        }
        assertTrue("moderation.rosters.value" in tray)
        assertTrue("chatViewModel.stateFlow.value" in tray)
    }

    @Test
    fun `the tray source has no profile route of its own`() {
        val tray = source("internal/screens/profile/GroupAvatarTray.kt")
        assertFalse("tray_view_profile" in tray)
        assertFalse("action_viewProfile" in tray)
        // The only ChatStep.Profile left is the viewer's own avatar (D5).
        assertEquals(1, Regex("ChatStep\\.Profile\\(").findAll(tray).count())
    }

    @Test
    fun `Report is behind the more button`() {
        val taps = render()
        composeRule.onNodeWithTag("tray_menu_report").assertDoesNotExist()
        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.onNodeWithTag("tray_menu_report").performClick()
        assertEquals(1, taps.report)
    }

    @Test
    fun `a host's rows are in the menu and tappable once the roster confirms`() {
        val taps = render(MemberActions(restrict = true, remove = true))
        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.onNodeWithTag("tray_menu_report").assertDoesNotExist()
        composeRule.onNodeWithTag("tray_menu_restrict").performClick()
        assertEquals(1, taps.restrict)
    }

    @Test
    fun `a host's rows stay disabled until the membership check confirms`() {
        val taps = render(MemberActions(restrict = true, remove = true, check = MembershipCheck.Pending))
        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.onNodeWithTag("tray_menu_remove").assertIsNotEnabled().performClick()
        composeRule.onNodeWithTag("tray_menu_restrict").assertIsNotEnabled()
        assertEquals(0, taps.remove)
        assertEquals(0, taps.restrict)
    }

    // -- the hooks that tie the tray to the transcript --
    // Each of these fails if the line it names is deleted or reverted.

    private fun source(path: String) =
        File("src/main/kotlin/com/flipcash/app/messenger/$path").readText()

    @Test
    fun `the transcript avatar tap goes through avatarTapStep`() {
        val messenger = source("internal/screens/MessengerScreen.kt")
        assertTrue("avatarTapStep(it, userManager?.accountId)" in messenger)
        // Mentions and the Members list still go through the member sheet's routing.
        assertTrue("mentionStep(" in messenger)
    }

    @Test
    fun `the tray step is registered in the chat flow`() {
        assertTrue(
            "annotatedEntry<ChatStep.GroupAvatarTray>" in source("ChatFlowScreen.kt"),
        )
    }

    @Test
    fun `the tray's Message goes through the profile view model's pinned action`() {
        val tray = source("internal/screens/profile/GroupAvatarTray.kt")
        assertTrue("ChatProfileViewModel.Event.PinnedActionTapped" in tray)
        assertTrue("ChatProfileViewModel.Event.ConfirmStartChatting" in tray)
        assertTrue("ChatProfileViewModel.Event.OpenChat ->" in tray)
        assertTrue("BackHandler(enabled = profileState.paymentInProgress)" in tray)
    }

    @Test
    fun `the roster prefetch covers the tray`() {
        assertTrue("step.readsMemberRoster()" in source("internal/screens/profile/MemberSheetScreen.kt"))
    }
}
