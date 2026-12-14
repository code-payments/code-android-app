package com.flipcash.app.appsettings

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.StateFlow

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
 * A change is made as a draft: [preview] shows it everywhere without storing it, and then [save]
 * writes it or [discard] drops it. The draft is held in memory only.
 *
 * [load] migrates the retired Labs override once, reads the file, then publishes the first value
 * to [settings]; the first frame waits for it. A failed read publishes the defaults, so the wait
 * always ends.
 */
interface AppearanceStore {
    /**
     * The settings to draw: the draft while there is one, else the stored ones. Null until [load]
     * has returned, then never null again.
     */
    val settings: StateFlow<AppearanceSettings?>

    /** Whether [save] has something to write: a draft differs from what is stored and none is running. */
    val canSave: StateFlow<Boolean>

    /** Whether a [save] is writing, whoever asked for it. [preview] is ignored meanwhile. */
    val saving: StateFlow<Boolean>

    /** Migrates, reads and publishes the stored settings, and returns them. Safe to call again. */
    suspend fun load(): AppearanceSettings

    /** Shows [draft] without storing it. Ignored before [load] has returned and while [save] runs. */
    fun preview(draft: AppearanceSettings)

    /**
     * Drops the draft. A save already running is not cancelled, and the draft stays shown until it
     * finishes; it is dropped then, whether or not the write succeeded.
     */
    fun discard()

    /**
     * Writes the draft in one edit. True once it is stored. False if the write failed, which keeps
     * the draft, or if there was nothing to write.
     */
    suspend fun save(): Boolean
}

val LocalAppearanceStore = staticCompositionLocalOf<AppearanceStore> { error("No AppearanceStore provided") }
