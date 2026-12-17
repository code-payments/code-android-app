package com.flipcash.app.messenger.internal.screens.profile

import android.os.Parcel
import android.os.Parcelable
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.contacts.DeviceContact
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.MentionDestination
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.getcode.navigation.flow.migrateRestoredStack
import com.getcode.opencode.model.core.ID
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.io.File

/**
 * Review corrections to the group tray: a tapped name in a system line, a saved back stack from the
 * build that still had the member sheet, and a mention read before the DM had its counterpart.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SystemNameAndMigrationTest {

    private val viewer: ID = listOf(1)
    private val member: ID = listOf(3)
    private val other: ID = listOf(4)
    private val sam = ChatParticipant.TipUser(member, UserProfile.Empty.copy(displayName = "Sam", username = "sam", userId = member))
    private val group = ChatSubject.Group(
        chatId = ChatId(ByteArray(32) { 5 }), groupTitle = "Test", picture = null, memberCount = 3, rules = null,
        isMember = true,
    )

    // -- a name in a system line (finding 1) --

    @Test
    fun `a system line's name opens the tray for that person with the chat origin`() {
        val step = systemUserStep(group, sam, member, viewer)
        assertIs<ChatStep.GroupAvatarTray>(step)
        assertEquals(sam, step.contact)
        assertEquals(ProfileOrigin.Chat, step.origin)
    }

    @Test
    fun `the viewer's own name in a system line keeps their own card`() {
        assertNull(systemUserStep(group, sam, member, viewerId = member))
    }

    @Test
    fun `a name the transcript has not resolved falls back rather than doing nothing`() {
        assertNull(systemUserStep(group, null, member, viewer))
        assertNull(systemUserStep(group, sam, other, viewer))
    }

    @Test
    fun `a name in a chat that is not a group keeps the standalone profile`() {
        assertNull(systemUserStep(ChatSubject.TipUser(sam), sam, member, viewer))
        assertNull(systemUserStep(null, sam, member, viewer))
    }

    // -- a saved member sheet (finding 2) --

    private fun roundTrip(step: Parcelable): Parcelable? {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeParcelable(step, 0)
            parcel.setDataPosition(0)
            parcel.readParcelable(ChatStep::class.java.classLoader)
        } finally {
            parcel.recycle()
        }
    }

    @Test
    fun `a member sheet saved by the old build still decodes`() {
        val saved = ChatStep.MemberSheet(contact = sam, origin = ProfileOrigin.Chat)
        assertEquals(saved, roundTrip(saved))
    }

    @Test
    fun `a decoded member sheet restores as the tray with the same person and origin`() {
        val decoded = roundTrip(ChatStep.MemberSheet(contact = sam, origin = ProfileOrigin.Mention)) as NavKey
        val restored = migrateRestoredStack(listOf(decoded)).single()
        assertEquals(ChatStep.GroupAvatarTray(contact = sam, origin = ProfileOrigin.Mention), restored)
    }

    @Test
    fun `restoring keeps the other steps in order and swaps the sheet in place`() {
        val before = ChatStep.Profile(contact = sam, origin = ProfileOrigin.Chat)
        val after = ChatStep.GroupAvatarTray(contact = sam, origin = ProfileOrigin.Chat)
        val restored = migrateRestoredStack(
            listOf(before, ChatStep.MemberSheet(sam, ProfileOrigin.Chat), after)
        )
        assertEquals(listOf<NavKey>(before, ChatStep.GroupAvatarTray(sam, ProfileOrigin.Chat), after), restored)
    }

    @Test
    fun `a member sheet for someone who is not a person is dropped rather than shown`() {
        val contact = ChatParticipant.Contact(DeviceContact(e164 = "+15555550100", displayName = "Nobody", photoUri = null))
        val restored = migrateRestoredStack(listOf(ChatStep.MemberSheet(contact, ProfileOrigin.Chat)))
        assertEquals(emptyList(), restored)
    }

    // -- a mention read before the DM hydrated (finding 3) --

    private val cachedMention = MentionDestination.Profile(participant = sam, origin = ProfileOrigin.Mention)

    @Test
    fun `a cached mention of the DM's own counterpart takes the chat origin at dispatch`() {
        val step = mentionStep(cachedMention, inGroup = false, viewerId = viewer, counterpart = member)
        assertIs<ChatStep.GroupAvatarTray>(step)
        assertEquals(ProfileOrigin.Chat, step.origin)
    }

    @Test
    fun `a mention of someone else in a DM keeps the mention origin`() {
        val step = mentionStep(cachedMention, inGroup = false, viewerId = viewer, counterpart = other)
        assertIs<ChatStep.GroupAvatarTray>(step)
        assertEquals(ProfileOrigin.Mention, step.origin)
    }

    @Test
    fun `a mention before the DM has a counterpart keeps the lookup's origin`() {
        val step = mentionStep(cachedMention, inGroup = false, viewerId = viewer, counterpart = null)
        assertIs<ChatStep.GroupAvatarTray>(step)
        assertEquals(ProfileOrigin.Mention, step.origin)
    }

    @Test
    fun `a mention in a group takes the chat origin whatever the cache held`() {
        val step = mentionStep(cachedMention, inGroup = true, viewerId = viewer, counterpart = null)
        assertIs<ChatStep.GroupAvatarTray>(step)
        assertEquals(ProfileOrigin.Chat, step.origin)
    }

    private fun source(path: String) = File("src/main/kotlin/com/flipcash/app/messenger/$path").readText()

    @Test
    fun `the pending DM composer hands its roster proof and the viewer to the start`() {
        val vm = source("internal/request/PendingDmViewModel.kt")
        assertTrue("ConfirmedRosterProof(groupRosters)" in vm)
        assertTrue("start.start(starter, proof, userManager.accountId)" in vm)
    }

    @Test
    fun `a tapped system name goes through the tray step and a mention reads the live counterpart`() {
        val screen = source("internal/screens/MessengerScreen.kt")
        assertTrue("systemUserStep(" in screen)
        assertTrue("counterpart = (live.participant as? ChatParticipant.TipUser)?.userId" in screen)
    }
}
