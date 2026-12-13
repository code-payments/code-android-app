package com.flipcash.app.featureflags.internal

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.flipcash.app.featureflags.BetaFeature
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.featureflags.isOffered
import com.flipcash.shared.flags.BuildConfig
import com.flipcash.libs.coroutines.DispatcherProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

internal class InternalFeatureFlagController(
    private val context: Context,
    private val dispatchers: DispatcherProvider,
    /** Whether this is a debug build; [FeatureFlag.debugOnly] flags exist only in one. */
    private val isDebugBuild: Boolean,
) : FeatureFlagController {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        dispatchers: DispatcherProvider,
    ) : this(context, dispatchers, BuildConfig.DEBUG)

    /** The flags this build lists in Labs. */
    private val offeredEntries: List<FeatureFlag<*>>
        get() = FeatureFlag.availableEntries.filter { it.isOffered(isDebugBuild) }

    companion object {
        private val FeatureFlag<*>.booleanPreferenceKey
            get() = booleanPreferencesKey(key)

        private val FeatureFlag<*>.optionPreferenceKey
            get() = stringPreferencesKey("${key}_option")

        private val betaOverrideKey = booleanPreferencesKey("beta_override")

        /** The option key the retired Labs Appearance flag (`appearance_override`) wrote. */
        private val legacyAppearanceOverrideKey = stringPreferencesKey("appearance_override_option")
    }

    private val dataScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.IO)
    private val betaFlags = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler(
            produceNewData = { emptyPreferences() }
        ),
        migrations = listOf(),
        scope = dataScope,
        produceFile = { context.preferencesDataStoreFile("beta-flags") }
    )

    /** The clear of flags restored from a backup, when this launch runs one. Set by [init]. */
    private var restoredFlagsClear: Deferred<Unit>? = null

    /** Present once restored flags are cleared. Auto Backup never includes noBackupFilesDir. */
    private val restoredFlagsMarker: File
        get() = File(context.noBackupFilesDir, "beta-flags-initialized")

    init {
        // reset launched flags
        FeatureFlag.entries
            .filter { it.launched }
            .onEach { reset(it) }

        // Clear beta flags restored from backup on fresh install: the marker
        // won't exist after a restore, which triggers a full reset.
        if (!restoredFlagsMarker.exists()) {
            clearRestoredFlags()
        }
    }

    /**
     * Clears every flag and the beta override. Runs on a fresh install restored from a backup,
     * where nothing set on the old device should carry over.
     */
    internal fun clearRestoredFlags() {
        // async, so a failed clear is held for the readers below instead of crashing the app.
        restoredFlagsClear = dataScope.async {
            betaFlags.edit { it.clear() }
            // Only after the clear is on disk, so a failed or killed clear runs again next launch.
            restoredFlagsMarker.createNewFile()
            Unit
        }
    }

    override fun enableBetaFeatures() {
        dataScope.launch {
            betaFlags.edit { prefs ->
                prefs[betaOverrideKey] = true
            }
        }
    }

    override fun disableBetaFeatures() {
        dataScope.launch {
            betaFlags.edit { prefs ->
                prefs[betaOverrideKey] = false
                FeatureFlag.availableEntries.forEach { flag ->
                    prefs.remove(flag.booleanPreferenceKey)
                    if (flag.isOptionFlag) {
                        prefs.remove(flag.optionPreferenceKey)
                    }
                }
            }
        }
    }

    override fun observeOverride(): StateFlow<Boolean> =
        betaFlags.data.map { prefs -> prefs[betaOverrideKey] ?: false }
            .stateIn(dataScope, SharingStarted.Eagerly, false)

    override suspend fun getOverride(): Boolean =
        betaFlags.data.map { prefs -> prefs[betaOverrideKey] ?: false }.firstOrNull() ?: false

    override fun set(flag: FeatureFlag<*>, value: Boolean) {
        dataScope.launch {
            betaFlags.edit { prefs ->
                prefs[flag.booleanPreferenceKey] = value
            }
        }
    }

    override suspend fun get(flag: FeatureFlag<*>): Boolean {
        if (!flag.isOffered(isDebugBuild)) return flag.defaultEnabled
        return betaFlags.data.map { prefs ->
            if (flag.launched) return@map flag.defaultEnabled
            if (flag.isOptionFlag) {
                val option = prefs[flag.optionPreferenceKey] ?: flag.defaultOption
                return@map flag.options.find { it.key == option }?.isDisabled != true
            }
            prefs[flag.booleanPreferenceKey] ?: flag.defaultEnabled
        }.firstOrNull() ?: flag.defaultEnabled
    }

    override fun observe(): StateFlow<List<BetaFeature>> = betaFlags.data.map { prefs ->
        offeredEntries
            .map { flag ->
                if (flag.isOptionFlag) {
                    val option = prefs[flag.optionPreferenceKey] ?: flag.defaultOption
                    BetaFeature(flag, enabled = flag.options.find { it.key == option }?.isDisabled != true, selectedOption = option)
                } else {
                    val value = if (flag.launched) {
                        flag.defaultEnabled
                    } else {
                        prefs[flag.booleanPreferenceKey] ?: flag.defaultEnabled
                    }
                    BetaFeature(flag, value)
                }
            }
    }.stateIn(
        dataScope,
        started = SharingStarted.Eagerly,
        offeredEntries
            .map { flag ->
                if (flag.isOptionFlag) {
                    BetaFeature(flag, enabled = flag.defaultEnabled, selectedOption = flag.defaultOption)
                } else {
                    BetaFeature(flag, flag.defaultEnabled)
                }
            }
    )

    override fun observe(flag: FeatureFlag<*>): StateFlow<Boolean> = betaFlags.data.map { prefs ->
        if (!flag.isOffered(isDebugBuild) || flag.launched) return@map flag.defaultEnabled
        if (flag.isOptionFlag) {
            val option = prefs[flag.optionPreferenceKey] ?: flag.defaultOption
            return@map flag.options.find { it.key == option }?.isDisabled != true
        }
        prefs[flag.booleanPreferenceKey] ?: flag.defaultEnabled
    }.stateIn(dataScope, started = SharingStarted.Eagerly, flag.defaultEnabled)

    override fun setOption(flag: FeatureFlag<*>, optionKey: String) {
        dataScope.launch {
            betaFlags.edit { prefs ->
                prefs[flag.optionPreferenceKey] = optionKey
            }
        }
    }

    override fun getOption(flag: FeatureFlag<*>): StateFlow<String> = betaFlags.data.map { prefs ->
        prefs[flag.optionPreferenceKey] ?: flag.defaultOption
    }.stateIn(dataScope, started = SharingStarted.Eagerly, flag.defaultOption)

    override fun reset(flag: FeatureFlag<*>) {
        dataScope.launch {
            betaFlags.edit {
                it.remove(flag.booleanPreferenceKey)
                if (flag.isOptionFlag) {
                    it.remove(flag.optionPreferenceKey)
                }
            }
        }
    }

    override fun reset() {
        dataScope.launch {
            betaFlags.edit { prefs ->
                FeatureFlag.entries
                    .filterNot { it.persistLogOut }
                    .forEach { flag ->
                        prefs.remove(flag.booleanPreferenceKey)
                        if (flag.isOptionFlag) {
                            prefs.remove(flag.optionPreferenceKey)
                        }
                    }
                // The beta override is device-wide and is kept, so the signed-out intro screen
                // can still open the beta onboarding flow it gates.
            }
        }
    }

    override suspend fun readLegacyAppearanceOverride(): String? {
        // A backup restore brings the old device's option back; it must be gone before anyone reads it.
        restoredFlagsClear?.await()
        return betaFlags.data.map { prefs -> prefs[legacyAppearanceOverrideKey] }.firstOrNull()
    }

    override suspend fun removeLegacyAppearanceOverride() {
        restoredFlagsClear?.await()
        betaFlags.edit { prefs -> prefs.remove(legacyAppearanceOverrideKey) }
    }
}