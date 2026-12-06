package com.flipcash.app.auth.internal.accounts

import com.flipcash.app.auth.internal.credentials.PassphraseCredentialManager
import com.flipcash.app.core.backup.AccessKeyBackupRecord
import com.flipcash.app.core.backup.AccessKeyBackupStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/** Keeps each account's Access Key backup record in the credential store, beside its onboarding markers. */
internal class CredentialAccessKeyBackupStore(
    private val credentials: PassphraseCredentialManager,
) : AccessKeyBackupStore {
    override suspend fun read(owner: String): AccessKeyBackupRecord? =
        credentials.readAccessKeyBackup(owner)

    override suspend fun write(owner: String, record: AccessKeyBackupRecord) =
        credentials.writeAccessKeyBackup(owner, record)

    override suspend fun overwrite(owner: String, record: AccessKeyBackupRecord) =
        credentials.writeAccessKeyBackup(owner, record, force = true)
}

@Module
@InstallIn(SingletonComponent::class)
internal object AccessKeyBackupModule {
    @Provides
    @Singleton
    fun provideAccessKeyBackupStore(credentials: PassphraseCredentialManager): AccessKeyBackupStore =
        CredentialAccessKeyBackupStore(credentials)
}
