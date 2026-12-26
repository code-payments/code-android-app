package com.flipcash.shared.payments.withdrawal

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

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
}
