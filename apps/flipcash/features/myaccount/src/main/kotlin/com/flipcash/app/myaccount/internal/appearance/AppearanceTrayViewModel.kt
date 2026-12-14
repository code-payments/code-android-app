package com.flipcash.app.myaccount.internal.appearance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Backs the Appearance tray: a pick is a draft the whole app previews, [save] stores it and
 * [discard] drops it. The draft lives in the store, above any screen, so the tray has to discard it
 * however it goes down.
 */
@HiltViewModel
internal class AppearanceTrayViewModel @Inject constructor(
    private val store: AppearanceStore,
) : ViewModel() {

    /** Null only until the store's first read; the app loads it before its first frame. */
    val settings: StateFlow<AppearanceSettings?> = store.settings

    val canSave: StateFlow<Boolean> = store.canSave

    private val _saved = MutableSharedFlow<Unit>()

    /** One event per successful [save], for the tray to close on. A tray already gone misses it. */
    val saved: SharedFlow<Unit> = _saved.asSharedFlow()

    private val _controlsEnabled = MutableStateFlow(true)

    /**
     * Whether the tray takes picks. Off from a [save] until it fails, or until the tray it closes has
     * stopped collecting [saved], so no pick can be made that the write would drop.
     */
    val controlsEnabled: StateFlow<Boolean> = _controlsEnabled.asStateFlow()

    init {
        // Safe to call again; covers a tray opened before anything else has read the store.
        viewModelScope.launch { store.load() }
    }

    fun selectTheme(theme: AppearanceOverride) = pick { it.copy(theme = theme) }

    fun setDeviceColors(enabled: Boolean) = pick { it.copy(deviceColors = enabled) }

    private fun pick(change: (AppearanceSettings) -> AppearanceSettings) {
        if (!_controlsEnabled.value) return
        store.settings.value?.let { store.preview(change(it)) }
    }

    fun discard() = store.discard()

    fun save() {
        if (!_controlsEnabled.value) return
        _controlsEnabled.value = false
        viewModelScope.launch {
            if (store.save()) {
                _saved.emit(Unit)
                _saved.subscriptionCount.first { it == 0 }
            }
            _controlsEnabled.value = true
        }
    }
}
