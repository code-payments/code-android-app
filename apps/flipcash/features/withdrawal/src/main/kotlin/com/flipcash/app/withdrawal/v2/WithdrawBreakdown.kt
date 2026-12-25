package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalLeg
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf

/** One row of the "Withdrawal Amount" screen (3.7): a balance and what the withdrawal uses of it. */
internal data class BreakdownRow(
    val source: String,
    val name: String,
    /** What is used of the balance, its conversion fee included. */
    val usedMicros: Long,
    val balanceMicros: Long,
    /** Only the last row can use less than its whole balance, and then it reads "used of balance". */
    val partial: Boolean,
    /** What the currency's icon loads: the Dollars icon, a token's image URL, or null for the icon's own fallback. */
    val image: Any?,
)

internal object WithdrawBreakdown {
    /**
     * The rows for [legs], in funding order: Dollars first, then ascending by balance. [WithdrawalLeg.soldMicros]
     * already includes the leg's conversion fee. A review's legs are each rounded to a minor unit as displayed,
     * so the rows add up to the plan's gross to within that rounding.
     * Dollars show the app's Dollars icon; every other row shows [tokenImageOf] its source.
     */
    fun rows(
        legs: List<WithdrawalLeg>,
        tokenImageOf: (String) -> Any? = { null },
        nameOf: (String) -> String,
    ): List<BreakdownRow> =
        legs.map { leg ->
            BreakdownRow(
                source = leg.source,
                name = nameOf(leg.source),
                usedMicros = leg.soldMicros,
                balanceMicros = leg.balanceMicros,
                partial = leg.partial,
                image = if (leg.source == WithdrawalFunding.DOLLARS_ID) Token.usdf.imageUrl else tokenImageOf(leg.source),
            )
        }

    fun totalMicros(rows: List<BreakdownRow>): Long = rows.sumOf { it.usedMicros }
}
