package com.flipcash.shared.payments.withdrawal

/** What the apps can actually send for an amount, as opposed to the raw arithmetic of [WithdrawalPlan]. */
enum class ExecutableStatus { OverCeiling, BelowMinimum, PreflightFailed, Ok }

/** Why a plan that fits the ceiling still cannot start. Nothing was converted when it fails. */
sealed interface PreflightFailure {
    /** A conversion in the plan sells under one minor unit, which the server refuses. */
    data class LegBelowMinimum(
        val source: String,
        val soldMicros: Long,
        val minimumMicros: Long,
    ) : PreflightFailure
}

/**
 * A withdrawal amount planned over the balances the apps can send. [plan] covers the eligible
 * balances only; [excludedSources] lists the rest, sorted by id.
 * [legs], [grossMicros], [conversionFeeMicros], [sendMicros] and [receiveMicros] are empty or null unless [status]
 * is [ExecutableStatus.Ok], and [failure] is set only for [ExecutableStatus.PreflightFailed].
 */
data class ExecutableWithdrawalPlan(
    val plan: WithdrawalPlan,
    val status: ExecutableStatus,
    val excludedSources: List<String>,
    val failure: PreflightFailure?,
) {
    val amountMicros: Long get() = plan.amountMicros
    val ceilingMicros: Long get() = plan.ceilingMicros
    val moneyState: WithdrawalMoneyState get() = plan.moneyState
    val minMicros: Long get() = plan.minMicros

    private val ok: Boolean get() = status == ExecutableStatus.Ok
    val legs: List<WithdrawalLeg> get() = if (ok) plan.legs else emptyList()
    val grossMicros: Long? get() = if (ok) plan.grossMicros else null
    val conversionFeeMicros: Long? get() = if (ok) plan.conversionFeeMicros else null
    val receiveMicros: Long? get() = if (ok) plan.receiveMicros else null
    val sendMicros: Long? get() = if (ok) plan.sendMicros else null

    /** The plan in the quarks it signs. Set by [WithdrawalPricing] on an ok plan, null otherwise. */
    val signed: WithdrawalSignedFigures? get() = if (ok) plan.signed else null

    /** Dollars alone fund it (3.1, 3.2). False unless [status] is ok. */
    val isDollarsOnly: Boolean get() = ok && plan.isDollarsOnly

    /** Sells at least one other currency (3.3, 3.4). False unless [status] is ok. */
    val isMixed: Boolean get() = ok && !plan.isDollarsOnly
}
