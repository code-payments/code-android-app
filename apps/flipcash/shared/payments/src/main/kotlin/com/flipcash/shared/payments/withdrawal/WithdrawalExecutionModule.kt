package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.WithdrawEntry
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

@Module
@InstallIn(SingletonComponent::class)
internal abstract class WithdrawalExecutionModule {

    @Binds
    @Singleton
    abstract fun bindWithdrawalStore(impl: DataStoreWithdrawalStore): WithdrawalStore

    @Binds
    abstract fun bindWithdrawalTransport(impl: OpenCodeWithdrawalTransport): WithdrawalTransport

    @Binds
    abstract fun bindWithdrawalPause(impl: DelayingWithdrawalPause): WithdrawalPause

    @Binds
    abstract fun bindWithdrawalClock(impl: SystemWithdrawalClock): WithdrawalClock

    companion object {
        @Provides
        fun withdrawEntry(funding: WithdrawalFunding, withdrawals: WithdrawSubmission): Flow<WithdrawEntry> =
            observeWithdrawEntry(funding, withdrawals)
    }
}
