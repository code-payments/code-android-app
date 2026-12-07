package com.flipcash.app.core.backup

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The funding and pass-through rules for the Access Key prompt (spec, "Funded" and "Pass-through
 * payments"), with no platform types so `test-vectors/access_key_funding.json` runs them as is.
 */
object AccessKeyFunding {

    /** How long after its anchor an unsettled hold times out (ak-hold-01). */
    val HoldTimeout: Duration = 600.seconds

    /** With the feed cursor lost, a received transfer counts from this long before the hold began. */
    val CursorGrace: Duration = 60.seconds

    /** Whether any holding is above zero raw quarks; one quark counts, whatever it is worth. */
    fun isFunded(quarks: Iterable<ULong>): Boolean = quarks.any { it > 0u }

    /** One token the account holds: its mint (base58) and raw quarks. */
    data class Holding(val mint: String, val quarks: ULong)

    /**
     * One cent of the top-up's token, in its quarks: Dollars (USDF) is dollar-pegged with 6
     * decimals, so a cent is 10^4 quarks. Never derived from a fiat estimate (spec, step 4.2).
     */
    val TopUpDustFloorQuarks: ULong = 10_000uL

    /** What `GetPaymentIntentId` answered; null when it was not asked or failed otherwise. */
    enum class IntentStatus { Ok, AlreadyPaid }

    /** What the device knows of the hold's Google Pay charge. */
    enum class Charge { Authorized, Declined, Cancelled, TopUpFailed }

    /** The request as the server last reported it; [Unknown] is a fetch that failed. */
    enum class RequestState { Open, Closed, Expired, Completed, Missing, Unknown }

    enum class Resolution { Paid, NotCharged, NotPaid, TimedOut, Unknown }

    /**
     * How a hold resolves, the first rule that matches winning: paid, not charged, not paid (the
     * request closed, expired, completed or missing), timed out ([HoldTimeout] since the anchor
     * with no pending top-up), else unknown, which keeps holding.
     */
    fun resolve(
        intentStatus: IntentStatus?,
        payerRecordPaid: Boolean,
        charge: Charge,
        requestState: RequestState,
        topUpPending: Boolean,
        sinceAnchor: Duration,
    ): Resolution = when {
        intentStatus == IntentStatus.AlreadyPaid || payerRecordPaid -> Resolution.Paid
        charge != Charge.Authorized -> Resolution.NotCharged
        requestState in Ended -> Resolution.NotPaid
        !topUpPending && sinceAnchor >= HoldTimeout -> Resolution.TimedOut
        else -> Resolution.Unknown
    }

    private val Ended = setOf(
        RequestState.Closed,
        RequestState.Expired,
        RequestState.Completed,
        RequestState.Missing,
    )

    enum class FeedKind { ReceivedCrypto, DepositedCrypto, BoughtCrypto, Other }

    enum class FeedState { Unknown, Pending, Completed }

    /** One activity feed notification, as the end-of-hold check reads it. */
    data class FeedItem(
        val kind: FeedKind,
        val state: FeedState,
        val timestampSeconds: Long,
        /** Whether it came after the cursor the hold stored. */
        val afterCursor: Boolean,
    )

    enum class Check { Eligible, NotEligible, Owed }

    /**
     * The end-of-hold check (step 4). A completed received transfer after the cursor makes the
     * account eligible, or with the cursor lost one at or after [CursorGrace] before the hold
     * began; deposits and purchases never count. Otherwise the server balances decide. A null
     * [feed] or [balances] is a fetch that failed, and leaves the check owed.
     *
     * After a [paid] outcome, a balance in [topUpMint] below [dustFloorQuarks] is the top-up's
     * rounding and does not count (ak-hold-03). After any other outcome, and in any other token,
     * any amount above zero counts.
     */
    fun endOfHold(
        holdStartSeconds: Long,
        cursorKnown: Boolean,
        feed: List<FeedItem>?,
        balances: List<Holding>?,
        paid: Boolean,
        topUpMint: String,
        dustFloorQuarks: ULong,
    ): Check {
        if (feed == null || balances == null) return Check.Owed
        val earliest = holdStartSeconds - CursorGrace.inWholeSeconds
        val received = feed.any { item ->
            item.kind == FeedKind.ReceivedCrypto &&
                item.state == FeedState.Completed &&
                if (cursorKnown) item.afterCursor else item.timestampSeconds >= earliest
        }
        return if (received || isFunded(balances.counted(paid, topUpMint, dustFloorQuarks))) Check.Eligible else Check.NotEligible
    }

    /** The quarks of [this] that count toward eligibility once the dust floor is applied. */
    private fun List<Holding>.counted(paid: Boolean, topUpMint: String, dustFloorQuarks: ULong): List<ULong> =
        filterNot { paid && it.mint == topUpMint && it.quarks < dustFloorQuarks }.map { it.quarks }
}
