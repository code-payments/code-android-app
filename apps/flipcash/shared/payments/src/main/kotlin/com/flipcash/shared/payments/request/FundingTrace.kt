package com.flipcash.shared.payments.request

import com.flipcash.app.tokens.CollectionFundingPlan
import com.flipcash.app.tokens.FundingBalance
import com.flipcash.app.tokens.FundingLeg
import com.getcode.opencode.model.financial.Fiat
import kotlin.time.Instant

/**
 * What [CollectionFunder] logs to the `PaymentRequest` trace. A release build's trace lines reach
 * crash reports as breadcrumbs, so it logs [aggregateLine] alone; a debug build logs
 * [detailedLine] ([DETAILED_FUNDING_TRACE] in the build type's `FundingTraceDetail.kt`).
 */
internal sealed interface FundingTrace {
    /** Counts and verdicts only: no currency, balance or amount. */
    fun aggregateLine(): String

    /** Every balance, leg and amount, by currency symbol and never by address. */
    fun detailedLine(): String
}

internal fun FundingTrace.line(detailed: Boolean): String = if (detailed) detailedLine() else aggregateLine()

/** A plan for the sheet or for funding. Balances and legs are keyed by mint in base58. */
internal class PlanTrace(
    /** "sheet" or "pay". */
    val where: String,
    val amount: Fiat,
    val paying: String,
    val minimum: Long,
    /** Every held balance, before those under [minimum] are left out. */
    val held: List<FundingBalance>,
    /**
     * Sources the plan leaves out because none of their legs would clear the minimum or the
     * quarks held: found by funding's checks, and kept for the sheet's plan.
     */
    val excluded: List<FundingBalance>,
    val plan: CollectionFundingPlan,
    /** What the paying balance and the legs of at least [minimum] leave of [amount]. */
    val uncoveredMicros: Long,
    val skipped: List<FundingLeg>,
    val raised: List<FundingLeg>,
    val belowMinimum: List<FundingLeg>,
    /** A currency's symbol by mint, for [detailedLine]; never an address. */
    val symbolOf: (String) -> String,
) : FundingTrace {
    /** Balances under [minimum] the plan leaves out; the paying balance counts at any size. */
    val leftOut: List<FundingBalance> get() = held.filter { it.id != paying && it.fiatMicros < minimum }

    override fun aggregateLine(): String {
        val verdict = if (plan.payableWithoutTopUp) "payable" else "short"
        return "collection plan ($where): sources ${held.size}, left out under the minimum ${leftOut.size}" +
            ", excluded ${excluded.size}, legs ${plan.legs.size}, skipped ${skipped.size}, raised ${raised.size}" +
            ", source holds less ${belowMinimum.size}; $verdict"
    }

    /**
     * Each held balance with its fiatMicros, those left out under the minimum or excluded, each
     * leg's soldMicros, and the legs under the minimum skipped or raised and why.
     */
    override fun detailedLine(): String {
        fun List<Pair<String, Long>>.listed() =
            if (isEmpty()) "none" else joinToString(" ") { (id, micros) -> "${symbolOf(id)}=$micros" }
        fun List<FundingLeg>.sold() = map { it.source to it.soldMicros }.listed()

        val small = if (!plan.payableWithoutTopUp) "" else {
            val need = if (2 * uncoveredMicros >= minimum) "needed" else "not needed"
            "; under the minimum, $need (uncovered $uncoveredMicros):" +
                " skipped ${skipped.sold()}, raised ${raised.sold()}," +
                " source holds less ${belowMinimum.sold()}"
        }
        val verdict = if (plan.payableWithoutTopUp) "payable" else
            "short ${plan.shortfallMicros}, top-up ${plan.topUpMicros}"
        return "collection plan ($where): ${amount.quarks} ${amount.currencyCode} in ${symbolOf(paying)}," +
            " minimum $minimum; sources ${held.map { it.id to it.fiatMicros }.listed()}" +
            "; left out under the minimum: ${leftOut.map { it.id to it.fiatMicros }.listed()}" +
            "; excluded: ${excluded.map { it.id to it.fiatMicros }.listed()}" +
            "; legs ${plan.legs.sold()}$small; $verdict"
    }
}

/** One check, after the legs ran, of whether the payment prices whole. */
internal class GateTrace(
    val check: Int,
    val checks: Int,
    val amount: Fiat,
    /** The paying currency's quarks on chain. */
    val heldQuarks: Long?,
    val getMintsSupply: Long?,
    val signedSupply: Long?,
    val signedAt: Instant?,
    val pricedQuarks: Long?,
    val pricedNative: Long?,
    /** The pricing error's class name, when pricing failed. */
    val failure: String?,
    val payable: Boolean,
) : FundingTrace {
    /** The pricing failure and the verdict, which end every gate line. */
    val outcome: String
        get() = (failure?.let { ", pricing failed: $it" } ?: "") + if (payable) " -> pay" else " -> wait"

    override fun aggregateLine(): String = "collection gate $check/$checks$outcome"

    /** Every value the check read. */
    override fun detailedLine(): String =
        "collection gate $check/$checks: held=$heldQuarks quarks, " +
            "getMints supply=$getMintsSupply, signed supply=$signedSupply at $signedAt, " +
            "priced=$pricedQuarks quarks / $pricedNative of ${amount.quarks} ${amount.currencyCode}$outcome"
}
