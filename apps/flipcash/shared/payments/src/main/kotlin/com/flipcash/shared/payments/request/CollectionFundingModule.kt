package com.flipcash.shared.payments.request

import com.flipcash.app.core.backup.AccessKeyPendingTopUps
import com.flipcash.app.onramp.CoinbaseOrders
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal abstract class CollectionFundingModule {

    @Binds
    @Singleton
    abstract fun bindCollectionFundingStore(impl: DataStoreCollectionFundingStore): CollectionFundingStore

    companion object {
        /** The Access Key prompt waits on a pending top-up record whose request is still open. */
        @Provides
        @Singleton
        fun provideAccessKeyPendingTopUps(
            store: CollectionFundingStore,
            standing: PaymentRequestStanding,
            orders: CoinbaseOrders,
        ): AccessKeyPendingTopUps =
            OpenRequestPendingTopUps(store, standing = standing::of, orderFailed = orders::hasFailed)
    }
}
