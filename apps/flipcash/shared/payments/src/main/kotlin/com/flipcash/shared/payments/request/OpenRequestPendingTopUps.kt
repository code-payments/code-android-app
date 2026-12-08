package com.flipcash.shared.payments.request

import com.flipcash.app.core.backup.AccessKeyPendingTopUps
import com.flipcash.services.models.GetPaymentRequestError
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.shared.chat.PaymentRequests
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Whether the payment request a top-up record was ordered for can still be paid. */
internal enum class RequestStanding {
    Open,

    /** Closed, expired, completed, gone, or not the account's to pay: nothing is left to pay. */
    Ended,

    /** Neither this device nor the server could say. */
    Unknown,
}

/**
 * What the Access Key prompt sees of the pending top-up records ([AccessKeyPendingTopUps]).
 *
 * At launch a record counts only while its request is open: a top-up a kill cut short for a
 * request that has since ended has nothing left to pay, so it no longer holds the prompt. The
 * record itself is left alone, because the settle path that reads it is also what sweeps a
 * delivered order's Dollars into the wallet. A request whose standing can't be told gets one look
 * at its Coinbase order and is ignored only if that order failed, was cancelled, expired or was
 * declined and never delivered. Otherwise, or if the standings and lookups aren't all in within
 * [budget], it counts as open, so a payment that may still be settling never reads as finished.
 * A record this process wrote and hasn't cleared ([CollectionFundingStore.wasPutThisSession]) is a
 * payment of this session that didn't resolve, so it counts whatever its request has become and
 * no lookup is made for it. The plain read counts every record.
 */
internal class OpenRequestPendingTopUps(
    private val store: CollectionFundingStore,
    private val budget: Duration = ReadBudget,
    private val standing: suspend (ID) -> RequestStanding,
    private val orderFailed: suspend (orderId: String) -> Boolean?,
) : AccessKeyPendingTopUps {

    override suspend fun hasPending(owner: String): Boolean = store.hasAnyPendingTopUp()

    override suspend fun hasPendingForOpenRequest(owner: String): Boolean {
        val requestIds = store.pendingTopUpRequestIds()
        if (requestIds.isEmpty()) return false
        if (requestIds.any(store::wasPutThisSession)) return true
        val standings = withTimeoutOrNull(budget) {
            coroutineScope { requestIds.map { async { standingWithOrder(it) } }.awaitAll() }
        }
        return standings == null || standings.any { it != RequestStanding.Ended }
    }

    /**
     * A request nobody could tell the standing of gets one look at its order: only an order that
     * failed, was cancelled, expired or was declined (and never delivered) ends it. The order never
     * adds a block. It only confirms there is nothing left to settle.
     */
    private suspend fun standingWithOrder(requestId: ID): RequestStanding {
        val known = standing(requestId)
        if (known != RequestStanding.Unknown) return known
        val orderId = store.pendingTopUp(requestId)?.orderId?.takeIf { it.isNotBlank() } ?: return known
        val failed = withTimeoutOrNull(OrderWait) { orderFailed(orderId) }
        return if (failed == true) RequestStanding.Ended else known
    }

    companion object {
        /** Under the coordinator's own 15-second bound on this read, so the answer is ours, not its fallback. */
        val ReadBudget = 10.seconds

        /** One order lookup, after the request's own 5-second server wait, so the two can use the whole budget. */
        private val OrderWait = 5.seconds
    }
}

/**
 * [RequestStanding] of a request from the copy this device holds, then the server. A held copy
 * that has ended is final; otherwise the server's answer decides, bounded by [ServerWait] so a slow
 * network can't run out [OpenRequestPendingTopUps.ReadBudget].
 */
@Singleton
internal class PaymentRequestStanding @Inject constructor(
    private val requests: PaymentRequests,
) {
    suspend fun of(id: ID): RequestStanding {
        val now = Clock.System.now()
        val held = requests.request(id).first()?.standingAt(now)
        if (held == RequestStanding.Ended) return held
        val server = withTimeoutOrNull(ServerWait) {
            requests.fetch(id).map { it.paymentRequest.standingAt(now) }
        }
        return standingOf(held, server)
    }

    private companion object {
        val ServerWait = 5.seconds
    }
}

private fun PaymentRequest.standingAt(now: Instant): RequestStanding = when (resolvedStatus(now)) {
    PaymentRequestStatus.Open -> RequestStanding.Open
    PaymentRequestStatus.Unknown -> RequestStanding.Unknown
    PaymentRequestStatus.Completed, PaymentRequestStatus.Closed, PaymentRequestStatus.Expired -> RequestStanding.Ended
}

/**
 * The standing [held] (null with no held copy) and the server's answer [server] (null when it
 * didn't come in time) settle. A request the server doesn't have, or won't show this account, has
 * ended for it.
 */
internal fun standingOf(held: RequestStanding?, server: Result<RequestStanding>?): RequestStanding {
    if (held == RequestStanding.Ended) return RequestStanding.Ended
    server?.onSuccess { return it }
    val failure = server?.exceptionOrNull()
    if (failure is GetPaymentRequestError.NotFound || failure is GetPaymentRequestError.Denied) return RequestStanding.Ended
    return held ?: RequestStanding.Unknown
}
