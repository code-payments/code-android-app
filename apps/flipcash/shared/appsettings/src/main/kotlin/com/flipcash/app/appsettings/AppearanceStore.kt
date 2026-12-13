package com.flipcash.app.appsettings

import kotlinx.coroutines.flow.StateFlow

/**
 * The app theme the user picks in Settings > Appearance: `System`, `Light` or `Dark`.
 *
 * An alias while the retired Labs flag still references the enum in `featureflags`; the enum
 * moves here, unchanged, when the flag is removed, so callers import it from this package now.
 */
typealias AppearanceOverride = com.flipcash.app.featureflags.model.AppearanceOverride

/**
 * The device-level appearance choices: not synced and not tied to the account, so they survive
 * logout, account switch and turning Beta off.
 */
data class AppearanceSettings(
    /** The app theme. `System` follows the OS. */
    val theme: AppearanceOverride = AppearanceOverride.System,
    /**
     * Whether accents come from the wallpaper palette ("Use device colors"). On by default; the
     * default is never written. Only the theme resolver and Settings read it.
     */
    val deviceColors: Boolean = true,
)

/**
 * Stores [AppearanceSettings] in the app's `appearance` preferences, outside cloud backup.
 *
 * [load] migrates the retired Labs override once, reads the file, then publishes the first value
 * to [settings]; the first frame waits for it. A failed read publishes the defaults, so the wait
 * always ends.
 */
interface AppearanceStore {
    /** The stored settings: null until [load] has returned, then never null again. */
    val settings: StateFlow<AppearanceSettings?>

    /** Migrates, reads and publishes the stored settings, and returns them. Safe to call again. */
    suspend fun load(): AppearanceSettings

    /** Stores [theme]; returns once it is written. */
    suspend fun setTheme(theme: AppearanceOverride)

    /** Stores the "Use device colors" choice; returns once it is written. */
    suspend fun setDeviceColors(enabled: Boolean)
}
