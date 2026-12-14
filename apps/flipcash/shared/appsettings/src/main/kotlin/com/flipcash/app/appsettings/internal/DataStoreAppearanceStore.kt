package com.flipcash.app.appsettings.internal

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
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
import kotlinx.coroutines.async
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
 * [settings] is first assigned on the dispatcher that called [load], so a caller on the main thread
 * sees the first value and [load] returning in the same main-thread step. A save runs in [scope].
 *
 * [syncNightMode] is given the stored theme at the first load and after each change to it that was
 * written, never a draft. A file that could not be read says nothing about the stored theme, so it
 * isn't called. The same goes for the first load over a corrupt file that was replaced with an empty
 * one.
 */
internal class DataStoreAppearanceStore(
    private val featureFlags: FeatureFlagController,
    private val scope: CoroutineScope,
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

    /** Orders the load, the writes and the night-mode records. */
    private val mutex = Mutex()

    /** Guards the fields below, which [preview] and [discard] change from outside the mutex. */
    private val lock = Any()
    private var stored: AppearanceSettings? = null

    /** Null when nothing differs from [stored], except while a save is running. */
    private var draft: AppearanceSettings? = null
    private var writing = false

    /** [discard] was called during a save, so the draft goes when the save finishes. */
    private var discarded = false

    private val shown = MutableStateFlow<AppearanceSettings?>(null)
    private val savable = MutableStateFlow(false)
    private val inFlight = MutableStateFlow(false)

    override val settings: StateFlow<AppearanceSettings?> = shown.asStateFlow()

    override val canSave: StateFlow<Boolean> = savable.asStateFlow()

    override val saving: StateFlow<Boolean> = inFlight.asStateFlow()

    override suspend fun load(): AppearanceSettings = mutex.withLock {
        shown.value ?: migrateAndRead().also {
            synchronized(lock) {
                stored = it
                publish()
            }
        }
    }

    override fun preview(draft: AppearanceSettings) {
        synchronized(lock) {
            val current = stored ?: return
            // The write already has its target; a later pick would be neither saved nor kept.
            if (writing) return
            this.draft = draft.takeIf { it != current }
            discarded = false
            publish()
        }
    }

    override fun discard() {
        synchronized(lock) {
            if (writing) discarded = true else draft = null
            publish()
        }
    }

    override suspend fun save(): Boolean {
        val target = synchronized(lock) {
            val pending = draft
            if (writing || pending == null) return false
            writing = true
            discarded = false
            publish()
            pending
        }
        // In the store's scope, so whoever asked going away doesn't cancel the write.
        return scope.async { commit(target) }.await()
    }

    private suspend fun commit(target: AppearanceSettings): Boolean = mutex.withLock {
        val before = checkNotNull(synchronized(lock) { stored })
        val themeChanged = target.theme != before.theme
        var written: AppearanceSettings? = null
        try {
            written = dataStore.edit { prefs ->
                if (themeChanged) {
                    if (target.theme == AppearanceOverride.System) {
                        prefs.remove(THEME)
                    } else {
                        prefs[THEME] = target.theme.name
                    }
                    // The user has now chosen, so a migration still pending must not replace it.
                    prefs[THEME_MIGRATED] = true
                }
                if (target.deviceColors != before.deviceColors) {
                    // On is the default, which is never written.
                    if (target.deviceColors) {
                        prefs.remove(DEVICE_COLORS)
                    } else {
                        prefs[DEVICE_COLORS] = false
                    }
                }
            }.toSettings()
        } catch (error: IOException) {
            trace("Couldn't write the appearance preferences", error = error)
        } finally {
            // One step, so [shown] goes from the draft to the same stored value and never back.
            synchronized(lock) {
                written?.let { stored = it }
                writing = false
                draft = if (discarded) null else draft?.takeIf { it != stored }
                discarded = false
                publish()
            }
        }
        if (written != null && themeChanged) recordNightMode(target.theme)
        written != null
    }

    /** Call holding [lock]. */
    private fun publish() {
        shown.value = draft ?: stored
        savable.value = !writing && draft != null
        inFlight.value = writing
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
