package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyFunding.Charge
import com.flipcash.app.core.backup.AccessKeyFunding.FeedItem
import com.flipcash.app.core.backup.AccessKeyFunding.Holding
import com.flipcash.app.core.backup.AccessKeyFunding.IntentStatus
import com.flipcash.app.core.backup.AccessKeyFunding.RequestState
import com.flipcash.app.core.backup.AccessKeyFunding.Resolution

/**
 * A pass-through payment's hold on funding (spec, "Pass-through payments"), stored before the
 * wallet sheet opens so a kill keeps it. One per request; a second payment on the same request
 * reuses it, keeping its start and cursor.
 *
 * @property requestId the payment request, hex.
 * @property startedAtMillis when the first payment on the request began; the end-of-hold check
 *   reads the feed from here when [cursor] is lost.
 * @property anchorAtMillis the latest Pay tap, top-up resume or top-up landing; the hold times out
 *   [AccessKeyFunding.HoldTimeout] after it.
 * @property cursor the activity feed's newest notification id when the hold began, or null when
 *   it could not be read.
 * @property charge what the device saw of the Google Pay charge.
 * @property paid whether the device saw the payment go through.
 * @property resolution how the hold resolved, or null while it is open.
 */
data class AccessKeyHoldRecord(
    val requestId: String,
    val startedAtMillis: Long,
    val anchorAtMillis: Long,
    val cursor: String?,
    val charge: Charge = Charge.Authorized,
    val paid: Boolean = false,
    val resolution: Resolution? = null,
) {
    val isOpen: Boolean get() = resolution == null
}

/**
 * Where an account's holds live, beside its pending top-up records. [owner] is the account the
 * coordinator has open.
 */
interface AccessKeyHoldStore {
    suspend fun holds(owner: String): List<AccessKeyHoldRecord>
    suspend fun putHold(owner: String, hold: AccessKeyHoldRecord)
    suspend fun removeHold(owner: String, requestId: String)
}

/**
 * Settles a top-up kept for a hold's request when its outcome is now known (spec step 3, "Timed
 * out"): the hold asks at each resolve attempt, so a top-up whose flow ended before it landed or
 * failed doesn't hold the deadline forever.
 */
fun interface AccessKeyTopUpCheck {
    /**
     * What became of the top-up kept for [requestId]. Once it answers [KeptTopUp.Landed] or
     * [KeptTopUp.Failed] the record is already cleared; [KeptTopUp.Pending] when unsure.
     */
    suspend fun check(owner: String, requestId: String): KeptTopUp
}

sealed interface KeptTopUp {
    /** No top-up is kept for the request. */
    data object None : KeptTopUp

    /** A top-up is kept and its outcome isn't known yet, or the check couldn't tell. */
    data object Pending : KeptTopUp

    /** Its Dollars arrived, as seen at [observedAtMillis]. */
    data class Landed(val observedAtMillis: Long) : KeptTopUp

    /** The order is known to have failed. */
    data object Failed : KeptTopUp
}

/**
 * What the server says about a hold. Each call answers for [owner] only, and fails (null, or
 * [RequestFacts.Unknown]) when that is no longer the signed-in account.
 */
interface AccessKeyHoldSource {
    /** The newest activity feed notification id, or null when there is none or it failed. */
    suspend fun feedCursor(owner: String): String?

    suspend fun requestFacts(owner: String, requestId: String): RequestFacts

    /**
     * The feed after [cursor], or the latest page with [FeedPage.cursorKnown] false when [cursor]
     * is null or the server no longer knows it; null when the fetch failed.
     */
    suspend fun feedSince(owner: String, cursor: String?): FeedPage?

    /** Every holding's mint and raw quarks, fetched from the server; null when the fetch failed. */
    suspend fun balances(owner: String): List<Holding>?
}

data class RequestFacts(
    val intentStatus: IntentStatus?,
    val payerRecordPaid: Boolean,
    val requestState: RequestState,
) {
    companion object {
        /** Every server call failed: only the timeout can resolve the hold. */
        val Unknown = RequestFacts(intentStatus = null, payerRecordPaid = false, requestState = RequestState.Unknown)
    }
}

/**
 * One read of the feed. [isTruncated] means the read stopped at its page cap with more still to
 * read, so [items] are not the whole feed since the cursor.
 */
data class FeedPage(val cursorKnown: Boolean, val items: List<FeedItem>, val isTruncated: Boolean = false)

/**
 * One payment flow's handle on its hold. A handle from an earlier flow on the same request, or
 * from an account that is no longer open, does nothing, so a stale screen can't move a newer hold.
 */
class AccessKeyHold internal constructor(
    private val coordinator: AccessKeyBackupCoordinator,
    internal val owner: String,
    val requestId: String,
    internal val id: Long,
) {
    /** A Pay tap confirmed the wallet sheet, a top-up resumed, or a top-up landed. */
    suspend fun anchor() = coordinator.anchorHold(this)

    /** The wallet sheet or the top-up order ended without a charge. */
    suspend fun charged(charge: Charge) = coordinator.chargeHold(this, charge)

    /** The payment went through. */
    suspend fun paid() = coordinator.payHold(this)

    /** The flow is done with this hold; it stays until it resolves. */
    fun release() = coordinator.releaseHold(this)
}

/** Holds kept only for the process's life; for tests and builds with no store bound. */
class MemoryHoldStore : AccessKeyHoldStore {
    private val holds = mutableMapOf<String, Map<String, AccessKeyHoldRecord>>()

    override suspend fun holds(owner: String): List<AccessKeyHoldRecord> =
        holds[owner].orEmpty().values.toList()

    override suspend fun putHold(owner: String, hold: AccessKeyHoldRecord) {
        holds[owner] = holds[owner].orEmpty() + (hold.requestId to hold)
    }

    override suspend fun removeHold(owner: String, requestId: String) {
        holds[owner] = holds[owner].orEmpty() - requestId
    }
}
