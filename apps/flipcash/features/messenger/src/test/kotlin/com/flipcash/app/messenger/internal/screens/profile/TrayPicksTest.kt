package com.flipcash.app.messenger.internal.screens.profile

import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.MemberActions
import com.flipcash.app.messenger.internal.MembershipCheck
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the tray does with a second pick, a host row whose grant went away, and where a transcript
 * avatar leads. The navigator holds one after-dismiss hook ([FakeSheet]); the scene runs it when the
 * sheet has gone. Before the gate, a pick made while another was held replaced the held one, and the
 * scene then ran the newer hook (or the older one's action was lost).
 */
class TrayPicksTest {
    private val viewer: ID = listOf(1)
    private val other: ID = listOf(2)
    private val member: ID = listOf(3)
    private val group = ChatId(ByteArray(32) { 5 })
    private val otherGroup = ChatId(ByteArray(32) { 8 })
    private val dm = ChatId(ByteArray(32) { 6 })
    private val profile = UserProfile.Empty.copy(displayName = "Sam", username = "sam", userId = member)
    private val sam = ChatParticipant.TipUser(member, profile)

    /** The navigator's single slot, replaced by each pick and run once when the sheet is gone. */
    private class FakeSheet {
        var hook: (() -> Unit)? = null
        var replaced = 0
        fun set(h: () -> Unit) {
            if (hook != null) replaced++
            hook = h
        }
        fun gone() = hook?.invoke()
    }

    private class Effects {
        val pushed = mutableListOf<Any>()
        var restricted = 0
        var removed = 0
        var lifted = 0
    }

    private val host = MemberActions(restrict = true, lift = true, remove = true)

    private fun capsule(sheet: FakeSheet, fx: Effects, gate: TrayPickGate) = gate.take {
        runTrayCta(
            held = false,
            tapped = TrayCta.OpenDm(dm),
            live = { TrayCta.OpenDm(dm) },
            presentedTo = viewer,
            viewer = { viewer },
            route = { trayCtaRoute(it, sam, com.flipcash.app.core.chat.ProfileOrigin.Chat, "Sam") },
            afterDismiss = sheet::set,
            push = { fx.pushed += it },
        )
    }

    private fun report(sheet: FakeSheet, fx: Effects, gate: TrayPickGate) = gate.take {
        runReport(member, presentedTo = viewer, viewer = { viewer }, afterDismiss = sheet::set, push = { fx.pushed += it })
    }

    private fun hostRow(
        row: TrayMenuRow,
        sheet: FakeSheet,
        fx: Effects,
        gate: TrayPickGate,
        who: () -> ID? = { viewer },
        presentedTo: ID? = viewer,
        current: () -> ChatId? = { group },
        live: () -> MemberActions = { host },
    ) = gate.take {
        val dispatch: (() -> Unit) -> Unit =
            if (row == TrayMenuRow.Lift) { act -> act(); sheet.gone() } else { h -> sheet.set(h) }
        runHostRow(
            row = row,
            group = group,
            presentedTo = presentedTo,
            viewer = who,
            currentGroup = current,
            live = live,
            dispatch = dispatch,
            act = {
                when (row) {
                    TrayMenuRow.Restrict -> fx.restricted++
                    TrayMenuRow.Remove -> fx.removed++
                    TrayMenuRow.Lift -> fx.lifted++
                    TrayMenuRow.Report -> Unit
                }
            },
        )
    }

    // -- one pick for every pick --

    @Test
    fun `a capsule tap then a menu pick keeps the capsule's follow-up`() {
        val sheet = FakeSheet(); val fx = Effects(); val gate = TrayPickGate()
        capsule(sheet, fx, gate)
        report(sheet, fx, gate)
        hostRow(TrayMenuRow.Remove, sheet, fx, gate)
        sheet.gone()
        assertEquals(0, sheet.replaced)
        assertEquals(1, fx.pushed.size)
        assertIs<AppRoute.Messaging.Chat>(fx.pushed.single())
        assertEquals(0, fx.removed)
    }

    @Test
    fun `a menu pick then a capsule tap keeps the menu pick's follow-up`() {
        val sheet = FakeSheet(); val fx = Effects(); val gate = TrayPickGate()
        report(sheet, fx, gate)
        capsule(sheet, fx, gate)
        sheet.gone()
        assertEquals(0, sheet.replaced)
        assertEquals(listOf<Any>(trayReportRoute(member)), fx.pushed)
    }

    @Test
    fun `Remove then Restrict runs only Remove`() {
        val sheet = FakeSheet(); val fx = Effects(); val gate = TrayPickGate()
        hostRow(TrayMenuRow.Remove, sheet, fx, gate)
        hostRow(TrayMenuRow.Restrict, sheet, fx, gate)
        sheet.gone()
        assertEquals(0, sheet.replaced)
        assertEquals(1, fx.removed)
        assertEquals(0, fx.restricted)
    }

    @Test
    fun `Lift takes the gate so no later pick follows it`() {
        val sheet = FakeSheet(); val fx = Effects(); val gate = TrayPickGate()
        hostRow(TrayMenuRow.Lift, sheet, fx, gate)
        capsule(sheet, fx, gate)
        report(sheet, fx, gate)
        hostRow(TrayMenuRow.Remove, sheet, fx, gate)
        sheet.gone()
        assertEquals(1, fx.lifted)
        assertEquals(emptyList<Any>(), fx.pushed)
        assertEquals(0, fx.removed)
        assertNull(sheet.hook)
    }

    @Test
    fun `a capsule tap then Lift does not lift`() {
        val sheet = FakeSheet(); val fx = Effects(); val gate = TrayPickGate()
        capsule(sheet, fx, gate)
        hostRow(TrayMenuRow.Lift, sheet, fx, gate)
        sheet.gone()
        assertEquals(0, fx.lifted)
        assertEquals(1, fx.pushed.size)
    }

    @Test
    fun `a pick that did nothing leaves the gate open`() {
        val sheet = FakeSheet(); val fx = Effects(); val gate = TrayPickGate()
        hostRow(TrayMenuRow.Remove, sheet, fx, gate, live = { MemberActions.None })
        assertNull(sheet.hook)
        report(sheet, fx, gate)
        sheet.gone()
        assertEquals(listOf<Any>(trayReportRoute(member)), fx.pushed)
    }

    // -- host rows revalidated on live state --

    @Test
    fun `a host row acts when everything still holds`() {
        for (row in listOf(TrayMenuRow.Restrict, TrayMenuRow.Remove, TrayMenuRow.Lift)) {
            val sheet = FakeSheet(); val fx = Effects()
            hostRow(row, sheet, fx, TrayPickGate())
            sheet.gone()
            assertEquals(1, fx.restricted + fx.removed + fx.lifted, "$row")
        }
    }

    @Test
    fun `a grant revoked between the pick and the dismissal stops the row`() {
        for (row in listOf(TrayMenuRow.Restrict, TrayMenuRow.Remove)) {
            val sheet = FakeSheet(); val fx = Effects()
            var live = host
            hostRow(row, sheet, fx, TrayPickGate(), live = { live })
            assertTrue(sheet.hook != null, "$row picked while allowed")
            live = MemberActions.None
            sheet.gone()
            assertEquals(0, fx.restricted + fx.removed, "$row")
        }
    }

    @Test
    fun `a roster that stops confirming between the pick and the dismissal stops the row`() {
        val sheet = FakeSheet(); val fx = Effects()
        var live = host
        hostRow(TrayMenuRow.Remove, sheet, fx, TrayPickGate(), live = { live })
        live = host.copy(check = MembershipCheck.Pending)
        sheet.gone()
        assertEquals(0, fx.removed)
    }

    @Test
    fun `another group opening between the pick and the dismissal stops the row`() {
        val sheet = FakeSheet(); val fx = Effects()
        var current: ChatId? = group
        hostRow(TrayMenuRow.Restrict, sheet, fx, TrayPickGate(), current = { current })
        current = otherGroup
        sheet.gone()
        assertEquals(0, fx.restricted)
    }

    @Test
    fun `another account signing in between the pick and the dismissal stops the row`() {
        val sheet = FakeSheet(); val fx = Effects()
        var who: ID? = viewer
        hostRow(TrayMenuRow.Remove, sheet, fx, TrayPickGate(), who = { who })
        who = other
        sheet.gone()
        assertEquals(0, fx.removed)
        who = null
        sheet.gone()
        assertEquals(0, fx.removed)
    }

    @Test
    fun `a host row picked while signed out or against the wrong group is not taken`() {
        val sheet = FakeSheet(); val fx = Effects()
        assertFalse(runHostRow(TrayMenuRow.Remove, group, viewer, { null }, { group }, { host }, sheet::set) { fx.removed++ })
        assertFalse(runHostRow(TrayMenuRow.Remove, group, viewer, { viewer }, { otherGroup }, { host }, sheet::set) { fx.removed++ })
        assertNull(sheet.hook)
    }

    @Test
    fun `Report picked by one account does not open for another`() {
        var who: ID? = viewer
        val pushed = mutableListOf<NavKey>()
        var hook: (() -> Unit)? = null
        assertTrue(runReport(member, viewer, { who }, { hook = it }, { pushed += it }))
        who = other
        hook!!.invoke()
        assertEquals(emptyList<NavKey>(), pushed)
        assertFalse(runReport(member, viewer, { null }, { hook = it }, { pushed += it }))
    }

    // -- the tray belongs to the account it was presented to --

    @Test
    fun `a switch before the tap refuses Lift while the first account's rows are drawn`() {
        val sheet = FakeSheet(); val fx = Effects()
        // Presented to A; B is signed in by the time Lift is tapped, and B holds the grants too.
        hostRow(TrayMenuRow.Lift, sheet, fx, TrayPickGate(), who = { other }, live = { host })
        sheet.gone()
        assertEquals(0, fx.lifted)
        assertNull(sheet.hook)
    }

    @Test
    fun `a switch before the tap refuses Restrict, Remove, Report and the capsule`() {
        for (row in listOf(TrayMenuRow.Restrict, TrayMenuRow.Remove)) {
            val sheet = FakeSheet(); val fx = Effects()
            hostRow(row, sheet, fx, TrayPickGate(), who = { other })
            sheet.gone()
            assertEquals(0, fx.restricted + fx.removed, "$row")
        }
        val pushed = mutableListOf<Any>()
        var scheduled = false
        assertFalse(runReport(member, viewer, { other }, { scheduled = true }, { pushed += it }))
        assertFalse(
            runTrayCta(false, TrayCta.OpenDm(dm), { TrayCta.OpenDm(dm) }, viewer, { other },
                { trayCtaRoute(it, sam, com.flipcash.app.core.chat.ProfileOrigin.Chat, "Sam") },
                { scheduled = true }, { pushed += it }),
        )
        assertFalse(scheduled)
        assertEquals(emptyList<Any>(), pushed)
    }

    @Test
    fun `a refused pick leaves the gate open for the presented account`() {
        val sheet = FakeSheet(); val fx = Effects(); val gate = TrayPickGate()
        hostRow(TrayMenuRow.Lift, sheet, fx, gate, who = { other })
        hostRow(TrayMenuRow.Lift, sheet, fx, gate)
        assertEquals(1, fx.lifted)
    }

    @Test
    fun `a revocation after the tap stops Restrict and Remove at dispatch`() {
        for (row in listOf(TrayMenuRow.Restrict, TrayMenuRow.Remove)) {
            val sheet = FakeSheet(); val fx = Effects()
            var live = host
            hostRow(row, sheet, fx, TrayPickGate(), live = { live })
            live = host.copy(restrict = false, remove = false)
            sheet.gone()
            assertEquals(0, fx.restricted + fx.removed, "$row")
        }
    }

    @Test
    fun `a switch after the tap stops Restrict at dispatch`() {
        val sheet = FakeSheet(); val fx = Effects()
        var who: ID? = viewer
        hostRow(TrayMenuRow.Restrict, sheet, fx, TrayPickGate(), who = { who })
        who = other
        sheet.gone()
        assertEquals(0, fx.restricted)
    }

    @Test
    fun `the tray binds the account it was presented to for its lifetime`() {
        val tray = code(source("internal/screens/profile/GroupAvatarTray.kt"))
        assertTrue("val presentedTo = remember { userManager?.trayViewerId() }" in tray)
        assertEquals(5, Regex("presentedTo = presentedTo").findAll(tray).count())
    }

    // -- the tray starts no fee lookup (full profile initialises itself) --

    private fun source(path: String) =
        File("src/main/kotlin/com/flipcash/app/messenger/$path").readText()

    private fun code(text: String) =
        text.replace(Regex("(?s)/\\*.*?\\*/"), "").replace(Regex("(?m)//.*$"), "")

    @Test
    fun `the tray acquires no profile view model and dispatches no participant`() {
        val tray = code(source("internal/screens/profile/GroupAvatarTray.kt"))
        assertFalse("ChatProfileViewModel" in tray)
        assertFalse("OnParticipantSet" in tray)
        assertFalse("startChattingFee" in tray)
    }

    @Test
    fun `the full profile still initialises itself from its own entry`() {
        val flow = source("ChatFlowScreen.kt")
        assertTrue("ChatProfileViewModel.Event.OnParticipantSet(participant, origin = origin)" in flow)
    }

    // -- T18-19: the transcript avatar, through the routing seam --

    @Test
    fun `T18 a DM's avatar opens the full profile, not the tray`() {
        val step = transcriptAvatarStep(ChatSubject.TipUser(sam), sam, viewer)
        assertIs<ChatStep.Profile>(step)
        assertEquals(sam, step.contact)
    }

    @Test
    fun `T19 a sender the transcript did not resolve opens nothing`() {
        assertNull(transcriptAvatarStep(ChatSubject.TipUser(sam), null, viewer))
        assertNull(transcriptAvatarStep(null, null, viewer))
    }

    @Test
    fun `a group sender opens the tray and the viewer's own picture the profile`() {
        val groupSubject = ChatSubject.Group(
            chatId = group, groupTitle = "Book Club", picture = null, memberCount = 3, rules = null,
            isMember = true, creator = other, isPrivate = true,
        )
        assertIs<ChatStep.GroupAvatarTray>(transcriptAvatarStep(groupSubject, sam, viewer))
        val self = ChatParticipant.TipUser(viewer, profile.copy(userId = viewer))
        assertIs<ChatStep.Profile>(transcriptAvatarStep(groupSubject, self, viewer))
        assertNull(transcriptAvatarStep(groupSubject, null, viewer))
    }
}
