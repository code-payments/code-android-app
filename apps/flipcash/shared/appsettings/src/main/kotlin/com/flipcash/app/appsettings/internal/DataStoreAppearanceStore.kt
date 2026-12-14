package com.flipcash.app.appsettings.internal

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import com.flipcash.app.featureflags.FeatureFlagController
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException

/**
 * [AppearanceStore] over its own preferences file. [produceFile] must point outside cloud backup.
 *
 * [settings] is assigned on the dispatcher that called [load], so a caller on the main thread sees
 * the first value and [load] returning in the same main-thread step.
 *
 * [syncNightMode] is given the stored theme at the first load and after each change to it that was
 * written. A file that could not be read says nothing about the stored theme, so it isn't called.
 * The same goes for the first load over a corrupt file that was replaced with an empty one.
 */
internal class DataStoreAppearanceStore(
    private val featureFlags: FeatureFlagController,
    scope: CoroutineScope,
    private val syncNightMode: (AppearanceOverride) -> Unit,
    produceFile: () -> File,
) : AppearanceStore {

    /** Set on the DataStore's scope, read by the load on its caller's dispatcher. */
    @Volatile
    private var replacedCorruptFile = false

    private val dataStore = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { error ->
            replacedCorruptFile = true
            trace("Appearance preferences corrupt; using the defaults", error = error)
            emptyPreferences()
        },
        scope = scope,
        produceFile = produceFile,
    )

    /** Orders the load and the writes, so [settings] always ends on the last write. */
    private val mutex = Mutex()

    private val state = MutableStateFlow<AppearanceSettings?>(null)

    override val settings: StateFlow<AppearanceSettings?> = state.asStateFlow()

    override suspend fun load(): AppearanceSettings = mutex.withLock {
        state.value ?: migrateAndRead().also { state.value = it }
    }

    override suspend fun setTheme(theme: AppearanceOverride) {
        load()
        mutex.withLock {
            // Picking what is already shown changes nothing, so an unknown stored value is left alone.
            if (state.value?.theme == theme) return
            val written = write { prefs ->
                if (theme == AppearanceOverride.System) {
                    prefs.remove(THEME)
                } else {
                    prefs[THEME] = theme.name
                }
                // The user has now chosen, so a migration still pending must not replace it.
                prefs[THEME_MIGRATED] = true
            }
            if (written) recordNightMode(theme)
        }
    }

    override suspend fun setDeviceColors(enabled: Boolean) {
        load()
        mutex.withLock {
            if (state.value?.deviceColors == enabled) return
            write { prefs ->
                // On is the default, which is never written.
                if (enabled) {
                    prefs.remove(DEVICE_COLORS)
                } else {
                    prefs[DEVICE_COLORS] = false
                }
            }
        }
    }

    private suspend fun write(change: (MutablePreferences) -> Unit): Boolean =
        try {
            state.value = dataStore.edit(change).toSettings()
            true
        } catch (error: IOException) {
            trace("Couldn't write the appearance preferences", error = error)
            false
        }

    /** A failure costs the splash its theme, and must not cost the load or the write theirs. */
    private fun recordNightMode(theme: AppearanceOverride) {
        try {
            syncNightMode(theme)
        } catch (error: Exception) {
            trace("Couldn't record the app's night mode", error = error)
        }
    }

    /** Never throws short of cancellation: the first frame waits on the result. */
    private suspend fun migrateAndRead(): AppearanceSettings {
        var migrationError: Exception? = null
        try {
            migrateLabsOverride()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // The marker stays unset, so the next launch tries again.
            migrationError = error
        }

        return try {
            dataStore.data.first().toSettings().also {
                // What replaced a corrupt file says nothing about the theme the user had.
                if (!replacedCorruptFile) recordNightMode(it.theme)
                migrationError?.let { error ->
                    trace("Couldn't migrate the Labs appearance override", error = error)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            trace("Couldn't read the appearance preferences; using the defaults", error = error)
            AppearanceSettings()
        }
    }

    /**
     * Carries the retired Labs Appearance option over, once per install, then removes it. A theme
     * the user has already stored is never overwritten.
     */
    private suspend fun migrateLabsOverride() {
        if (dataStore.data.first()[THEME_MIGRATED] != true) {
            val legacy = featureFlags.readLegacyAppearanceOverride()
            val carried = AppearanceOverride.entries
                .firstOrNull { it.name == legacy && it != AppearanceOverride.System }
            dataStore.edit { prefs ->
                if (carried != null && THEME !in prefs) prefs[THEME] = carried.name
                prefs[THEME_MIGRATED] = true
            }
        }
        featureFlags.removeLegacyAppearanceOverride()
    }

    private fun Preferences.toSettings() = AppearanceSettings(
        theme = AppearanceOverride.entries.firstOrNull { it.name == this[THEME] }
            ?: AppearanceOverride.System,
        deviceColors = this[DEVICE_COLORS] ?: true,
    )

    companion object {
        /** Preferences DataStore requires the extension. */
        const val FILE_NAME = "appearance.preferences_pb"

        private val THEME = stringPreferencesKey("theme")
        private val DEVICE_COLORS = booleanPreferencesKey("device_colors")
        private val THEME_MIGRATED = booleanPreferencesKey("theme_migrated")
    }
}
