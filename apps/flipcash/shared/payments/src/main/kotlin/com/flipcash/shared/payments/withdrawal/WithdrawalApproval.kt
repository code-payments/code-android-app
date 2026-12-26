package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import java.math.BigInteger

/**
 * What a swipe does on an approved review (brief B7). A pure decision over the approved figures and what is
 * read when the swipe goes: it reads, signs and sends nothing. Every figure is in USDF quarks (one USD micro,
 * 10^-6) unless named otherwise, and every product with the exchange rate is taken in [BigInteger], where
 * `amount * numerator` can pass 63 bits.
 *
 * The rules, in the order the swipe meets them:
 * - A sale not yet run is sold at exactly the approved quantity or not at all. It stops the swipe when the
 *   wallet holds less than that, when its pool fee rate is higher than the approved one, or when it is worth
 *   under one minor unit before its fee.
 * - A finished sale keeps the net it was priced at ([Readings.finished]); the wallet is not read for it.
 * - The send is the Dollars that stand behind the plan, never more than the approved send: the Dollars row plus
 *   what each sale is priced to deliver, or, once every sale has finished, what the Dollars balance holds
 *   ([heldDollars]).
 * - A send that does not clear the flat fee and the minimum, or whose net is under 99% of the lower of the estimate
 *   Review showed and the exact net it approved, asks again. A flat fee that is not the approved one asks
 *   before the balance is read.
 * - With a finished sale it ends as the partially converted result (4.3d); with none it asks again, and when the
 *   only causes are the 1%, the flat fee or a higher fee rate, that is the requote route.
 */
internal object WithdrawalApproval {
    /** A net this many basis points under the base of the 1% asks again; exactly this far under goes ahead. */
    const val QUOTE_DROP_BPS = 100L

    /** How far short of its target a Dollars read may be and still end the balance wait. */
    const val WAIT_SLACK_QUARKS = 5_000L

    /** A sale priced at this or less leaves no slack: a credit that small could go missing inside it. */
    const val SMALL_SALE_QUARKS = 10_000L

    private const val BPS = 10_000L

    /** One cent in USDF quarks, which the estimate on Review is shown in whatever the display currency. */
    private const val CENT_QUARKS = 10_000L

    /** One conversion or Dollars row the review approved. [sellFeeBps] and [tokenQuarks] are null for Dollars. */
    data class Leg(
        val source: String,
        val conversion: Boolean,
        val tokenQuarks: Long,
        val deliveredUsdfQuarks: Long,
        val sellFeeBps: Int?,
    )

    /** The figures Review showed and the swipe approved. */
    data class Terms(
        val amountMicros: Long,
        val amountUsdfQuarks: Long,
        val sendUsdfQuarks: Long,
        val flatFeeUsdfQuarks: Long,
        val signedNetUsdfQuarks: Long,
        val signedNetCents: Long,
        val usdRate: Rational,
        val minorDigits: Int,
        val legs: List<Leg>,
    ) {
        init {
            require(signedNetCents >= 1) { "an estimate under one cent has no 1%" }
        }
    }

    /** A token as the wallet and its pool show it now. */
    data class Source(val heldQuarks: Long, val market: SellMarket)

    /** The Dollars balance read after every approved sale finished: [beforeQuarks] is the one from before the first sale. */
    data class DollarsRead(val beforeQuarks: Long?, val nowQuarks: Long, val waitEnded: Boolean)

    /** What is read when the swipe goes. */
    data class Readings(
        val flatFeeUsdfQuarks: Long,
        /** The net each finished sale was priced at, by source. */
        val finished: Map<String, Long>,
        /** The wallet, by source. A source the wallet no longer has is missing. */
        val sources: Map<String, Source>,
        /** Null until every approved sale has finished, and only then read. */
        val dollars: DollarsRead?,
        /**
         * The Dollars balance read before any sale has finished: the Dollars row can't give more than the wallet holds.
         * Null once a sale has finished, whose proceeds the balance then includes, and in the vectors.
         */
        val dollarsHeldBeforeSales: Long? = null,
    )

    enum class Decision(val vector: String) {
        /** Every check passed: sell what is still to sell, then send. */
        Send("send_approved"),

        /** A cause stops it and no sale has finished: fresh approval. */
        Ask("fresh_approval"),

        /** A cause stops it after a sale finished: the partially converted result. */
        Part("partially_converted"),

        /** The Dollars of a finished sale are not all in the balance yet, and reads are left. */
        Wait("wait_for_dollars"),
    }

    enum class State(val vector: String) { ToSell("to_sell"), Completed("completed") }

    data class Row(
        val source: String,
        val state: State,
        val sellFeeBps: Int?,
        val holdingShort: Boolean,
        val feeRateHigher: Boolean,
        val saleBelowMinimum: Boolean,
        val nowSoldQuarks: Long?,
        val nowFeeQuarks: Long?,
        val nowDeliversQuarks: Long?,
        val expectedDeliveredQuarks: Long?,
        val sellTokenQuarks: Long?,
        val signedSaleQuarks: Long?,
    )

    data class Verdict(
        val decision: Decision,
        val route: String?,
        val rows: List<Row>,
        val toleranceBaseQuarks: Long,
        val leastNetQuarks: Long,
        val dollarsHeldQuarks: Long?,
        val waitTargetQuarks: Long?,
        val waitSlackQuarks: Long?,
        val nowSendQuarks: Long?,
        val nowNetQuarks: Long?,
        val nowCents: Long?,
        val withdrawalFeeChanged: Boolean,
        val sendBelowMinimum: Boolean,
        val estimateTooLow: Boolean,
        /** What goes out; null unless the decision is [Decision.Send]. */
        val sendQuarks: Long?,
        val signedNetQuarks: Long?,
        val leftInDollarsQuarks: Long?,
    ) {
        val rowCauses: Set<String>
            get() = buildSet {
                if (rows.any { it.holdingShort }) add("holding_short")
                if (rows.any { it.feeRateHigher }) add("fee_rate_higher")
                if (rows.any { it.saleBelowMinimum }) add("sale_below_minimum")
            }
    }

    private enum class Balance { Reached, Waiting, EndedShort }

    /** The send, the net and the cents it shows, and whether the send is under the minimum or the net under the least. */
    private data class PlanLevel(
        val send: Long,
        val net: Long?,
        val cents: Long?,
        val belowMinimum: Boolean,
        val netTooLow: Boolean,
    )

    fun decide(terms: Terms, now: Readings): Verdict {
        val conversions = terms.legs.filter { it.conversion }
        val flat = now.flatFeeUsdfQuarks
        val unit = WithdrawalPlanner.minorUnitMicros(terms.minorDigits)
        val n = terms.usdRate.numerator
        val d = terms.usdRate.denominator

        val rows = conversions.map { leg ->
            val quarks = checkNotNull(leg.tokenQuarks)
            val finished = now.finished[leg.source]
            val source = now.sources[leg.source]
            if (finished != null) {
                // A finished sale keeps the net it was priced at. The wallet is not read for it.
                return@map Row(
                    leg.source, State.Completed, null, false, false, false, null, null, null, finished, null, null,
                )
            }
            val short = source == null || source.heldQuarks < quarks
            val bps = source?.market?.feeBps
            val higher = bps != null && leg.sellFeeBps != null && bps > leg.sellFeeBps
            val sold = if (short) null else source?.market?.soldUsdMicros(quarks)
            val gets = if (short) null else source?.market?.netUsdMicros(quarks)
            Row(
                source = leg.source,
                state = State.ToSell,
                sellFeeBps = bps,
                holdingShort = short,
                feeRateHigher = higher,
                saleBelowMinimum = sold != null && BigInteger.valueOf(sold) * n < BigInteger.valueOf(unit) * d,
                nowSoldQuarks = sold,
                nowFeeQuarks = if (sold != null && gets != null) sold - gets else null,
                nowDeliversQuarks = gets,
                expectedDeliveredQuarks = gets,
                sellTokenQuarks = null,
                signedSaleQuarks = null,
            )
        }

        val feeChanged = flat != terms.flatFeeUsdfQuarks
        val approvedDollarsRow = terms.legs.filter { !it.conversion }.sumOf { it.deliveredUsdfQuarks }
        val dollarsRow = now.dollarsHeldBeforeSales?.let { minOf(approvedDollarsRow, it) } ?: approvedDollarsRow
        val allSold = conversions.isNotEmpty() && now.finished.size == conversions.size
        require((now.dollars != null) == allSold) {
            "the Dollars balance is read when every approved sale has finished, and only then"
        }

        var funds: Long? = null
        var level: PlanLevel? = null
        var held: Long? = null
        var target: Long? = null
        var slack: Long? = null
        var waits = false
        if (allSold) {
            // A changed flat fee stops the swipe before the balance is read.
            if (!feeChanged) {
                val read = checkNotNull(now.dollars)
                val expected = conversions.map { checkNotNull(now.finished[it.source]) }
                val heldNow = heldDollars(terms, flat, dollarsRow, expected, read)
                held = heldNow.held
                target = heldNow.target
                slack = heldNow.slack
                waits = heldNow.balance == Balance.Waiting
                if (!waits) {
                    level = planLevel(terms, flat, heldNow.held)
                    funds = read.nowQuarks
                }
            }
        } else if (rows.none { it.holdingShort }) {
            // A sale is still to run, or the plan has none: the Dollars row and what the sales are priced to
            // deliver, up to the approved send and never above it.
            funds = dollarsRow + rows.sumOf { checkNotNull(it.expectedDeliveredQuarks) }
            level = planLevel(terms, flat, funds)
        }

        val rowStops = rows.any { it.holdingShort || it.feeRateHigher || it.saleBelowMinimum }
        val below = level?.belowMinimum == true
        val low = level?.netTooLow == true
        val stop = feeChanged || below || low || rowStops
        val decision = when {
            waits -> Decision.Wait
            !stop -> Decision.Send
            now.finished.isNotEmpty() -> Decision.Part
            else -> Decision.Ask
        }
        val go = decision == Decision.Send
        val causes = buildSet {
            if (rows.any { it.holdingShort }) add("holding_short")
            if (rows.any { it.feeRateHigher }) add("fee_rate_higher")
            if (rows.any { it.saleBelowMinimum }) add("sale_below_minimum")
            if (feeChanged) add("withdrawal_fee_changed")
            if (below) add("send_below_minimum")
            if (low) add("estimate_too_low")
        }
        val route = when {
            decision == Decision.Part -> "4.3d"
            decision == Decision.Ask && causes.all { it in REQUOTE_CAUSES } -> "requote"
            else -> null
        }
        val (base, least) = leastNet(terms)
        val signedRows = rows.zip(conversions) { row, leg ->
            val sells = go && row.state == State.ToSell
            row.copy(
                sellTokenQuarks = if (sells) leg.tokenQuarks else null,
                signedSaleQuarks = if (sells) row.nowSoldQuarks else null,
            )
        }
        return Verdict(
            decision = decision,
            route = route,
            rows = signedRows,
            toleranceBaseQuarks = base,
            leastNetQuarks = least,
            dollarsHeldQuarks = held,
            waitTargetQuarks = target,
            waitSlackQuarks = slack,
            nowSendQuarks = level?.send,
            nowNetQuarks = level?.net,
            nowCents = level?.cents,
            withdrawalFeeChanged = feeChanged,
            sendBelowMinimum = below,
            estimateTooLow = low,
            sendQuarks = level?.send?.takeIf { go },
            signedNetQuarks = level?.net?.takeIf { go },
            leftInDollarsQuarks = if (go) checkNotNull(funds) - checkNotNull(level).send else null,
        )
    }

    private val REQUOTE_CAUSES = setOf("estimate_too_low", "withdrawal_fee_changed", "fee_rate_higher")

    /**
     * The base of the 1% and the least net that goes ahead on it. The base is the lower of the estimate Review
     * showed, taken as quarks, and the exact net it approved: the estimate is that net rounded half up to a cent,
     * so measuring from it alone would ask of a net that never moved. A net exactly [QUOTE_DROP_BPS] under the
     * base goes ahead.
     */
    private fun leastNet(terms: Terms): Pair<Long, Long> {
        val base = minOf(terms.signedNetCents * CENT_QUARKS, terms.signedNetUsdfQuarks)
        val least = BigInteger.valueOf(base) * BigInteger.valueOf(BPS - QUOTE_DROP_BPS)
        return base to ((least + BigInteger.valueOf(BPS - 1)) / BigInteger.valueOf(BPS)).toLongChecked()
    }

    /**
     * B7's checks on the plan as a whole, for [funds] in Dollars once every approved sale has delivered and the flat
     * fee as it is now. The send is [funds], never above the approved send. A send that does not clear the flat fee,
     * or the minimum read on the amount as typed with the fees being the amount less the send, is under the minimum;
     * both are read before the net, since such a send has no net an unsigned type could hold, and under the minimum
     * the 1% is not measured. Nothing is subtracted on the left of the minimum.
     */
    private fun planLevel(terms: Terms, flat: Long, funds: Long): PlanLevel {
        val send = minOf(terms.sendUsdfQuarks, funds)
        val unit = BigInteger.valueOf(WithdrawalPlanner.minorUnitMicros(terms.minorDigits))
        val n = terms.usdRate.numerator
        val d = terms.usdRate.denominator
        val fees = BigInteger.valueOf(flat) + BigInteger.valueOf(terms.amountUsdfQuarks) - BigInteger.valueOf(send)
        if (send <= flat || BigInteger.valueOf(terms.amountMicros) * d < fees * n + unit * d) {
            return PlanLevel(send, null, null, belowMinimum = true, netTooLow = false)
        }
        val net = send - flat
        val cents = (net + CENT_QUARKS / 2) / CENT_QUARKS
        val low = BigInteger.valueOf(net) * BigInteger.valueOf(BPS) <
            BigInteger.valueOf(leastNet(terms).first) * BigInteger.valueOf(BPS - QUOTE_DROP_BPS)
        return PlanLevel(send, net, cents, belowMinimum = false, netTooLow = low)
    }

    private data class HeldDollars(val held: Long, val target: Long, val slack: Long, val balance: Balance)

    /**
     * Once every approved sale has finished, what the Dollars balance gives the send, at one read of it. No figure says
     * what a sale credited, so delivery is read from the balance: a plan with a conversion takes every Dollar first,
     * and the balance then holds those Dollars and whatever the sales brought in.
     *
     * The target is the approved send or, if lower, the Dollars row and the nets the sales were priced at. A read at
     * the target ends the wait. A read short of it by [WAIT_SLACK_QUARKS] or less ends the wait only when the send
     * at that read would go, over the minimum and within the 1%; a read inside the slack that fails either is one
     * more read short of the target. There is no slack when a sale was priced at [SMALL_SALE_QUARKS] or less.
     * Dollars under half a minor unit are left out of a plan and stay behind: with no Dollars row, the balance from
     * before the first sale is not held for the send when it is under that floor.
     */
    private fun heldDollars(
        terms: Terms,
        flat: Long,
        dollarsRow: Long,
        expected: List<Long>,
        read: DollarsRead,
    ): HeldDollars {
        val target = minOf(terms.sendUsdfQuarks, dollarsRow + expected.sum())
        val slack = if (expected.any { it <= SMALL_SALE_QUARKS }) 0L else WAIT_SLACK_QUARKS
        val unit = BigInteger.valueOf(WithdrawalPlanner.minorUnitMicros(terms.minorDigits))
        val before = read.beforeQuarks
        val leftOut = terms.legs.none { !it.conversion } && before != null &&
            BigInteger.valueOf(2L) * BigInteger.valueOf(before) * terms.usdRate.numerator < unit * terms.usdRate.denominator
        val held = maxOf(read.nowQuarks - (if (leftOut) checkNotNull(before) else 0L), 0L)
        if (held >= target) return HeldDollars(held, target, slack, Balance.Reached)
        if (held + slack >= target) {
            val level = planLevel(terms, flat, held)
            if (!level.belowMinimum && !level.netTooLow) return HeldDollars(held, target, slack, Balance.Reached)
        }
        return HeldDollars(held, target, slack, if (read.waitEnded) Balance.EndedShort else Balance.Waiting)
    }
}
