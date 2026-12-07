package com.flipcash.shared.payments.request

import com.flipcash.app.core.backup.AccessKeyPendingTopUps
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal abstract class CollectionFundingModule {

    @Binds
    @Singleton
    abstract fun bindCollectionFundingStore(impl: DataStoreCollectionFundingStore): CollectionFundingStore

    /** The Access Key prompt waits on a pending top-up record, which this store keeps. */
    @Binds
    @Singleton
    abstract fun bindAccessKeyPendingTopUps(impl: DataStoreCollectionFundingStore): AccessKeyPendingTopUps
}
