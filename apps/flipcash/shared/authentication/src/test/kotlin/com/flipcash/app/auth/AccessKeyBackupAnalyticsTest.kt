package com.flipcash.app.auth

import com.flipcash.analytics.AccessKeyBackupHow
import com.flipcash.analytics.events.AccessKeyEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupMethod
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import com.flipcash.app.core.backup.AccessKeyFunding.Holding
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AccessKeyBackupAnalyticsTest {

    private class MemoryStore(private val record: AccessKeyBackupRecord) : AccessKeyBackupStore {
        override suspend fun read(owner: String) = record
        override suspend fun write(owner: String, record: AccessKeyBackupRecord) = Unit
        override suspend fun overwrite(owner: String, record: AccessKeyBackupRecord) = Unit
    }

    private fun TestScope.coordinator(record: AccessKeyBackupRecord) = AccessKeyBackupCoordinator(
        store = MemoryStore(record),
        scope = TestScope(UnconfinedTestDispatcher(testScheduler)),
    )

    private val oneCent = listOf(Holding(Mint.usdf.base58(), 10_000uL))

    @Test
    fun `prompt shown is sent once when the prompt comes up`() = runTest(UnconfinedTestDispatcher()) {
        val coordinator = coordinator(AccessKeyBackupRecord.Required)
        val analytics = RecordingAnalytics()
        val job = launch { AccessKeyBackupAnalytics(coordinator, analytics).run() }
        coordinator.open("owner")
        assertTrue(analytics.events.isEmpty())

        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertTrue(analytics.events.isEmpty())

        coordinator.balanceDidChange(oneCent, isServerLoaded = true)
        assertEquals(listOf(AccessKeyEvents.promptShown()), analytics.events)

        // Another evaluation while it is still up does not repeat it.
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        assertEquals(1, analytics.events.size)
        job.cancel()
    }

    @Test
    fun `backed up carries the method the coordinator reports`() = runTest(UnconfinedTestDispatcher()) {
        val coordinator = coordinator(AccessKeyBackupRecord.Required)
        val analytics = RecordingAnalytics()
        val job = launch { AccessKeyBackupAnalytics(coordinator, analytics).run() }
        coordinator.open("owner")

        coordinator.recordBackup(AccessKeyBackupMethod.ScreenshotConfirmed)

        assertEquals(
            listOf(AccessKeyEvents.backedUp(AccessKeyBackupHow.SCREENSHOT_CONFIRMED)),
            analytics.events,
        )
        job.cancel()
    }

    @Test
    fun `nothing is sent when the account is already backed up`() = runTest(UnconfinedTestDispatcher()) {
        val coordinator = coordinator(AccessKeyBackupRecord.BackedUp)
        val analytics = RecordingAnalytics()
        val job = launch { AccessKeyBackupAnalytics(coordinator, analytics).run() }
        coordinator.open("owner")

        coordinator.balanceDidChange(oneCent, isServerLoaded = true)
        coordinator.updateSurface(isGroupsRootIdle = true, hasOpenPresentation = false)
        coordinator.recordBackup(AccessKeyBackupMethod.Settings)

        assertTrue(analytics.events.isEmpty())
        job.cancel()
    }
}
