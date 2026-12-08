package com.flipcash.app.tokens

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.PushAskOrigin
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Replaces the "notify me when complete" ask that used to live on the Processing screen. Fast
 * completions skip that screen, so after one succeeds the app asks once, ever, whether the user
 * wants to hear about transactions that finish while they are away.
 *
 * A flow requests the prompt from its exit via [request]. That sets [pending] rather than emitting
 * an event, so the request survives until the app-level host is there to take it. The host
 * [consume]s it, checks the live permission state (which needs a composition) and calls
 * [markShown] when it presents.
 *
 * While the Access Key prompt is due or showing, and for Add Money while the account owes a backup,
 * the ask is dropped, not queued (spec B2, B5): the host checks [allowsAsk] when it takes the request,
 * and processing screens hide their notify button on [observeAllowsAsk].
 */
@Singleton
class TransactionNotificationPrompt internal constructor(
    private val store: ShownStore,
    private val backup: AccessKeyBackupCoordinator? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        backup: AccessKeyBackupCoordinator,
    ) : this(DataStoreShownStore(context), backup)

    private val _pending = MutableStateFlow<PushAskOrigin?>(null)

    /** The origin of the request waiting for the host, or null when there is none. */
    val pending: StateFlow<PushAskOrigin?> = _pending.asStateFlow()

    /** Asks the host to consider showing the explainer. */
    fun request(origin: PushAskOrigin = PushAskOrigin.Transaction) {
        _pending.value = origin
    }

    /** Clears [pending] and returns its origin; the host calls this when it takes the request. */
    fun consume(): PushAskOrigin? = _pending.getAndUpdate { null }

    /** Whether a push ask from [origin] may show right now (B2, B5). */
    fun allowsAsk(origin: PushAskOrigin): Boolean =
        backup?.state?.value?.allowsPushAsk(origin) ?: true

    /** [allowsAsk] as it changes, for screens that show their own notify button. */
    fun observeAllowsAsk(origin: PushAskOrigin): Flow<Boolean> =
        backup?.state?.map { it.allowsPushAsk(origin) }?.distinctUntilChanged() ?: flowOf(true)

    /**
     * Takes the pending request and decides whether the host presents the explainer for it: the
     * gate allows it, it was never shown, and [permissionNotRequested] says the OS has not been
     * asked. Returns the origin after marking the explainer shown, or null to drop the request.
     */
    suspend fun claim(permissionNotRequested: () -> Boolean): PushAskOrigin? {
        // Consumed before the gate check so a held-back ask is dropped, not queued (spec B2, B5).
        val origin = consume() ?: return null
        if (!allowsAsk(origin)) return null
        if (hasBeenShown() || !permissionNotRequested()) return null
        // The Access Key prompt can become due while the shown flag loads: check the gate again.
        if (!allowsAsk(origin)) return null
        markShown()
        return origin
    }

    suspend fun hasBeenShown(): Boolean = store.shown()

    /** Persists that the explainer was presented. "Not Now" counts; it is never shown again. */
    suspend fun markShown() = store.markShown()

    internal interface ShownStore {
        suspend fun shown(): Boolean
        suspend fun markShown()
    }
}

/** Provided at the app level so flow screens can request the prompt on exit. */
val LocalTransactionNotificationPrompt = staticCompositionLocalOf<TransactionNotificationPrompt> {
    error("No TransactionNotificationPrompt provided")
}

private val Context.notificationPromptDataStore by preferencesDataStore(name = "transaction-notification-prompt")

private val SHOWN_KEY = booleanPreferencesKey("explainer_shown")

internal class DataStoreShownStore(
    private val dataStore: DataStore<Preferences>,
    private val freshInstallMarker: File,
) : TransactionNotificationPrompt.ShownStore {

    constructor(context: Context) : this(
        dataStore = context.notificationPromptDataStore,
        freshInstallMarker = File(context.noBackupFilesDir, "transaction-notification-prompt-initialized"),
    )

    private val freshInstallCheck = Mutex()
    private var checkedFreshInstall = false

    /**
     * Clears what a restored backup brought along on a fresh install: "shown" on the old device
     * says nothing about this one. The marker lives in noBackupFilesDir, so it is missing exactly
     * when the install is new.
     */
    private suspend fun clearIfFreshInstall() = freshInstallCheck.withLock {
        if (checkedFreshInstall) return@withLock
        if (!freshInstallMarker.exists()) {
            dataStore.edit { it.clear() }
            freshInstallMarker.createNewFile()
        }
        checkedFreshInstall = true
    }

    override suspend fun shown(): Boolean {
        clearIfFreshInstall()
        return dataStore.data.map { it[SHOWN_KEY] ?: false }.first()
    }

    override suspend fun markShown() {
        clearIfFreshInstall()
        dataStore.edit { it[SHOWN_KEY] = true }
    }
}
