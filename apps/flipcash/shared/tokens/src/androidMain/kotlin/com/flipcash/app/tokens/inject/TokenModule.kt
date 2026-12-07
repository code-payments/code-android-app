package com.flipcash.app.tokens.inject

import com.flipcash.app.tokens.ApplicationScope
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.core.ReservesBalanceProvider
import com.flipcash.app.tokens.core.TotalBalanceProvider
import com.flipcash.libs.coroutines.DispatcherProvider
import com.getcode.opencode.providers.SessionListener
import com.getcode.opencode.providers.TokenMetadataProvider
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class TokenModule {

    @Multibinds
    abstract fun sessionListeners(): Set<SessionListener>

    @Binds
    abstract fun bindTokenMetadataProvider(
        coordinator: TokenCoordinator
    ): TokenMetadataProvider

    @Binds
    @IntoSet
    abstract fun bindSessionListener(
        coordinator: TokenCoordinator
    ): SessionListener

    @Binds
    abstract fun bindReservesBalanceProvider(
        coordinator: TokenCoordinator
    ): ReservesBalanceProvider

    @Binds
    abstract fun bindTotalBalanceProvider(
        coordinator: TokenCoordinator
    ): TotalBalanceProvider

    companion object {
        /** One scope for the process; a failure in one collector doesn't cancel the others. */
        @Provides
        @Singleton
        @ApplicationScope
        fun provideApplicationScope(dispatchers: DispatcherProvider): CoroutineScope =
            CoroutineScope(SupervisorJob() + dispatchers.Default)
    }
}