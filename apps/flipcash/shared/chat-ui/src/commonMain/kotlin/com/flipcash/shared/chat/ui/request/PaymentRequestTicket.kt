package com.flipcash.shared.chat.ui.request

import androidx.compose.runtime.Composable
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.getcode.opencode.model.core.ID
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * What the ticket card shows for a collection, in a private group or a tip DM, already put into
 * words for one viewer. Mirrors iOS `PaymentRequestTicket`.
 *
 * Above the perforation: the "Request" label, the amount or "Closed", the title, and the From line.
 * Below it: the [Status] and the [Action].
 */
data class PaymentRequestTicket(
    val audience: Audience,
    val headline: Headline,
    /** The request's title as typed; null in a DM and for a collection sent without one. */
    val title: String?,
    /**
     * "From Sam · anyone in the group" or "From you · anyone in the group" in a group; "From Sam"
     * or "From you" in a DM.
     */
    val from: String,
    val status: Status,
    val action: Action,
) {

    /** Who can pay the request. */
    enum class Audience {
        /** Anyone in a private group but the requester. */
        Group,

        /** The one other member of a tip DM. */
        Dm,
    }

    /** The ticket's headline. */
    sealed interface Headline {
        /** The amount each payer pays, two decimals: "$46.60 each" in a group, "$46.60" in a DM. */
        data class Amount(val text: String) : Headline

        /** "Closed", drawn in the success color in place of the amount. */
        data object Closed : Headline
    }

    /** The line under the perforation that says who has paid. */
    sealed interface Status {
        /**
         * A group's count, with the faces of [paidPayers], each with a check: "Nobody's paid yet"
         * when none has, else "2 paid".
         */
        data class Group(val paidCount: Int, val paidPayers: List<ID>) : Status

        /** A DM's status: "Not paid yet", then "Paid". */
        data class Dm(val isPaid: Boolean) : Status
    }

    /** What the ticket offers the viewer at its foot. */
    sealed interface Action {
        /** The payer hasn't paid and the request is open: "Pay $46.60", which opens the Pay tray. */
        data class Pay(val label: String) : Action

        /**
         * The viewer paid [amount]: "You paid $46.60" with a success check while the request is
         * open, and with a grey check and [paidOn] once closed, as "You paid $46.60 · Nov 21".
         */
        data class Paid(val amount: String, val paidOn: String?) : Action

        /** The requester's running total in a group: "Collected" over [total]. */
        data class Collected(val total: String) : Action

        /** Nothing: the requester in a DM, or a payer who didn't pay a closed request. */
        data object None : Action
    }
}

/**
 * The ticket [viewer] sees for this request, from [requesterFirstName], the opened [title], the
 * payers who have paid ([paidPayers]) and the viewer's own payer row ([viewerPayer]); null for a
 * split, which keeps the old card. A request past its end at [now] reads as Closed.
 *
 * [viewerPayer] is what the caller knows of the viewer in a group: their paid row, an unpaid row
 * when the server says they haven't paid, or null when it hasn't said yet. While it is null the
 * ticket offers no Pay button, so a viewer who paid is never asked twice. In a DM the viewer is
 * the one payer, and the payer summary settles it.
 *
 * Composable because the ticket's copy comes from string resources, like [progressText].
 *
 * Stub: returns null, so every request keeps today's card. The ticket slice fills it in.
 */
@Composable
@Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
fun PaymentRequest.ticket(
    viewer: ID?,
    requesterFirstName: String,
    title: String?,
    paidPayers: List<Payer>,
    viewerPayer: Payer?,
    now: Instant = Clock.System.now(),
): PaymentRequestTicket? = null
