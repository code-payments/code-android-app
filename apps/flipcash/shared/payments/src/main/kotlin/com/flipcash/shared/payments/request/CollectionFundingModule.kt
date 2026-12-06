package com.flipcash.shared.payments.request

import com.flipcash.app.core.backup.AccessKeyHoldStore
import com.flipcash.app.core.backup.AccessKeyTopUpCheck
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

    /** The Access Key prompt's holds live beside the pending top-ups they wait on. */
    @Binds
    @Singleton
    abstract fun bindAccessKeyHoldStore(impl: DataStoreCollectionFundingStore): AccessKeyHoldStore

    /** A hold asks at each resolve attempt whether the top-up it waits on landed or failed. */
    @Binds
    @Singleton
    abstract fun bindAccessKeyTopUpCheck(impl: KeptTopUpCheck): AccessKeyTopUpCheck
}
