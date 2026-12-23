package com.flipcash.app.withdrawal.v2

import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.shared.payments.withdrawal.StoredWithdrawal
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalExecutor
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.getcode.opencode.model.accounts.AccountCluster
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Withdraw v2's entry to [WithdrawalExecutor]. Reports each withdrawal's outcome to the shipped
 * `Withdrawal` event once (Q32), and acknowledges it only after that, so an outcome whose caller was
 * cancelled or killed first is reported by the next call that returns it. A pending outcome reports nothing.
 */
class WithdrawSubmission @Inject constructor(
    private val executor: WithdrawalExecutor,
    private val analytics: FlipcashAnalytics,
) {
    /** The swipe. See [WithdrawalExecutor.submit]. */
    suspend fun submit(
        authorization: WithdrawalAuthorization,
        owner: AccountCluster,
        swipedAtMillis: Long,
    ): WithdrawalOutcome = executor.submit(authorization, owner, swipedAtMillis).also { report(owner, it) }

    /** Check Status for the withdrawal on [authorizationId]. Never submits. See [WithdrawalExecutor.status]. */
    suspend fun checkStatus(owner: AccountCluster, authorizationId: String): WithdrawalOutcome =
        executor.status(owner, authorizationId).also { report(owner, it) }

    /** The read on returning to the app. Never submits. See [WithdrawalExecutor.reconcile]. */
    suspend fun reconcile(owner: AccountCluster): WithdrawalOutcome =
        executor.reconcile(owner).also { report(owner, it) }

    /**
     * The screen calls this once it shows [outcome]. Until then [reconcile] returns it again, so a process
     * that dies between the report and the screen doesn't lose the receipt.
     */
    suspend fun seen(owner: AccountCluster, outcome: WithdrawalOutcome) {
        when (outcome) {
            is WithdrawalOutcome.Sent -> executor.seen(owner, outcome.receipt.authorizationId, outcome.startedAtMillis)
            is WithdrawalOutcome.Failed -> executor.seen(owner, outcome.authorizationId, outcome.startedAtMillis)
            is WithdrawalOutcome.Pending, WithdrawalOutcome.Idle -> Unit
        }
    }

    /** What is kept for [owner]. See [WithdrawalExecutor.kept]. */
    suspend fun kept(owner: AccountCluster): StoredWithdrawal = executor.kept(owner)

    private suspend fun report(owner: AccountCluster, outcome: WithdrawalOutcome) {
        when (outcome) {
            is WithdrawalOutcome.Sent -> if (outcome.firstReport) {
                acknowledge(owner, outcome.receipt.authorizationId, outcome.startedAtMillis) {
                    analytics.track(TransferEvents.withdrawal(AnalyticsState.SUCCESS, outcome.amount.analytics, null))
                }
            }
            is WithdrawalOutcome.Failed -> if (outcome.firstReport) {
                acknowledge(owner, outcome.authorizationId, outcome.startedAtMillis) {
                    analytics.track(
                        TransferEvents.withdrawal(AnalyticsState.FAILURE, outcome.amount.analytics, outcome.cause?.analytics),
                    )
                }
            }
            is WithdrawalOutcome.Pending, WithdrawalOutcome.Idle -> Unit
        }
    }

    /** Runs to the end even when the caller is cancelled: the outcome is in hand and only has to be kept as taken. */
    private suspend fun acknowledge(owner: AccountCluster, authorizationId: String, startedAtMillis: Long, consume: () -> Unit) {
        withContext(NonCancellable) { executor.acknowledge(owner, authorizationId, startedAtMillis, consume) }
    }
}
