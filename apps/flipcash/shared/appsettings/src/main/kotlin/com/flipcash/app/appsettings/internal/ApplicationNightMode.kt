package com.flipcash.app.appsettings.internal

import android.app.UiModeManager
import android.content.Context
import android.os.Build
import com.flipcash.app.appsettings.AppearanceOverride

/**
 * Records [theme] as this app's night mode. The system keeps it across launches and draws the
 * launch splash in it before the app runs; `System` clears it. Below API 31 there is no per-app
 * night mode, and the splash follows the system.
 *
 * Only ever pass the stored theme. With a mode recorded, the app's `Configuration` reports that
 * mode and no longer says what the system's appearance is.
 */
internal fun Context.setApplicationNightMode(theme: AppearanceOverride) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
    getSystemService(UiModeManager::class.java).setApplicationNightMode(
        when (theme) {
            AppearanceOverride.System -> UiModeManager.MODE_NIGHT_AUTO
            AppearanceOverride.Light -> UiModeManager.MODE_NIGHT_NO
            AppearanceOverride.Dark -> UiModeManager.MODE_NIGHT_YES
        }
    )
}
