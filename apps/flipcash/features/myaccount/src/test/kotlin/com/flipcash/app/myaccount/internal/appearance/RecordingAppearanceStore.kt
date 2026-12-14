package com.flipcash.app.myaccount.internal.appearance

import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Records what the tray asks of the store. [write] holds a [save] open until it is completed. A
 * [discard] puts [settings] back to what is stored, after the save if one is running.
 */
internal class RecordingAppearanceStore : AppearanceStore {
    override val settings = MutableStateFlow<AppearanceSettings?>(AppearanceSettings())
    override val canSave = MutableStateFlow(false)
    override val saving = MutableStateFlow(false)
    var saveSucceeds = true
    var write: CompletableDeferred<Boolean>? = null
    val previews = mutableListOf<AppearanceSettings>()
    var saves = 0
    var discards = 0
    private var stored = AppearanceSettings()
    private var discarded = false

    override suspend fun load(): AppearanceSettings = AppearanceSettings()

    override fun preview(draft: AppearanceSettings) {
        previews += draft
        settings.value = draft
        canSave.value = draft != stored
    }

    override fun discard() {
        discards++
        if (saving.value) discarded = true else revert()
    }

    override suspend fun save(): Boolean {
        saves++
        saving.value = true
        discarded = false
        canSave.value = false
        val saved = write?.await() ?: saveSucceeds
        saving.value = false
        if (saved) stored = settings.value ?: stored
        canSave.value = !saved
        if (discarded) revert()
        return saved
    }

    private fun revert() {
        settings.value = stored
        canSave.value = false
    }
}
