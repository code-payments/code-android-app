package com.flipcash.app.appsettings.internal

import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Placeholder [AppearanceStore] that keeps the settings in memory, starting at the defaults, so
 * callers can be built against the interface before the DataStore-backed store replaces it.
 */
internal class InMemoryAppearanceStore : AppearanceStore {
    private val state = MutableStateFlow<AppearanceSettings?>(null)

    override val settings: StateFlow<AppearanceSettings?> = state.asStateFlow()

    override suspend fun load(): AppearanceSettings {
        state.update { it ?: AppearanceSettings() }
        return checkNotNull(state.value)
    }

    override suspend fun setTheme(theme: AppearanceOverride) {
        state.update { (it ?: AppearanceSettings()).copy(theme = theme) }
    }

    override suspend fun setDeviceColors(enabled: Boolean) {
        state.update { (it ?: AppearanceSettings()).copy(deviceColors = enabled) }
    }
}
