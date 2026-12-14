package com.flipcash.app.myaccount.internal.appearance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Backs the Appearance tray: a pick is a draft the whole app previews, [save] stores it and
 * [discard] drops it. The draft lives in the store, so it survives the activity being recreated.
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

    init {
        // Safe to call again; covers a tray opened before anything else has read the store.
        viewModelScope.launch { store.load() }
    }

    fun selectTheme(theme: AppearanceOverride) {
        store.settings.value?.let { store.preview(it.copy(theme = theme)) }
    }

    fun setDeviceColors(enabled: Boolean) {
        store.settings.value?.let { store.preview(it.copy(deviceColors = enabled)) }
    }

    fun discard() = store.discard()

    fun save() {
        viewModelScope.launch {
            if (store.save()) _saved.emit(Unit)
        }
    }
}
