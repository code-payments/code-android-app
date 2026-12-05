package com.flipcash.app.tipping.internal

import com.flipcash.analytics.events.PushEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import com.flipcash.app.core.backup.NotificationsCardModel
import com.flipcash.app.core.backup.PushPromptStore
import com.flipcash.app.featureflags.FeatureFlagController
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationsCardViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val analytics = RecordingAnalytics()

    private class MemoryStore : PushPromptStore {
        var dismissed: Long? = null
        override suspend fun firstMessageAskDone() = false
        override suspend fun markFirstMessageAskDone() = Unit
        override suspend fun deniedAt(): Long? = null
        override suspend fun setDeniedAt(time: Long) = Unit
        override suspend fun dismissedAt() = dismissed
        override suspend fun setDismissedAt(time: Long) { dismissed = time }
        override suspend fun reset() = Unit
    }

    private object BackedUpStore : AccessKeyBackupStore {
        override suspend fun read(owner: String) = AccessKeyBackupRecord.BackedUp
        override suspend fun write(owner: String, record: AccessKeyBackupRecord) = Unit
        override suspend fun overwrite(owner: String, record: AccessKeyBackupRecord) = Unit
    }

    @BeforeTest fun setUp() = Dispatchers.setMain(dispatcher)
    @AfterTest fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(store: MemoryStore = MemoryStore()) = NotificationsCardViewModel(
        model = NotificationsCardModel(store) { 0L },
        coordinator = AccessKeyBackupCoordinator(BackedUpStore, TestScope(dispatcher)),
        flags = mockk<FeatureFlagController>(relaxed = true),
        analytics = analytics,
    )

    @Test
    fun `B4 tapping the card sends Bar Tapped and nothing else`() {
        viewModel().onTapped()
        assertEquals(listOf(PushEvents.barTapped()), analytics.events)
    }

    @Test
    fun `B4 dismissing the card sends Bar Dismissed once and records the dismissal`() {
        val store = MemoryStore()
        viewModel(store).dismiss()
        assertEquals(listOf(PushEvents.barDismissed()), analytics.events)
        assertTrue(store.dismissed != null)
    }

    @Test
    fun `B4 re-checking the setting on resume sends nothing`() {
        viewModel().onResumed(enabled = false)
        assertTrue(analytics.events.isEmpty())
    }
}
