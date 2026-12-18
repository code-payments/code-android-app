package com.flipcash.app.messenger.internal.screens.profile

import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * View Profile's origin is judged where the profile is pushed, not where the tray opened. A DM's
 * counterpart can hydrate while the tray is open or between the tap and the dismissal, and a profile
 * pushed with [ProfileOrigin.Mention] for the DM's own person has no chat underneath it.
 */
class TrayOriginAtPushTest {
    private val member: ID = listOf(3)
    private val other: ID = listOf(4)
    private val dm = ChatId(ByteArray(32) { 6 })
    private val otherChat = ChatId(ByteArray(32) { 7 })
    private val sam = ChatParticipant.TipUser(member, UserProfile.Empty.copy(displayName = "Sam", userId = member))
    private val viewer: ID = listOf(10)

    @Test
    fun `a Chat origin stays Chat`() {
        assertEquals(
            ProfileOrigin.Chat,
            trayProfileOrigin(ProfileOrigin.Chat, member, counterpart = null, currentChatId = null, heldDm = TrayDm.None),
        )
    }

    @Test
    fun `a counterpart that is the tapped member makes the profile the chat's own`() {
        assertEquals(
            ProfileOrigin.Chat,
            trayProfileOrigin(ProfileOrigin.Mention, member, counterpart = member, currentChatId = dm, heldDm = TrayDm.None),
        )
    }

    @Test
    fun `the current chat being the held DM makes the profile the chat's own`() {
        assertEquals(
            ProfileOrigin.Chat,
            trayProfileOrigin(ProfileOrigin.Mention, member, counterpart = null, currentChatId = dm, heldDm = TrayDm.Exists(dm)),
        )
    }

    @Test
    fun `another member or another chat keeps the captured origin`() {
        assertEquals(
            ProfileOrigin.Mention,
            trayProfileOrigin(ProfileOrigin.Mention, member, counterpart = other, currentChatId = dm, heldDm = TrayDm.None),
        )
        assertEquals(
            ProfileOrigin.Mention,
            trayProfileOrigin(ProfileOrigin.Mention, member, counterpart = null, currentChatId = otherChat, heldDm = TrayDm.Exists(dm)),
        )
        assertEquals(
            ProfileOrigin.Mention,
            trayProfileOrigin(ProfileOrigin.Mention, member, counterpart = null, currentChatId = null, heldDm = TrayDm.Unknown),
        )
    }

    /** The screen's route lambda: origin judged from the live counterpart each time it runs. */
    private fun run(counterpart: () -> ID?, tap: () -> Unit = {}): List<NavKey> {
        val pushed = mutableListOf<NavKey>()
        var afterDismiss: (() -> Unit)? = null
        runTrayCta(
            held = false,
            tapped = TrayCta.ViewProfile,
            live = { TrayCta.ViewProfile },
            presentedTo = viewer,
            viewer = { viewer },
            route = {
                val origin = trayProfileOrigin(ProfileOrigin.Mention, member, counterpart(), dm, TrayDm.None)
                trayCtaRoute(it, sam, origin, "Sam")
            },
            afterDismiss = { afterDismiss = it },
            push = { pushed += it },
        )
        tap()
        afterDismiss!!.invoke()
        return pushed
    }

    @Test
    fun `a counterpart that hydrated while the tray was open pushes the chat's own profile`() {
        // Known before the tap: the tray opened as a mention, the chat has since learned who it is.
        assertEquals(
            listOf<NavKey>(ChatStep.Profile(contact = sam, origin = ProfileOrigin.Chat)),
            run(counterpart = { member }),
        )
    }

    @Test
    fun `a counterpart that hydrates between the tap and the dismissal pushes the chat's own profile`() {
        var counterpart: ID? = null
        // Unknown at the tap; the sheet then dismisses and the chat hydrates before the push.
        assertEquals(
            listOf<NavKey>(ChatStep.Profile(contact = sam, origin = ProfileOrigin.Chat)),
            run(counterpart = { counterpart }, tap = { counterpart = member }),
        )
    }

    @Test
    fun `a counterpart that never hydrates pushes the mention profile`() {
        assertEquals(
            listOf<NavKey>(ChatStep.Profile(contact = sam, origin = ProfileOrigin.Mention)),
            run(counterpart = { null }),
        )
    }

    @Test
    fun `the screen judges the origin in the push and not from the one captured at open`() {
        val source = File("src/main/kotlin/com/flipcash/app/messenger/internal/screens/profile/GroupAvatarTray.kt").readText()
        assertTrue("trayProfileOrigin(" in source.substringAfter("route = {"))
        assertTrue("trayCtaRoute(it, participant, origin, name)" !in source)
    }
}
