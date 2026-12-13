package com.flipcash.app.myaccount.internal.appearance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Backs the Appearance tray: the stored theme and "Use device colors" choice, and writes for each.
 * Writes run in tap order, so a run of quick taps ends on the last one.
 */
@HiltViewModel
internal class AppearanceTrayViewModel @Inject constructor(
    private val store: AppearanceStore,
) : ViewModel() {

    /** Null only until the store's first read; the app loads it before its first frame. */
    val settings: StateFlow<AppearanceSettings?> = store.settings

    init {
        // Safe to call again; covers a tray opened before anything else has read the store.
        viewModelScope.launch { store.load() }
    }

    fun selectTheme(theme: AppearanceOverride) {
        viewModelScope.launch { store.setTheme(theme) }
    }

    fun setDeviceColors(enabled: Boolean) {
        viewModelScope.launch { store.setDeviceColors(enabled) }
    }
}
