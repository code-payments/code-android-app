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

    /** The Dollars read at preflight cannot cover the plan's Dollars row. */
    data class DollarsInsufficient(
        val source: String,
        val neededMicros: Long,
        val refreshedMicros: Long,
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

    /**
     * Where "Minimum withdrawal" reads: the smallest whole-minor-unit amount whose send reaches the minimum.
     * Only the raw planner sets it; for [WithdrawalPricing] plans ask [WithdrawalPricing.minAmountMicros].
     */
    val minAmountMicros: Long? get() = plan.minAmountMicros

    /** The plan in the quarks it signs. Set by [WithdrawalPricing] on an ok plan, null otherwise. */
    val signed: WithdrawalSignedFigures? get() = if (ok) plan.signed else null

    /** Dollars alone fund it (3.1, 3.2). False unless [status] is ok. */
    val isDollarsOnly: Boolean get() = ok && plan.isDollarsOnly

    /** Sells at least one other currency (3.3, 3.4). False unless [status] is ok. */
    val isMixed: Boolean get() = ok && !plan.isDollarsOnly
}

/**
 * Plans a withdrawal over what the apps can send, mirroring `executable_cases` in
 * `test-vectors/withdraw_v2.json`. It holds the fiat rules those cases pin; the app plans with
 * [WithdrawalPricing], which applies the same rules to what each sale brings in.
 *
 * - Eligible balances: Dollars at or above the dust floor, every other balance at or above one minor
 *   unit (the server refuses a smaller swap). The ceiling, money state and plan are computed over them
 *   only, so the entry ceiling is what the apps can send.
 * - Status precedence: over the ceiling, then under the minimum, then a failed preflight, else ok.
 * - Preflight runs both checks over the whole plan before any conversion: a conversion under one minor
 *   unit ([PreflightFailure.LegBelowMinimum], checked first), then refreshed Dollars under the plan's
 *   Dollars row ([PreflightFailure.DollarsInsufficient]). A sale is never raised to the minimum or
 *   skipped, and a shortfall is never tolerated.
 */
object WithdrawalExecutablePlanner {

    /** [balances] the apps can send; the rest are [excluded]. */
    fun eligible(
        balances: List<WithdrawalBalance>,
        minorDigits: Int,
        dollarsId: String,
    ): List<WithdrawalBalance> {
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        return balances.filter { isEligible(it, unit, dollarsId) }
    }

    /** Ids of the [balances] that cannot be sent, sorted. */
    fun excluded(
        balances: List<WithdrawalBalance>,
        minorDigits: Int,
        dollarsId: String,
    ): List<String> {
        val unit = WithdrawalPlanner.minorUnitMicros(minorDigits)
        return balances.filterNot { isEligible(it, unit, dollarsId) }.map { it.id }.sorted()
    }

    /**
     * The most that can be entered: [WithdrawalPlanner.ceilingMicros] over the eligible balances.
     */
    fun ceilingMicros(
        minorDigits: Int,
        dollarsId: String,
        balances: List<WithdrawalBalance>,
    ): Long = WithdrawalPlanner.ceilingMicros(minorDigits, dollarsId, eligible(balances, minorDigits, dollarsId))

    fun plan(
        amountMicros: Long,
        minorDigits: Int,
        flatFeeMicros: Long,
        dollarsId: String,
        balances: List<WithdrawalBalance>,
        refreshedDollarsMicros: Long,
    ): ExecutableWithdrawalPlan {
        val live = eligible(balances, minorDigits, dollarsId)
        val excluded = excluded(balances, minorDigits, dollarsId)
        val raw = WithdrawalPlanner.plan(amountMicros, minorDigits, flatFeeMicros, dollarsId, live)
        when (raw.status) {
            WithdrawalStatus.OverCeiling ->
                return ExecutableWithdrawalPlan(raw, ExecutableStatus.OverCeiling, excluded, null)
            WithdrawalStatus.BelowMinimum ->
                return ExecutableWithdrawalPlan(raw, ExecutableStatus.BelowMinimum, excluded, null)
            WithdrawalStatus.Ok -> Unit
        }
        val failure = preflight(raw, minorDigits, refreshedDollarsMicros, dollarsId)
        return ExecutableWithdrawalPlan(
            plan = raw,
            status = if (failure == null) ExecutableStatus.Ok else ExecutableStatus.PreflightFailed,
            excludedSources = excluded,
            failure = failure,
        )
    }

    /** The first reason [plan] cannot start, or null. Pure; the refreshed read itself belongs to the sender. */
    fun preflight(
        plan: WithdrawalPlan,
        minorDigits: Int,
        refreshedDollarsMicros: Long,
        dollarsId: String,
    ): PreflightFailure? {
        WithdrawalMinimumTransfer.legsBelowMinimum(plan, minorDigits).firstOrNull()?.let {
            return PreflightFailure.LegBelowMinimum(
                source = it.source,
                soldMicros = it.soldMicros,
                minimumMicros = WithdrawalMinimumTransfer.minimumMicros(minorDigits),
            )
        }
        val needed = plan.legs.firstOrNull { it.source == dollarsId }?.soldMicros ?: return null
        if (refreshedDollarsMicros < needed) {
            return PreflightFailure.DollarsInsufficient(dollarsId, needed, refreshedDollarsMicros)
        }
        return null
    }

    private fun isEligible(balance: WithdrawalBalance, unit: Long, dollarsId: String): Boolean =
        if (balance.id == dollarsId) {
            !WithdrawalPlanner.isDust(balance.fiatMicros, unit)
        } else {
            balance.fiatMicros >= unit
        }
}
