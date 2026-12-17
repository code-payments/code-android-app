package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsEnabled
import androidx.navigation3.runtime.NavKey
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ReportSubject
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.messenger.internal.MemberActions
import com.flipcash.app.messenger.internal.MembershipCheck
import com.flipcash.app.messenger.internal.memberActions
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.app.messenger.internal.ScreenshotTheme
import com.flipcash.app.messenger.internal.MentionDestination
import com.flipcash.services.models.UserProfile
import com.getcode.opencode.model.core.ID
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
import kotlin.test.assertNull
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

    // -- the capsule (T1, T2, T9, T13, T21-T24) --

    private val chatId = ChatId(ByteArray(32) { 5 })
    private val dmId = ChatId(ByteArray(32) { 6 })
    private val rosterBoth = listOf(chatMember(viewer), chatMember(member))

    private fun chatMember(id: ID) = ChatMember(id, UserProfile.Empty.copy(userId = id), emptyList())

    private fun inputs(
        lookup: TrayMemberLookup? = null,
        blocked: Boolean = false,
        dm: ChatId? = null,
        private: Boolean = true,
        viewerIsMember: Boolean = true,
        roster: List<ChatMember>? = rosterBoth,
        failed: Boolean = false,
        groupChatId: ChatId? = chatId,
        viewerId: ID? = viewer,
    ) = TrayCtaInputs(
        viewerId = viewerId,
        memberId = member,
        lookup = lookup ?: TrayMemberLookup(
            memberId = member,
            blocked = blocked,
            dm = if (dm != null) TrayDm.Exists(dm) else TrayDm.None,
            viewerId = viewerId,
        ),
        groupChatId = groupChatId,
        isPrivate = private,
        viewerIsMember = viewerIsMember,
        roster = roster,
        rosterFailed = failed,
    )

    @Test
    fun `T1 an existing DM is Message, in a public or a private group`() {
        assertEquals(TrayCta.OpenDm(dmId), resolveTrayCta(inputs(dm = dmId, private = false, roster = null)))
        assertEquals(TrayCta.OpenDm(dmId), resolveTrayCta(inputs(dm = dmId)))
        assertTrue(resolveTrayCta(inputs(dm = dmId)).isMessage)
    }

    @Test
    fun `T2 no DM in a public group is View Profile`() {
        val cta = resolveTrayCta(inputs(private = false, roster = null))
        assertEquals(TrayCta.ViewProfile, cta)
        assertFalse(cta.isMessage)
    }

    @Test
    fun `T9 a viewer who left the group has Message only with a DM`() {
        assertEquals(TrayCta.OpenDm(dmId), resolveTrayCta(inputs(dm = dmId, viewerIsMember = false)))
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(viewerIsMember = false)))
    }

    @Test
    fun `T13 a blocked member is View Profile, with or without a DM, in any group`() {
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(blocked = true)))
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(blocked = true, dm = dmId)))
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(blocked = true, dm = dmId, private = false, roster = null)))
    }

    @Test
    fun `T21 and T24 a confirmed private group with no DM is Message through the composer`() {
        assertEquals(TrayCta.StartDm(chatId), resolveTrayCta(inputs()))
    }

    @Test
    fun `T22 and T23 an unconfirmed private group is View Profile`() {
        // roster pending
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(roster = null)))
        // check failed
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(roster = null, failed = true)))
        // the member is not on the roster
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(roster = listOf(chatMember(viewer)))))
        // the viewer is not on the roster
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(roster = listOf(chatMember(member)))))
        // an empty roster
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(roster = emptyList())))
    }

    @Test
    fun `a private group needs the viewer's own membership and the group's id`() {
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(viewerIsMember = false)))
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(groupChatId = null)))
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(viewerId = null)))
    }

    @Test
    fun `a public group never reaches the composer even when its roster holds both`() {
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(private = false)))
    }

    @Test
    fun `an unknown block answer is View Profile, whatever else is known`() {
        val unknownBlock = TrayMemberLookup(member, blocked = null, dm = TrayDm.Exists(dmId), viewerId = viewer)
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(lookup = unknownBlock)))
        assertEquals(
            TrayCta.ViewProfile,
            resolveTrayCta(inputs(lookup = unknownBlock.copy(dm = TrayDm.None))),
        )
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(lookup = TrayMemberLookup.unknown(member))))
    }

    @Test
    fun `an unknown DM answer is View Profile, not the composer or an open DM`() {
        // Not blocked, but whether a DM exists is not read yet: the composer would be wrong if one does.
        val unknownDm = TrayMemberLookup(member, blocked = false, dm = TrayDm.Unknown, viewerId = viewer)
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(lookup = unknownDm)))
    }

    @Test
    fun `answers read for another member are never this member's`() {
        val other: ID = listOf(4)
        val theirs = TrayMemberLookup(other, blocked = false, dm = TrayDm.Exists(dmId), viewerId = viewer)
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(lookup = theirs)))
        assertEquals(
            TrayCta.ViewProfile,
            resolveTrayCta(inputs(lookup = theirs.copy(dm = TrayDm.None))),
        )
    }

    @Test
    fun `T27 a block that lands after the first draw turns Message into View Profile`() {
        // Drawn as the composer, then the block arrives.
        assertEquals(TrayCta.StartDm(chatId), resolveTrayCta(inputs(blocked = false)))
        assertEquals(TrayCta.ViewProfile, resolveTrayCta(inputs(blocked = true)))
    }

    @Test
    fun `T28 a DM that lands after the first draw turns the composer into that DM`() {
        assertEquals(TrayCta.StartDm(chatId), resolveTrayCta(inputs()))
        assertEquals(TrayCta.OpenDm(dmId), resolveTrayCta(inputs(dm = dmId)))
    }

    // -- the routes (D2) --

    @Test
    fun `Message with a DM opens that chat by id and View Profile pushes the profile`() {
        assertEquals(
            AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(dmId)),
            trayCtaRoute(TrayCta.OpenDm(dmId), sam, ProfileOrigin.Chat, "Sam"),
        )
        assertEquals(
            ChatStep.Profile(contact = sam, origin = ProfileOrigin.Chat),
            trayCtaRoute(TrayCta.ViewProfile, sam, ProfileOrigin.Chat, "Sam"),
        )
    }

    @Test
    fun `Message in a private group opens the empty pending composer with the group as proof`() {
        val route = trayCtaRoute(TrayCta.StartDm(chatId), sam, ProfileOrigin.Chat, "Sam")
        assertEquals(
            AppRoute.Messaging.PendingDm(recipient = member, recipientName = "Sam", rosterProof = chatId, draft = ""),
            route,
        )
    }

    // -- the capsule runs after the tray has gone, on the state at the tap (D7, T25, T26) --

    private fun run(
        tapped: TrayCta,
        live: () -> TrayCta,
        held: Boolean = false,
        pushed: MutableList<NavKey> = mutableListOf(),
    ): Triple<Boolean, MutableList<NavKey>, (() -> Unit)?> {
        var afterDismiss: (() -> Unit)? = null
        val heldNow = runTrayCta(
            held = held,
            tapped = tapped,
            live = live,
            presentedTo = viewer,
            viewer = { viewer },
            route = { trayCtaRoute(it, sam, ProfileOrigin.Chat, "Sam") },
            afterDismiss = { afterDismiss = it },
            push = { pushed += it },
        )
        return Triple(heldNow, pushed, afterDismiss)
    }

    @Test
    fun `a tap pushes the live route only after the dismissal`() {
        val (held, pushed, afterDismiss) = run(tapped = TrayCta.ViewProfile, live = { TrayCta.ViewProfile })
        assertTrue(held)
        assertEquals(emptyList<NavKey>(), pushed)
        afterDismiss!!.invoke()
        assertEquals(listOf<NavKey>(ChatStep.Profile(contact = sam, origin = ProfileOrigin.Chat)), pushed)
    }

    @Test
    fun `T25 a Message that is no longer Message opens nothing`() {
        // blocked by the tap
        val blocked = run(tapped = TrayCta.OpenDm(dmId), live = { TrayCta.ViewProfile })
        assertFalse(blocked.first)
        assertNull(blocked.third)
        assertEquals(emptyList<NavKey>(), blocked.second)
        // no DM, and membership no longer confirmed
        val lost = run(tapped = TrayCta.StartDm(chatId), live = { TrayCta.ViewProfile })
        assertFalse(lost.first)
        assertNull(lost.third)
    }

    @Test
    fun `a View Profile that has become Message opens nothing, and the new label is drawn`() {
        val result = run(tapped = TrayCta.ViewProfile, live = { TrayCta.OpenDm(dmId) })
        assertFalse(result.first)
        assertNull(result.third)
    }

    @Test
    fun `a Message tap runs the live Message route, not the stale one`() {
        // The label held, the target changed from the DM that existed to the composer.
        val (held, pushed, afterDismiss) = run(tapped = TrayCta.OpenDm(dmId), live = { TrayCta.StartDm(chatId) })
        assertTrue(held)
        afterDismiss!!.invoke()
        assertEquals(
            listOf<NavKey>(AppRoute.Messaging.PendingDm(member, "Sam", chatId, "")),
            pushed,
        )
    }

    @Test
    fun `T29 a block that lands between the tap and the dismissal opens nothing`() {
        var blocked = false
        val live = { if (blocked) TrayCta.ViewProfile else TrayCta.StartDm(chatId) }
        val (held, pushed, afterDismiss) = run(tapped = TrayCta.StartDm(chatId), live = live)
        assertTrue(held)
        assertEquals(emptyList<NavKey>(), pushed)
        blocked = true // during the dismiss animation
        afterDismiss!!.invoke()
        assertEquals(emptyList<NavKey>(), pushed)
    }

    @Test
    fun `T30 a DM that lands between the tap and the dismissal opens that DM, not the composer`() {
        var dmLanded = false
        val live = { if (dmLanded) TrayCta.OpenDm(dmId) else TrayCta.StartDm(chatId) }
        val (_, pushed, afterDismiss) = run(tapped = TrayCta.StartDm(chatId), live = live)
        dmLanded = true
        afterDismiss!!.invoke()
        assertEquals(listOf<NavKey>(AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(dmId))), pushed)
    }

    @Test
    fun `T31 a View Profile that becomes Message by the dismissal opens nothing`() {
        var ready = false
        val live = { if (ready) TrayCta.StartDm(chatId) else TrayCta.ViewProfile }
        val (_, pushed, afterDismiss) = run(tapped = TrayCta.ViewProfile, live = live)
        ready = true
        afterDismiss!!.invoke()
        assertEquals(emptyList<NavKey>(), pushed)
    }

    @Test
    fun `a second tap before the dismissal holds nothing more`() {
        val second = run(tapped = TrayCta.ViewProfile, live = { TrayCta.ViewProfile }, held = true)
        assertTrue(second.first)
        assertNull(second.third)
        assertEquals(emptyList<NavKey>(), second.second)
    }

    @Test
    fun `Report pushes the user report only after the dismissal`() {
        var afterDismiss: (() -> Unit)? = null
        val pushed = mutableListOf<AppRoute>()

        runReport(member, presentedTo = viewer, viewer = { viewer }, afterDismiss = { afterDismiss = it }, push = { pushed += it })

        assertEquals(emptyList<AppRoute>(), pushed)
        afterDismiss!!.invoke()
        assertEquals(listOf<AppRoute>(AppRoute.Messaging.Report(ReportSubject.User(member))), pushed)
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
        var cta = 0
        var report = 0
        var restrict = 0
        var lift = 0
        var remove = 0
    }

    private fun render(
        actions: MemberActions = MemberActions.None,
        cta: TrayCta = TrayCta.OpenDm(dmId),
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
                    cta = cta,
                    onCta = { taps.cta++ },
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

    private fun assertMessageIsTheOnlyCapsule(cta: TrayCta) {
        val taps = render(cta = cta)
        composeRule.onNodeWithTag("tray_message").assertIsEnabled().performClick()
        assertEquals(1, taps.cta)
        composeRule.onNodeWithTag("tray_view_profile").assertDoesNotExist()
        composeRule.onNodeWithText("View Profile").assertDoesNotExist()
    }

    @Test
    fun `T20 Message with a DM is the only capsule`() = assertMessageIsTheOnlyCapsule(TrayCta.OpenDm(dmId))

    @Test
    fun `T20 Message through the composer is the only capsule`() =
        assertMessageIsTheOnlyCapsule(TrayCta.StartDm(chatId))

    @Test
    fun `T20 View Profile is the only capsule when Message does not apply`() {
        val taps = render(cta = TrayCta.ViewProfile)
        composeRule.onNodeWithTag("tray_message").assertDoesNotExist()
        composeRule.onNodeWithText("Message").assertDoesNotExist()
        composeRule.onNodeWithTag("tray_view_profile").assertIsEnabled().performClick()
        assertEquals(1, taps.cta)
    }

    @Test
    fun `T20 the avatar, name and handle do nothing`() {
        val taps = render()
        composeRule.onNodeWithText("Sam").performClick()
        composeRule.onNodeWithText("@sam").performClick()
        assertEquals(0, taps.cta)
        assertEquals(0, taps.report)
    }

    @Test
    fun `T25 the capsule is never disabled or hidden`() {
        render(cta = TrayCta.ViewProfile)
        composeRule.onNodeWithTag("tray_view_profile").assertIsEnabled()
    }

    @Test
    fun `the capsule's label follows the cta it is given`() {
        val label = { id: Int -> composeRule.activity.getString(id) }
        render(cta = TrayCta.StartDm(chatId))
        composeRule.onNodeWithText(label(R.string.action_message)).assertExists()
    }

    private fun assertNoViewProfileRow() {
        composeRule.onNodeWithTag("tray_menu_view_profile").assertDoesNotExist()
        composeRule.onNodeWithTag("tray_menu_block").assertDoesNotExist()
        composeRule.onNodeWithTag("tray_menu_unblock").assertDoesNotExist()
    }

    @Test
    fun `a member's tray, menu open, has no View Profile row`() {
        render()
        composeRule.onNodeWithTag("tray_more").performClick()
        assertNoViewProfileRow()
    }

    @Test
    fun `a host's tray, menu open, has no View Profile row`() {
        render(MemberActions(restrict = true, remove = true))
        composeRule.onNodeWithTag("tray_more").performClick()
        assertNoViewProfileRow()
    }

    @Test
    fun `a host's tray on a restricted member, menu open, has no View Profile row`() {
        render(MemberActions(lift = true, remove = true, showsRestriction = true))
        composeRule.onNodeWithTag("tray_more").performClick()
        assertNoViewProfileRow()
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
                    cta = TrayCta.OpenDm(dmId),
                    onCta = {},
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
    fun `the tray's host handlers run through runHostRow on the live grants`() {
        val tray = source("internal/screens/profile/GroupAvatarTray.kt")
        for (row in listOf("Restrict", "Lift", "Remove")) {
            assertTrue("row = TrayMenuRow.$row," in tray, "$row must go through runHostRow")
        }
        assertEquals(3, Regex("runHostRow\\(").findAll(tray.substringAfter("val gate = remember")).count())
        assertEquals(3, Regex("live = ::liveActions").findAll(tray).count())
        assertTrue("hostRowAllowed(row, live())" in tray)
        assertTrue("moderation.rosters.value" in tray)
        assertTrue("chatViewModel.stateFlow.value" in tray)
    }

    @Test
    fun `the tray builds its own routes and never starts a payment, a chat or a draft`() {
        val tray = source("internal/screens/profile/GroupAvatarTray.kt")
            .replace(Regex("(?s)/\\*.*?\\*/"), "") // code only, not the KDoc that names what is avoided
            .replace(Regex("(?m)//.*$"), "")
        assertFalse("PayAnotherWay" in tray)
        assertFalse("StartChat" in tray)
        assertFalse("startChatting" in tray)
        assertFalse("confirmStartChatting" in tray)
        assertFalse("saveDraft" in tray)
        // A View Profile row never joins the ⋯ menu.
        assertFalse("tray_menu_view_profile" in tray)
    }

    @Test
    fun `the tray's tap resolves again from live state`() {
        val tray = source("internal/screens/profile/GroupAvatarTray.kt")
        assertTrue("live = ::ctaNow" in tray)
        assertTrue("lookupHolder.value" in tray)
        // Block and DM answers come from the tray's own recipient-keyed lookup, never from the
        // profile view model's state, which starts a new member at "not blocked, no DM".
        assertFalse("profileViewModel.stateFlow" in tray)
        assertFalse("profileState" in tray)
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
    fun `a creator's tray offers Report and no note`() {
        val actions = memberActions(
            viewerId = viewer, memberId = member, creatorId = member, isMember = true,
            canSilence = true, canBan = true, silence = null, now = now,
        )
        assertEquals(MemberActions.None, actions)
        render(actions)
        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.onNodeWithTag("tray_menu_report").assertIsEnabled()
        composeRule.onNodeWithTag("tray_menu_restrict").assertDoesNotExist()
        composeRule.onNodeWithTag("tray_menu_remove").assertDoesNotExist()
    }

    private fun noteText(id: Int) = composeRule.activity.getString(id, "Sam")

    @Test
    fun `a host sees the not-in-group note and no live rows`() {
        val host = MemberActions(restrict = true, remove = true, check = MembershipCheck.NotMember)
        render(host)
        composeRule.onNodeWithText(noteText(R.string.subtitle_notInGroup)).assertExists()
        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.onNodeWithTag("tray_menu_restrict").assertIsNotEnabled()
        composeRule.onNodeWithTag("tray_menu_remove").assertIsNotEnabled()
    }

    @Test
    fun `a host sees the check-failed note and no live rows`() {
        val host = MemberActions(restrict = true, remove = true, check = MembershipCheck.Failed)
        render(host)
        composeRule.onNodeWithText(noteText(R.string.subtitle_membershipCheckFailed)).assertExists()
        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.onNodeWithTag("tray_menu_restrict").assertIsNotEnabled()
    }

    @Test
    fun `a regular member gets no membership note whatever the check says`() {
        render(MemberActions(check = MembershipCheck.NotMember))
        composeRule.onNodeWithText(noteText(R.string.subtitle_notInGroup)).assertDoesNotExist()
    }

    @Test
    fun `each roster state decides whether a host's rows are live`() {
        val live = mapOf(
            MembershipCheck.Confirmed to true,
            MembershipCheck.Pending to false,
            MembershipCheck.NotMember to false,
            MembershipCheck.Failed to false,
        )
        for ((check, enabled) in live) {
            assertEquals(
                enabled,
                hostRowAllowed(TrayMenuRow.Remove, MemberActions(remove = true, check = check)),
                "$check",
            )
        }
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
    fun `the transcript avatar tap goes through transcriptAvatarStep`() {
        val messenger = source("internal/screens/MessengerScreen.kt")
        assertTrue("transcriptAvatarStep(" in messenger)
        assertTrue("participant = viewModel.memberParticipant(action.userId)" in messenger)
        assertTrue("viewerId = userManager?.accountId" in messenger)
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
    fun `the roster prefetch covers the tray`() {
        assertTrue("step.readsMemberRoster()" in source("internal/screens/profile/MemberSheetScreen.kt"))
    }
}
