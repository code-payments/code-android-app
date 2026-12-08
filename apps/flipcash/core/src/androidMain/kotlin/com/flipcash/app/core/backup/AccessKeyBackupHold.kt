package com.flipcash.app.core.backup

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf

/** The app's [AccessKeyBackupCoordinator], provided by the shell; null in previews and tests. */
val LocalAccessKeyBackup = staticCompositionLocalOf<AccessKeyBackupCoordinator?> { null }

/**
 * Keeps the Access Key prompt waiting while the calling screen is composed (spec A2). A processing
 * screen shows a payment settling, so money arriving on it must not raise the prompt over the
 * success state; the prompt is evaluated again when the screen leaves.
 */
@Composable
fun HoldsAccessKeyBackupPrompt() {
    val coordinator = LocalAccessKeyBackup.current ?: return
    DisposableEffect(coordinator) {
        coordinator.beginSettling()
        onDispose { coordinator.endSettling() }
    }
}
