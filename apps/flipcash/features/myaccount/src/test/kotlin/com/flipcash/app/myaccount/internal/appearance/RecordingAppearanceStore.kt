package com.flipcash.app.myaccount.internal.appearance

import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

/** Records what the tray asks of the store. [write] holds a [save] open until it is completed. */
internal class RecordingAppearanceStore : AppearanceStore {
    override val settings = MutableStateFlow<AppearanceSettings?>(AppearanceSettings())
    override val canSave = MutableStateFlow(false)
    var saveSucceeds = true
    var write: CompletableDeferred<Boolean>? = null
    val previews = mutableListOf<AppearanceSettings>()
    var saves = 0
    var discards = 0

    override suspend fun load(): AppearanceSettings = AppearanceSettings()

    override fun preview(draft: AppearanceSettings) {
        previews += draft
        settings.value = draft
        canSave.value = draft != AppearanceSettings()
    }

    override fun discard() {
        discards++
    }

    override suspend fun save(): Boolean {
        saves++
        canSave.value = false
        val saved = write?.await() ?: saveSucceeds
        canSave.value = !saved
        return saved
    }
}
