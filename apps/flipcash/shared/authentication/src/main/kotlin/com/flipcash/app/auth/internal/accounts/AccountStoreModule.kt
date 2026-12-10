package com.flipcash.app.auth.internal.accounts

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
        ): AccountStore = BlockStoreAccountStore(listOf(blockStore, systemAccount))
    }
}
