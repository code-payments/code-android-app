package com.flipcash.app.menu.internal

import com.flipcash.analytics.GroupInviteMethod
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.share.TipCodeExport
import com.flipcash.app.core.share.groupcard.GroupCardExporter
import com.flipcash.app.shareable.ShareSheetController
import com.flipcash.app.shareable.Shareable
import com.flipcash.features.menu.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.GroupCardLinks
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class GroupCardViewModelTest {
    @get:Rule val main = MainCoroutineRule(UnconfinedTestDispatcher())

    private val id = ChatId(ByteArray(16) { 1 })
    private val links = GroupCardLinks()
    private val exporter = mockk<GroupCardExporter>()
    private val shares = mockk<ShareSheetController>(relaxed = true)
    private val analytics = RecordingAnalytics()
    private val resources = FakeResourceHelper()
        .stub(R.string.label_groupCardFileName, "Join %1\$s")
        .stub(R.string.label_groupCardFileNameFallback, "Group Card")
    private val lost = CompletableDeferred<Unit>()
    private var current = true

    @Before
    @After
    fun clear() {
        BottomBarManager.clear()
        analytics.events.clear()
    }

    private fun card(fromGroupInfo: Boolean = true) = GroupCardViewModel(
        AppRoute.Menu.GroupCard(id, "Trip", null, 2, fromGroupInfo),
        exporter, shares, resources, analytics, links,
    )

    private fun open(): GroupCardViewModel {
        val access = GroupCardLinks.Access({ current }, { lost.await() })
        links.put(id, GroupCardLinks.Link("https://example.test/invite", isInvite = true, access = access))
        return card().also {
            assertNotNull(it.matrix)
            assertNotNull(it.inviteLink)
        }
    }

    @Test
    fun `exporting the group card tracks Invite Shared with Download and Chat ID`() = runTest(main.dispatcher) {
        coEvery { exporter.export(any(), any(), any()) } returns mockk<TipCodeExport>(relaxed = true)
        val vm = open()

        vm.download()
        BottomBarManager.messages.value.single().actions.first().onClick()

        assertEquals(
            listOf(
                GroupEvents.cardShown(2),
                GroupEvents.inviteShared(GroupInviteMethod.DOWNLOAD, chatId = id.analyticsId),
            ),
            analytics.events,
        )
    }

    @Test
    fun `a failed export does not track Invite Shared`() = runTest(main.dispatcher) {
        coEvery { exporter.export(any(), any(), any()) } returns null
        val vm = open()

        vm.download()
        BottomBarManager.messages.value.single().actions.first().onClick()

        assertEquals(listOf(GroupEvents.cardShown(2)), analytics.events)
    }

    @Test
    fun `restoring Group Info without a live handoff never builds a plain card`() {
        val restored = card()
        assertNull(restored.matrix)
        restored.download()
        assertTrue(BottomBarManager.messages.value.isEmpty())
        assertNotNull(card(fromGroupInfo = false).matrix)
    }

    @Test
    fun `loss removes the QR and its description permanently`() {
        val vm = open()
        lost.complete(Unit)
        assertNull(vm.matrix)
        assertNull(vm.inviteLink)
        vm.download()
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a format chosen after revocation cannot start an export before the observer runs`() {
        open().download()
        current = false
        BottomBarManager.messages.value.single().actions.take(2).forEach { it.onClick() }
        coVerify(exactly = 0) { exporter.export(any(), any(), any()) }
    }

    @Test
    fun `an export finishing after revocation never reaches the chooser`() {
        val result = CompletableDeferred<TipCodeExport>()
        coEvery { exporter.export(any(), any(), any()) } coAnswers { result.await() }
        open().download()
        BottomBarManager.messages.value.single().actions.first().onClick()
        coVerify(exactly = 1) { exporter.export(any(), any(), any()) }
        current = false
        result.complete(mockk())
        coVerify(exactly = 0) { shares.present(any()) }
    }

    @Test
    fun `a valid export carries the live check to the chooser`() {
        val payload = slot<Shareable.TipCodeImage>()
        coEvery { exporter.export(any(), any(), any()) } returns mockk()
        coEvery { shares.present(capture(payload)) } returns Unit
        open().download()
        BottomBarManager.messages.value.single().actions.first().onClick()
        val check = assertNotNull(payload.captured.canShare)
        assertTrue(check())
        current = false
        assertFalse(check())
    }
}
