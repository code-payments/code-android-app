package com.flipcash.app.core.backup

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

private val Context.pushPromptDataStore by preferencesDataStore(name = "push-prompts")

private val FIRST_MESSAGE_ASK_DONE = booleanPreferencesKey("first_message_push_ask_done")
private val DENIED_AT = longPreferencesKey("push_denied_at")
private val DISMISSED_AT = longPreferencesKey("push_bar_dismissed_at")

/**
 * Keeps the push prompt state per install. A restored backup brings the preferences file to a new
 * device, so a marker in `noBackupFilesDir` (missing exactly on a fresh install) clears what the
 * old device recorded before the first read.
 */
class DataStorePushPromptStore(
    private val dataStore: DataStore<Preferences>,
    private val freshInstallMarker: File,
) : PushPromptStore {

    constructor(context: Context) : this(
        dataStore = context.pushPromptDataStore,
        freshInstallMarker = File(context.noBackupFilesDir, "push-prompts-initialized"),
    )

    private val freshInstallCheck = Mutex()
    private var checkedFreshInstall = false

    private suspend fun clearIfFreshInstall() = freshInstallCheck.withLock {
        if (checkedFreshInstall) return@withLock
        if (!freshInstallMarker.exists()) {
            dataStore.edit { it.clear() }
            freshInstallMarker.createNewFile()
        }
        checkedFreshInstall = true
    }

    private suspend fun <T> read(key: Preferences.Key<T>): T? {
        clearIfFreshInstall()
        return dataStore.data.map { it[key] }.first()
    }

    private suspend fun <T> write(key: Preferences.Key<T>, value: T) {
        clearIfFreshInstall()
        dataStore.edit { it[key] = value }
    }

    override suspend fun firstMessageAskDone(): Boolean = read(FIRST_MESSAGE_ASK_DONE) ?: false
    override suspend fun markFirstMessageAskDone() = write(FIRST_MESSAGE_ASK_DONE, true)

    override suspend fun deniedAt(): Long? = read(DENIED_AT)
    override suspend fun setDeniedAt(time: Long) = write(DENIED_AT, time)

    override suspend fun dismissedAt(): Long? = read(DISMISSED_AT)
    override suspend fun setDismissedAt(time: Long) = write(DISMISSED_AT, time)

    override suspend fun reset() {
        clearIfFreshInstall()
        dataStore.edit { it.clear() }
    }
}
