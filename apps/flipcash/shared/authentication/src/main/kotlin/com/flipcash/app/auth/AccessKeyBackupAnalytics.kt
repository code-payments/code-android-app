package com.flipcash.app.auth

import com.flipcash.analytics.AccessKeyBackupHow
import com.flipcash.analytics.events.AccessKeyEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupMethod
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Sends "Access Key: Prompt Shown" each time the blocking prompt comes up and "Access Key: Backed Up"
 * each time an account moves to backed up, from what the [AccessKeyBackupCoordinator] reports.
 *
 * The Login method of the catalogue is not sent: an account restored from an Access Key has no
 * backup record, so the coordinator never reports it.
 */
class AccessKeyBackupAnalytics @Inject constructor(
    private val coordinator: AccessKeyBackupCoordinator,
    private val analytics: FlipcashAnalytics,
) {
    /** Runs until cancelled. */
    suspend fun run() = coroutineScope {
        launch {
            coordinator.state
                .map { it.isPresenting }
                .distinctUntilChanged()
                .filter { it }
                .collect { analytics.track(AccessKeyEvents.promptShown()) }
        }
        launch {
            coordinator.backups.collect { analytics.track(AccessKeyEvents.backedUp(it.toHow())) }
        }
    }

    private fun AccessKeyBackupMethod.toHow() = when (this) {
        AccessKeyBackupMethod.Photos -> AccessKeyBackupHow.PHOTOS
        AccessKeyBackupMethod.Screenshot -> AccessKeyBackupHow.SCREENSHOT
        AccessKeyBackupMethod.ScreenshotConfirmed -> AccessKeyBackupHow.SCREENSHOT_CONFIRMED
        AccessKeyBackupMethod.Settings -> AccessKeyBackupHow.SETTINGS
        AccessKeyBackupMethod.Login -> AccessKeyBackupHow.LOGIN
    }
}
