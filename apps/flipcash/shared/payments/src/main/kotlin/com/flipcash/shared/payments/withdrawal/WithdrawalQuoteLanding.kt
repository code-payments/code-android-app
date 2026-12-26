package com.flipcash.shared.payments.withdrawal

/** Where a refreshed "Estimated to receive" lands on the mixed review. */
enum class QuoteLanding {
    /** 3.5b: higher, unchanged, or lower by 1% or less. The "Updated" pill shows and the swipe re-enables. */
    Updated,

    /** 3.5c: lower by more than 1%, at any dollar size. "Accept New Amount" gates the send. */
    Dropped,
}

/**
 * The 3.5b / 3.5c rule (Q45), mirroring `quote_landings` in `test-vectors/withdraw_v2.json`.
 * [previousMicros] is the estimate on screen before the refresh, not the last one the user accepted.
 */
object WithdrawalQuoteLanding {

    /** The share of [previousMicros], in basis points, a drop may reach before it needs accepting. */
    const val DROP_BPS = 100L

    private const val BPS_DENOMINATOR = 10_000L

    fun landing(previousMicros: Long, newMicros: Long): QuoteLanding {
        // (previous − new) × 10_000 > previous × 100, kept on integers.
        val drop = previousMicros - newMicros
        return if (drop * BPS_DENOMINATOR > previousMicros * DROP_BPS) QuoteLanding.Dropped else QuoteLanding.Updated
    }

    fun requiresAccept(previousMicros: Long, newMicros: Long): Boolean =
        landing(previousMicros, newMicros) == QuoteLanding.Dropped
}
