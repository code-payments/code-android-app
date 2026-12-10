package com.flipcash.app.auth.internal.accounts

import com.flipcash.shared.authentication.BuildConfig
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AccountStoreModule {

    @Binds
    @Singleton
    abstract fun bindBlockStoreBytes(impl: PlayBlockStoreBytes): BlockStoreBytes

    companion object {
        /**
         * Block Store survives uninstall when Backup is on; the system account survives Clear
         * storage, which deletes Block Store's entry. The list is kept in both.
         */
        @Provides
        @Singleton
        fun provideAccountStore(
            blockStore: BlockStoreBytes,
            systemAccount: SystemAccountBytes,
        ): AccountStore =
            BlockStoreAccountStore(listOfNotNull(blockStore, systemAccountCopy(systemAccount)))

        /**
         * The system account's copy, in release builds only. Android lets any app signed with the
         * same key read the account's data, and debug and benchmark builds are signed with the
         * contributors keystore committed to this repo.
         *
         * The copy is plaintext. To encrypt it, wrap [systemAccount] here in a [BlockStoreBytes]
         * that seals on write and opens on read. The key can't come from Keystore, because Clear
         * storage deletes the app's Keystore keys too. Reads must still accept today's plaintext.
         */
        private fun systemAccountCopy(systemAccount: SystemAccountBytes): BlockStoreBytes? =
            systemAccount.takeUnless { BuildConfig.DEBUG }
    }
}
