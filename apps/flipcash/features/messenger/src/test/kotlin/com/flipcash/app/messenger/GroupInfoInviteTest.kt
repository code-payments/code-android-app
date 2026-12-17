package com.flipcash.app.messenger

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.extensions.SensitiveClipKey
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.ViewerSlice
import com.flipcash.app.messenger.internal.invites.InviteHostViewModel
import com.flipcash.app.messenger.internal.invites.InviteLinkViewModel
import com.flipcash.app.messenger.internal.invites.elideInviteUrl
import com.flipcash.app.messenger.internal.invites.groupInfoInvite
import com.flipcash.app.messenger.internal.invites.manageInvitesKey
import com.flipcash.app.messenger.internal.screens.profile.edit.JoinedPrivateGroupFields
import com.flipcash.app.shareable.LocalShareController
import com.flipcash.app.shareable.ShareSheetController
import com.flipcash.app.shareable.Shareable
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Invite
import com.flipcash.services.models.chat.InviteId
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.shared.chat.ApproveNewMembersStore
import com.flipcash.shared.chat.GroupCardLinks
import com.flipcash.shared.chat.HostInvite
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteAccess
import com.flipcash.shared.chat.InviteCreation
import com.getcode.chatcipher.InviteLink
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.minutes
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class GroupInfoInviteTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val creator = listOf<Byte>(1)
    private val guest = listOf<Byte>(2)
    private val id = ChatId(ByteArray(16) { 7 })
    private val group = ChatSubject.Group(
        chatId = id, groupTitle = "Trip", picture = null, memberCount = 2, rules = null,
        isMember = true, isPrivate = true, creator = creator,
    )
    private fun chatState(canInvite: Boolean = true, canEdit: Boolean = true, version: Long = 5) =
        ChatViewModel.State(
            chatId = id, subject = group,
            viewer = ViewerSlice(viewerState = ViewerState(
                version = version, permissions = ViewerState.Permissions(canInvite = canInvite, canEdit = canEdit),
            )),
        )

    private val chat = MutableStateFlow(chatState())
    private val sealedUrl = InviteLink.url(ByteArray(32) { 8 })
    private val mine = HostInvite(
        Invite(InviteId(ByteArray(16)), id, creator, 0, 0, Clock.System.now(), null, Invite.Status.ACTIVE, null),
        sealedUrl,
    )
    private val invites = mockk<HostInvites>()
    private val access = MutableStateFlow(mapOf(id to InviteAccess(true, 5)))
    private val listed = MutableStateFlow(mapOf(id to listOf(mine)))
    private val saved = MutableStateFlow(false)
    private val store = mockk<ApproveNewMembersStore>()
    private val cards = GroupCardLinks()
    private val shares = mockk<ShareSheetController>()
    private val nav = mockk<CodeNavigator>(relaxed = true)
    private val viewer = MutableStateFlow(creator)
    private val handedOut = mutableListOf<String>()
    private val clipboard get() = ui.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val host by lazy { InviteHostViewModel(invites, store) }
    private val links by lazy {
        val resources = mockk<ResourceHelper> { every { getString(any<Int>()) } returns "Invite" }
        InviteLinkViewModel(invites, resources, clipboard, FlipcashAnalytics.None, cards)
    }

    @Before
    fun setUp() {
        every { store.observe(id) } returns saved
        every { invites.access } returns access
        every { invites.state } returns listed
        every { invites.current(id) } answers { listed.value[id]?.firstOrNull() }
        coEvery { invites.refreshAccess(id) } returns Result.success(true)
        coEvery { invites.load(id) } coAnswers { Result.success(listed.value[id].orEmpty()) }
        coEvery { shares.present(any()) } coAnswers { handedOut += firstArg<Shareable.GroupInvite>().url }
        clipboard.clearPrimaryClip()
    }

    private fun show(creatorViewing: Boolean = true) {
        viewer.value = if (creatorViewing) creator else guest
        val step = requireNotNull(chat.value.groupInfoInvite(viewer.value))
        val model = links
        ui.setContent {
            FlipcashPreview {
                CompositionLocalProvider(LocalShareController provides shares, LocalCodeNavigator provides nav) {
                    GroupInfoInviteSheet(step, chat, { viewer.value }, host, model, viewer) {}
                }
            }
        }
    }

    private fun ready() {
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("Copy") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun disabled() {
        listOf("Copy", "Share", "QR Code").forEach { ui.onNodeWithText(it).assertIsNotEnabled() }
        ui.onNodeWithText(elideInviteUrl(sealedUrl)).assertDoesNotExist()
        ui.onNodeWithText("Manage Invites").assertDoesNotExist()
        ui.onNodeWithText("Approve New Members").assertDoesNotExist()
    }

    private fun checkActions(expected: String, sealed: Boolean) {
        ready()
        ui.onNodeWithText("Invite People").assertIsDisplayed()
        ui.onNodeWithText("Share").performClick()
        ui.onNodeWithText("QR Code").performClick()
        ui.onNodeWithText("Copy").performClick()
        ui.waitForIdle()
        assertEquals(listOf(expected), handedOut)
        assertEquals(expected, clipboard.primaryClip?.getItemAt(0)?.text?.toString())
        assertEquals(sealed, clipboard.primaryClipDescription?.extras?.getBoolean(SensitiveClipKey) == true)
        val card = requireNotNull(cards.take(id))
        assertEquals(expected, card.url)
        assertEquals(sealed, card.isInvite)
        verify { nav.push(match { it is AppRoute.Menu.GroupCard && it.fromGroupInfo }) }
        assertTrue(assertNotNull(card.access).canUse())
        verify(exactly = 0) { store.observe(any()) }
    }

    @Test
    fun handedOffCardAndPendingShareRecheckTheExactInvite() {
        var pending: Shareable.GroupInvite? = null
        coEvery { shares.present(any()) } coAnswers { pending = firstArg() }
        show()
        ready()
        ui.onNodeWithText("Share").performClick()
        ui.onNodeWithText("QR Code").performClick()
        ui.waitForIdle()
        val canShare = assertNotNull(pending?.canShare)
        val card = assertNotNull(cards.take(id)?.access)
        ui.runOnIdle {
            assertTrue(canShare() && card.canUse())
            access.value = mapOf(id to InviteAccess(false, 6))
            assertFalse(canShare())
            assertFalse(card.canUse())
        }
    }

    @Test
    fun handedOffCardRejectsAnExpiredOrReplacedLinkWithoutWaitingForTheTray() {
        show()
        ready()
        ui.onNodeWithText("QR Code").performClick()
        val card = assertNotNull(cards.take(id)?.access)
        ui.runOnIdle {
            listed.value = mapOf(id to listOf(HostInvite(mine.invite.copy(expiresAt = Clock.System.now()), sealedUrl)))
            assertFalse(card.canUse())
            listed.value = mapOf(id to listOf(HostInvite(mine.invite, "https://example.test/replacement")))
            assertFalse(card.canUse())
        }
    }

    @Test
    fun cardObserverStopsAtExpiryWithoutAnotherStoreUpdate() {
        listed.value = mapOf(id to listOf(HostInvite(mine.invite.copy(expiresAt = Clock.System.now() + 1.minutes), sealedUrl)))
        show()
        ready()
        ui.onNodeWithText("QR Code").performClick()
        val card = assertNotNull(cards.take(id)?.access)
        assertTrue(card.canUse())
        runTest { withTimeout(2.minutes) { card.awaitLoss() } }
    }

    @Test
    fun guestCardRejectsAnAccountChange() {
        show(creatorViewing = false)
        ready()
        ui.onNodeWithText("QR Code").performClick()
        val card = assertNotNull(cards.take(id)?.access)
        viewer.value = creator
        assertFalse(card.canUse())
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("No longer available")).fetchSemanticsNodes().isNotEmpty() }
        disabled()
    }

    @Test
    fun creatorIgnoresSavedApprovalAndWaitsForFreshAccess() {
        saved.value = true
        val permission = CompletableDeferred<Result<Boolean>>()
        coEvery { invites.refreshAccess(id) } coAnswers { permission.await() }
        show()
        disabled()
        coVerify(exactly = 0) { invites.load(any()) }
        permission.complete(Result.success(true))
        checkActions(sealedUrl, sealed = true)
    }

    @Test
    fun guestWithInviteAndEditGetsOnlyRequestLink() {
        show(creatorViewing = false)
        checkActions(requireNotNull(chat.value.shareableGroupInviteUrl), sealed = false)
        coVerify(exactly = 0) { invites.load(any()) }
    }

    @Test
    fun guestWithoutGrantsIgnoresSavedApproval() {
        saved.value = true
        chat.value = chatState(canInvite = false, canEdit = false)
        show(creatorViewing = false)
        checkActions(requireNotNull(chat.value.shareableGroupInviteUrl), sealed = false)
    }

    @Test
    fun freshEmptyListEnsuresCurrentLinkWithoutEditPermission() {
        chat.value = chatState(canEdit = false)
        listed.value = emptyMap()
        coEvery { invites.currentOrCreate(id) } coAnswers {
            listed.value = mapOf(id to listOf(mine))
            InviteCreation.Created(mine)
        }
        show()
        checkActions(sealedUrl, sealed = true)
        coVerify(exactly = 1) { invites.currentOrCreate(id) }
    }

    @Test
    fun failedLoadNeverUsesCachedLinkOrCreates() {
        coEvery { invites.load(id) } returns Result.failure(IllegalStateException())
        show()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("No longer available")).fetchSemanticsNodes().isNotEmpty() }
        disabled()
        coVerify(exactly = 0) { invites.currentOrCreate(any()) }
    }

    @Test
    fun revokeDuringLoadDiscardsLateAnswer() {
        val started = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<Result<List<HostInvite>>>()
        coEvery { invites.load(id) } coAnswers { started.complete(Unit); pending.await() }
        show()
        ui.waitUntil(5_000) { started.isCompleted }
        disabled()
        access.value = mapOf(id to InviteAccess(false, 6))
        pending.complete(Result.success(listOf(mine)))
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("No longer available")).fetchSemanticsNodes().isNotEmpty() }
        disabled()
        coVerify(exactly = 0) { invites.currentOrCreate(any()) }
    }

    @Test
    fun revokeDuringCreationDiscardsTheNewLink() {
        listed.value = emptyMap()
        val started = CompletableDeferred<Unit>()
        val pending = CompletableDeferred<InviteCreation>()
        coEvery { invites.currentOrCreate(id) } coAnswers { started.complete(Unit); pending.await() }
        show()
        ui.waitUntil(5_000) { started.isCompleted }
        disabled()
        access.value = mapOf(id to InviteAccess(false, 6))
        listed.value = mapOf(id to listOf(mine))
        pending.complete(InviteCreation.Created(mine))
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("No longer available")).fetchSemanticsNodes().isNotEmpty() }
        disabled()
    }

    @Test
    fun failedAccessDoesNotUseAPreviousGrant() {
        coEvery { invites.refreshAccess(id) } returns Result.failure(IllegalStateException())
        show()
        ui.onNodeWithText("No longer available").assertIsDisplayed()
        disabled()
        coVerify(exactly = 0) { invites.load(any()) }
    }

    @Test
    fun revokedLinkIsRemovedEvenIfTheCreatorStillHasPermission() {
        show()
        ready()
        listed.value = emptyMap()
        ui.waitUntil(5_000) { ui.onAllNodes(hasText("No longer available")).fetchSemanticsNodes().isNotEmpty() }
        disabled()
    }

    @Test
    fun staleActionsReadTheChatBeforeRecomposition() {
        show()
        ready()
        val taps = listOf("Copy", "Share", "QR Code").map {
            requireNotNull(ui.onNodeWithText(it).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        }
        ui.runOnIdle {
            chat.value = chatState(canInvite = false, version = 6)
            taps.forEach { it() }
        }
        ui.waitForIdle()
        disabled()
        assertTrue(handedOut.isEmpty())
        assertNull(clipboard.primaryClip)
        assertNull(cards.take(id))
    }

    @Test
    fun managementChecksCreatorAndLiveGrantIndependentlyOfEditing() {
        val viewer = mutableStateOf(guest)
        var opened = 0
        ui.setContent {
            FlipcashPreview {
                key(viewer.value) {
                    JoinedPrivateGroupFields(chat, { viewer.value }, host, { opened++ }, "Trip", null, {}, {})
                }
            }
        }
        ui.onNodeWithTag("edit-group-name").assertIsDisplayed()
        ui.onNodeWithText("Manage Invites").assertDoesNotExist()
        viewer.value = creator
        val manage = ui.onNodeWithText("Manage Invites")
        manage.performClick()
        val tap = requireNotNull(manage.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnIdle {
            access.value = mapOf(id to InviteAccess(false, 6))
            tap()
        }
        assertEquals(1, opened)
        manage.assertDoesNotExist()
        ui.onNodeWithTag("edit-group-name").assertIsDisplayed()
        assertNull(chatState(canEdit = false).manageInvitesKey(creator))
        assertNull(chat.value.copy(subject = group.copy(isMember = false)).groupInfoInvite(creator))
        assertNull(chat.value.copy(subject = group.copy(isPrivate = false)).groupInfoInvite(creator))
        assertNull(chat.value.copy(wrongKey = true).groupInfoInvite(creator))
        assertNull(chat.value.groupInfoInvite(null))
    }
}
