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
import com.flipcash.features.menu.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.GroupCardLinks
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class GroupCardViewModelTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val chatId = ChatId(ByteArray(16) { 0x0a }.toList())
    private val exporter = mockk<GroupCardExporter>()
    private val shareable = mockk<ShareSheetController>(relaxed = true)
    private val analytics = RecordingAnalytics()
    private val resources = FakeResourceHelper()
        .stub(R.string.label_groupCardFileName, "Join %1\$s")
        .stub(R.string.label_groupCardFileNameFallback, "Group Card")

    @Before
    @After
    fun clearState() {
        BottomBarManager.clear()
        analytics.events.clear()
    }

    private fun viewModel(): GroupCardViewModel {
        val links = GroupCardLinks().apply {
            put(chatId, GroupCardLinks.Link("https://app.flipcash.com/chat/invite#s=abc", isInvite = true, expiresAt = null))
        }
        return GroupCardViewModel(
            group = AppRoute.Menu.GroupCard(chatId = chatId, title = "Moony", picture = null, memberCount = 12L),
            exporter = exporter,
            shareable = shareable,
            resources = resources,
            analytics = analytics,
            links = links,
        )
    }

    @Test
    fun `exporting the group card tracks Invite Shared with Download and Chat ID`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { exporter.export(any(), any(), any()) } returns mockk<TipCodeExport>(relaxed = true)
        val vm = viewModel()

        vm.download()
        BottomBarManager.messages.value.first().actions.first().onClick()

        assertEquals(
            listOf(
                GroupEvents.cardShown(12),
                GroupEvents.inviteShared(GroupInviteMethod.DOWNLOAD, chatId = chatId.analyticsId),
            ),
            analytics.events,
        )
    }

    @Test
    fun `a failed export does not track Invite Shared`() = runTest(mainCoroutineRule.dispatcher) {
        coEvery { exporter.export(any(), any(), any()) } returns null
        val vm = viewModel()

        vm.download()
        BottomBarManager.messages.value.first().actions.first().onClick()

        assertEquals(listOf(GroupEvents.cardShown(12)), analytics.events)
    }
}
