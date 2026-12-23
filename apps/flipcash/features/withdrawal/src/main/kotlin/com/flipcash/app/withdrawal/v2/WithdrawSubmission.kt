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
import javax.inject.Inject

/**
 * Withdraw v2's entry to [WithdrawalExecutor]. Reports each withdrawal's outcome to the shipped
 * `Withdrawal` event once (Q32): only the call that settled it reports, so a resume or a second
 * Check Status after the outcome doesn't report it again. A pending outcome reports nothing.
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
    ): WithdrawalOutcome = executor.submit(authorization, owner, swipedAtMillis).also(::report)

    /** Check Status, and the read on returning to the app. Never submits. See [WithdrawalExecutor.status]. */
    suspend fun checkStatus(owner: AccountCluster): WithdrawalOutcome = executor.status(owner).also(::report)

    /** What is kept for [owner]. See [WithdrawalExecutor.kept]. */
    suspend fun kept(owner: AccountCluster): StoredWithdrawal = executor.kept(owner)

    private fun report(outcome: WithdrawalOutcome) {
        when (outcome) {
            is WithdrawalOutcome.Sent -> if (outcome.firstReport) {
                analytics.track(TransferEvents.withdrawal(AnalyticsState.SUCCESS, outcome.amount.analytics, null))
            }
            is WithdrawalOutcome.Failed -> if (outcome.firstReport) {
                analytics.track(
                    TransferEvents.withdrawal(AnalyticsState.FAILURE, outcome.amount.analytics, outcome.cause?.analytics),
                )
            }
            is WithdrawalOutcome.Pending, WithdrawalOutcome.Idle -> Unit
        }
    }
}
