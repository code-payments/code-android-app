package com.flipcash.app.tipping.internal

import com.flipcash.analytics.events.PushEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import com.flipcash.app.core.backup.NotificationsCardModel
import com.flipcash.app.core.backup.PushPromptStore
import com.flipcash.app.core.backup.NotificationsCardCadence
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    private val testCadence = MutableStateFlow(false)

    private fun viewModel(store: MemoryStore = MemoryStore()) = NotificationsCardViewModel(
        // Virtual time, so the due-time wait runs on the test scheduler.
        model = NotificationsCardModel(store) { dispatcher.scheduler.currentTime },
        coordinator = AccessKeyBackupCoordinator(BackedUpStore, TestScope(dispatcher)),
        flags = mockk<FeatureFlagController>(relaxed = true) {
            every { observe(FeatureFlag.NotificationsCardTestCadence) } returns testCadence
        },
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

    @Test
    fun `B4 the card shows when its wait comes due, without another resume`() = runTest(dispatcher) {
        val viewModel = viewModel()
        backgroundScope.launch(dispatcher) { viewModel.isVisible.collect { } }
        viewModel.onResumed(enabled = false)
        runCurrent()
        assertFalse(viewModel.isVisible.value)

        val wait = NotificationsCardCadence.Standard.afterDenial.inWholeMilliseconds
        advanceTimeBy(wait - 1)
        runCurrent()
        assertFalse(viewModel.isVisible.value)

        advanceTimeBy(1)
        runCurrent()
        assertTrue(viewModel.isVisible.value)
    }

    @Test
    fun `B4 the debug cadence comes due after minutes, not days`() = runTest(dispatcher) {
        testCadence.value = true
        val viewModel = viewModel()
        backgroundScope.launch(dispatcher) { viewModel.isVisible.collect { } }
        viewModel.onResumed(enabled = false)
        runCurrent()
        assertFalse(viewModel.isVisible.value)

        advanceTimeBy(NotificationsCardCadence.Debug.afterDenial.inWholeMilliseconds)
        runCurrent()
        assertTrue(viewModel.isVisible.value)
    }

    @Test
    fun `B4 a dismissal reschedules the refresh for the end of the dismissal wait`() = runTest(dispatcher) {
        val viewModel = viewModel()
        backgroundScope.launch(dispatcher) { viewModel.isVisible.collect { } }
        viewModel.onResumed(enabled = false)
        advanceTimeBy(NotificationsCardCadence.Standard.afterDenial.inWholeMilliseconds)
        runCurrent()
        assertTrue(viewModel.isVisible.value)

        viewModel.dismiss()
        runCurrent()
        assertFalse(viewModel.isVisible.value)

        val wait = NotificationsCardCadence.Standard.afterDismissal.inWholeMilliseconds
        advanceTimeBy(wait - 1)
        runCurrent()
        assertFalse(viewModel.isVisible.value)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(viewModel.isVisible.value)
    }

    @Test
    fun `B4 turning notifications on cancels the wait`() = runTest(dispatcher) {
        val viewModel = viewModel()
        backgroundScope.launch(dispatcher) { viewModel.isVisible.collect { } }
        viewModel.onResumed(enabled = false)
        runCurrent()
        viewModel.onResumed(enabled = true)
        advanceTimeBy(NotificationsCardCadence.Standard.afterDenial.inWholeMilliseconds)
        runCurrent()
        assertFalse(viewModel.isVisible.value)
    }
}
