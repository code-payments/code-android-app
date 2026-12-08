package com.flipcash.app.auth.internal.credentials

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.flipcash.app.auth.internal.accounts.AccountStore
import com.flipcash.app.auth.internal.accounts.AccountStoreMigration
import com.flipcash.app.core.backup.AccessKeyBackupPolicy
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.core.ID
import com.getcode.utils.base58
import com.getcode.utils.encodeBase64
import com.flipcash.libs.coroutines.DispatcherProvider
import com.getcode.vendor.Base58
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PassphraseCredentialManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountController: AccountController,
    private val userManager: UserManager,
    private val accountStore: AccountStore,
    private val dispatchers: DispatcherProvider,
) {
    companion object {
        private val temporaryEntropyKey = stringPreferencesKey("temporaryEntropy")
        private val temporaryUserIdKey = stringPreferencesKey("temporaryUserId")
        private fun seenAccessKeyKey(accountId: String) = booleanPreferencesKey("${accountId}_seenAccessKey")
        private val selectedAccountIdKey = stringPreferencesKey("selectedAccount")
        private fun entropyKey(accountId: String) = stringPreferencesKey("${accountId}_entropy")
        private fun userIdKey(entropy: String) = stringPreferencesKey("${entropy}_userId")
        private fun isUnregisteredKey(accountId: String) =
            booleanPreferencesKey("${accountId}_unregistered")
        private fun completedOnboardingKey(accountId: String) =
            booleanPreferencesKey("${accountId}_completedOnboarding")
        private fun groupMoneyOnboardingKey(accountId: String) =
            booleanPreferencesKey("${accountId}_groupMoneyOnboarding")

        /** The account's [AccessKeyBackupRecord]. Not `seenAccessKey`, which only resumes onboarding. */
        private fun accessKeyBackupKey(accountId: String) =
            stringPreferencesKey("${accountId}_accessKeyBackup")
    }

    private val dataScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.IO)

    private val storage = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler(
            produceNewData = { emptyPreferences() }
        ),
        migrations = listOf(),
        scope = dataScope,
        produceFile = { context.preferencesDataStoreFile("credentials") }
    )

    /**
     * @param groupMoney the Group Money onboarding gate as read at the Create tap. Stored with the
     * account so a relaunch mid-sign-up resumes in the same onboarding even if the gate has moved.
     */
    suspend fun createAccount(groupMoney: Boolean = false): Result<String> {
        // Setup as new
        val seedB64 = Ed25519.createSeed16().encodeBase64()
        userManager.establish(seedB64)
        storage.edit { preferences ->
            preferences[temporaryEntropyKey] = seedB64
        }

        // Seed is retrieved internally via userManager state
        val backendResult = accountController.createAccount()
        if (backendResult.isFailure) {
            return Result.failure(
                Throwable(
                    backendResult.exceptionOrNull() ?: Throwable("Backend verification failed")
                )
            )
        }

        val userId = backendResult.getOrNull()

        if (userId == null) {
            return Result.failure(Throwable("No user id returned"))
        }

        storage.edit { preferences ->
            preferences[temporaryUserIdKey] = userId.base58
            preferences[completedOnboardingKey(userId.base58)] = false
            preferences[groupMoneyOnboardingKey(userId.base58)] = groupMoney
            // A Group Money account has no Access Key step in onboarding, so it owes a backup from
            // the start. Other accounts store nothing, which reads as backed up.
            if (groupMoney) {
                preferences[accessKeyBackupKey(userId.base58)] = AccessKeyBackupRecord.Required.storedValue
            }
        }

        updateUserManager(userId, AuthState.Onboarding(AuthState.ResumePoint.AccessKey))

        return Result.success(seedB64)
    }

    suspend fun onUserAccessKeySeen(): Result<Unit> {
        storage.edit { prefs ->
            val userId = prefs[temporaryUserIdKey] ?: prefs[selectedAccountIdKey]
            if (userId != null) {
                prefs[seenAccessKeyKey(userId)] = true
            }
        }

        return Result.success(Unit)
    }

    suspend fun hasSeenAccessKey(): Boolean {
        val tempUserId = storage.data.map { it[temporaryUserIdKey] }.firstOrNull()
        if (tempUserId != null) {
            return storage.data.map { it[seenAccessKeyKey(tempUserId)] }.firstOrNull() ?: false
        }
        // Temporary keys cleared by onAccountPurchased — check selected account.
        // Default to true so existing production users (who never had this flag) aren't affected.
        val selectedId = storage.data.map { it[selectedAccountIdKey] }.firstOrNull()
            ?: return true
        return storage.data.map { it[seenAccessKeyKey(selectedId)] }.firstOrNull() ?: true
    }

    suspend fun markOnboardingCompleted() {
        val accountId = storage.data.map { it[selectedAccountIdKey] }.firstOrNull()
            ?: storage.data.map { it[temporaryUserIdKey] }.firstOrNull()
            ?: return
        storage.edit { it[completedOnboardingKey(accountId)] = true }
    }

    suspend fun hasCompletedOnboarding(): Boolean {
        val accountId = storage.data.map { it[selectedAccountIdKey] }.firstOrNull()
            ?: storage.data.map { it[temporaryUserIdKey] }.firstOrNull()
            ?: return true
        // Default true for backward compat — existing users who upgraded never had this flag.
        return storage.data.map { it[completedOnboardingKey(accountId)] }.firstOrNull() ?: true
    }

    /**
     * Whether the account was created through the Group Money onboarding. False for an account
     * created on another device, restored from a key, or created before this was recorded.
     */
    suspend fun startedInGroupMoneyOnboarding(): Boolean {
        val accountId = storage.data.map { it[selectedAccountIdKey] }.firstOrNull()
            ?: storage.data.map { it[temporaryUserIdKey] }.firstOrNull()
            ?: return false
        return storage.data.map { it[groupMoneyOnboardingKey(accountId)] }.firstOrNull() ?: false
    }

    /**
     * [accountId]'s Access Key backup record, after the one-time upgrade migration: an account that
     * started in Group Money and has nothing stored owes a backup. Null reads as backed up.
     *
     * The Group Money marker outlives onboarding here, so this also catches an upgraded account
     * that already finished onboarding.
     */
    suspend fun readAccessKeyBackup(accountId: String): AccessKeyBackupRecord? {
        var result: AccessKeyBackupRecord? = null
        storage.edit { preferences ->
            val stored = AccessKeyBackupRecord.fromStored(preferences[accessKeyBackupKey(accountId)])
            val startedInGroupMoney = preferences[groupMoneyOnboardingKey(accountId)] ?: false
            val migrated = AccessKeyBackupPolicy.migrated(stored, startedInGroupMoney)
            if (migrated != null && migrated != stored) {
                preferences[accessKeyBackupKey(accountId)] = migrated.storedValue
            }
            result = migrated
        }
        return result
    }

    /** Stores [record] for [accountId]. A backed-up account never goes back, unless [force]. */
    suspend fun writeAccessKeyBackup(accountId: String, record: AccessKeyBackupRecord, force: Boolean = false) {
        storage.edit { preferences ->
            val current = AccessKeyBackupRecord.fromStored(preferences[accessKeyBackupKey(accountId)])
            if (!force && current == AccessKeyBackupRecord.BackedUp) return@edit
            preferences[accessKeyBackupKey(accountId)] = record.storedValue
        }
    }

    suspend fun presentSaveOption(): Result<AccountMetadata> {
        val tempUserId = storage.data.map { it[temporaryUserIdKey] }.firstOrNull()
        val entropy = storage.data.map { it[temporaryEntropyKey] }.firstOrNull()

        if (tempUserId == null) {
            // A registration that needs no purchase runs onAccountPurchased during createAccount,
            // which removes the temporary keys and selects the account. Save that account instead.
            val selected = getSelectedMetadata()
                ?: return Result.failure(Throwable("No user id found"))
            accountStore.upsert(selected.entropy)
            return Result.success(selected)
        }

        if (entropy == null) {
            return Result.failure(Throwable("No entropy found"))
        }

        val accountId = Base58.decode(tempUserId).toList()

        accountStore.upsert(entropy)

        // Store metadata
        val metadata = AccountMetadata.createFromId(accountId, entropy, isUnregistered = true)
        storeMetadata(metadata, isSelected = false)

        return Result.success(metadata)
    }

    suspend fun onAccountPurchased(): Result<AccountMetadata> {
        val tempUserId = storage.data.map { it[temporaryUserIdKey] }.firstOrNull()
        val entropy = storage.data.map { it[temporaryEntropyKey] }.firstOrNull().orEmpty()

        val accountId = runCatching { Base58.decode(tempUserId.orEmpty()).toList() }.getOrNull()

        if (accountId == null) {
            return Result.failure(Throwable("No user id found"))
        }

        // remove temporary states; persist seenAccessKey as false for the
        // selected account so a restart before the access-key screen resumes there
        val seenAccessKey = storage.data.map { it[seenAccessKeyKey(accountId.base58)] }.firstOrNull() ?: false
        storage.edit {
            it.remove(temporaryEntropyKey)
            it.remove(temporaryUserIdKey)
            it[seenAccessKeyKey(accountId.base58)] = seenAccessKey
        }

        // Store metadata
        val metadata = AccountMetadata.createFromId(accountId, entropy, isUnregistered = false)
        storeMetadata(metadata, isSelected = true)

        return Result.success(metadata)
    }

    suspend fun lookup(): LookupResult {
        AccountStoreMigration.run(accountStore) {
            val selected = storage.data.map { it[selectedAccountIdKey] }.firstOrNull()
                ?: return@run emptyList()
            listOfNotNull(storage.data.map { it[entropyKey(selected)] }.firstOrNull())
        }

        val selectedAccountId =
            storage.data.map { it[selectedAccountIdKey] }.firstOrNull()

        val existingAccount = selectedAccountId?.let { id ->
            storage.data.map { it[entropyKey(id)] }.firstOrNull()
        }

        if (existingAccount != null) {
            return LookupResult.ExistingAccountFound(existingAccount)
        }

        val temporaryAccount = storage.data.map { it[temporaryEntropyKey] }.firstOrNull()
        if (temporaryAccount != null) {
            val entropy = storage.data.map { it[temporaryEntropyKey] }.firstOrNull()
            if (entropy != null) {
                val seenAccessKey =
                    storage.data.map { it[seenAccessKeyKey(temporaryAccount)] }.firstOrNull() ?: false
                val resumePoint = if (seenAccessKey) {
                    AuthState.ResumePoint.PostAccessKey
                } else {
                    AuthState.ResumePoint.AccessKey
                }
                return LookupResult.TemporaryAccountCreated(
                    entropy = entropy,
                    resumePoint = resumePoint
                )
            }
        }

        return LookupResult.NoAccountFound
    }

    /**
     * [fromSelection] gates the local-userId fast path only: a login started from the account list
     * is already known to the backend under this entropy, so the cached id is not re-checked.
     *
     * It does not gate the account-list write. Every successful login records the account, whatever
     * started it. Gating that on [fromSelection] meant a deeplink login — which passes it to skip
     * the fast path — never appeared in the list, so switching accounts after one showed nothing.
     */
    suspend fun login(
        entropy: String,
        fromSelection: Boolean = false,
    ): Result<AccountMetadata> {
        userManager.establish(entropy)
        userManager.set(AuthState.Authenticating)

        val selectedMetadata = getSelectedMetadata()
        if (selectedMetadata != null && selectedMetadata.entropy == entropy) {
            accountStore.upsert(entropy)
            storeMetadata(selectedMetadata, isSelected = true)
            userManager.set(selectedMetadata.id)
            return Result.success(selectedMetadata)
        }

        if (!fromSelection) {
            // Check fallback userId
            val userId = getUserId(entropy)
            if (userId != null) {
                accountStore.upsert(entropy)
                storage.edit { it.remove(userIdKey(entropy)) }

                val metadata = AccountMetadata(userId, entropy, isUnregistered = false)
                storeMetadata(metadata, isSelected = true)
                return Result.success(metadata)
            }
        }

        // Non-existent credential - check with backend
        // Entropy is retrieved internally via userManager state
        val backendResult = accountController.login()
        if (backendResult.isFailure) return Result.failure(
            Throwable(
                backendResult.exceptionOrNull() ?: Throwable("Backend verification failed")
            )
        )

        val userIdBytes = backendResult.getOrNull()!!
        val userIdStr = userIdBytes.base58

        accountStore.upsert(entropy)

        val metadata = AccountMetadata(userIdStr, entropy, isUnregistered = false)
        storeMetadata(metadata, isSelected = true)

        return Result.success(metadata)
    }

    suspend fun logout(): Result<Unit> {
        storage.edit {
            it.remove(selectedAccountIdKey)
            it.remove(temporaryUserIdKey)
            it.remove(temporaryEntropyKey)
        }

        return Result.success(Unit)
    }

    private suspend fun storeMetadata(metadata: AccountMetadata, isSelected: Boolean) {
        storage.edit { preferences ->
            if (isSelected) {
                preferences[selectedAccountIdKey] = metadata._accountId
            }

            preferences[entropyKey(metadata._accountId)] = metadata.entropy

            preferences[isUnregisteredKey(metadata._accountId)] = metadata.isUnregistered
        }
    }

    private suspend fun getMetadata(accountId: String): AccountMetadata? {
        val preferences = storage.data.first()
        val entropy = preferences[entropyKey(accountId)] ?: return null
        val isUnregistered = preferences[isUnregisteredKey(accountId)] ?: false
        return AccountMetadata(accountId, entropy, isUnregistered)
    }

    private suspend fun getUserId(entropy: String): String? {
        return storage.data.map { it[userIdKey(entropy)] }.firstOrNull()
    }

    private suspend fun getSelectedMetadata(): AccountMetadata? {
        val storedData = storage.data.firstOrNull()?.asMap()
        val emptyCheck = storedData.orEmpty().isEmpty()
        if (emptyCheck) return null

        if (storedData.orEmpty()[selectedAccountIdKey] == null) return null

        return storage.data
            .mapNotNull { preferences -> preferences[selectedAccountIdKey] }
            .map { accountId ->
                withContext(dispatchers.IO) {
                    getMetadata(accountId)
                }
            }
            .firstOrNull()
    }

    private fun updateUserManager(userId: ID, state: AuthState) {
        userManager.set(userId)
        userManager.set(state)
    }
}