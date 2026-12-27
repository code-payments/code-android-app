package com.flipcash.app.balance.internal

import androidx.lifecycle.viewModelScope
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.WalletRevealCoordinator
import com.flipcash.app.tokens.WithdrawEntry
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.transactionhistory.ActivityFeedCoordinator
import com.flipcash.shared.transactionhistory.ProcessingWithdrawal
import com.flipcash.shared.transactionhistory.TransactionRouter
import com.getcode.solana.keys.Mint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart

/** Hilt entry point for the shared [WalletViewModel]. */
@HiltViewModel
internal class HiltWalletViewModel @Inject constructor(
    userManager: UserManager,
    userFlags: UserFlagsCoordinator,
    dispatchers: DispatcherProvider,
    purchaseMethodController: PurchaseMethodController,
    analytics: FlipcashAnalytics,
    feedCoordinator: ActivityFeedCoordinator,
    tokenCoordinator: TokenCoordinator,
    walletReveal: WalletRevealCoordinator,
    transactionRouter: TransactionRouter,
    private val withdrawals: WithdrawSubmission,
    withdrawEntry: Flow<@JvmSuppressWildcards WithdrawEntry>,
) : WalletViewModel(
    userManager = userManager,
    userFlags = userFlags,
    dispatchers = dispatchers,
    purchaseMethodController = purchaseMethodController,
    analytics = analytics,
    feedCoordinator = feedCoordinator,
    tokenCoordinator = tokenCoordinator,
    walletReveal = walletReveal,
    transactionRouter = transactionRouter,
) {
    fun showingProcessing(startedAtMillis: Long) = withdrawals.showingProcessing(startedAtMillis)

    init {
        // The Dollars logo is whatever the token cache holds for the Dollars mint: Token.usdf is a constant with no image.
        val dollarsImage = tokenCoordinator.observeTokenCache()
            .map { cache -> cache[Mint.usdf]?.imageUrl?.takeIf { it.isNotBlank() } }
            .distinctUntilChanged()
            .onStart { emit(null) }
        combine(withdrawals.unresolved, dollarsImage) { unresolved, image ->
            unresolved?.let { item ->
                ProcessingWithdrawal(
                    amount = item.amount,
                    startedAt = item.startedAtMillis.takeIf { it > 0L }?.let(Instant::fromEpochMilliseconds),
                    dollarsImage = image,
                )
            }
        }
            .flowOn(dispatchers.Default)
            .onEach { dispatchEvent(Event.OnProcessingWithdrawalChanged(it)) }
            .launchIn(viewModelScope)

        withdrawEntry
            .flowOn(dispatchers.Default)
            .onEach { dispatchEvent(Event.OnWithdrawEntryChanged(it)) }
            .launchIn(viewModelScope)
    }
}
