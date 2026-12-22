package com.flipcash.shared.chat.ui.request

import androidx.compose.runtime.Composable
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_payShare
import com.flipcash.core.resources.label_dmRequest_notPaid
import com.flipcash.core.resources.label_dmRequest_paid
import com.flipcash.core.resources.label_paymentRequest_card
import com.flipcash.core.resources.label_requestClosed
import com.flipcash.core.resources.label_requestEachAmount
import com.flipcash.core.resources.label_requestTicket_collected
import com.flipcash.core.resources.label_requestTicket_from
import com.flipcash.core.resources.label_requestTicket_fromGroup
import com.flipcash.core.resources.label_requestTicket_fromGroupYou
import com.flipcash.core.resources.label_requestTicket_fromYou
import com.flipcash.core.resources.label_requestTicket_nobodyPaid
import com.flipcash.core.resources.label_requestTicket_paidCount
import com.flipcash.core.resources.label_requestTicket_paidOn
import com.flipcash.core.resources.label_sharePayment_self
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.services.models.paymentrequest.collectionPaid
import com.flipcash.shared.chat.PaymentRequests
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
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
     * or "From you" in a DM. Null on a draft under review, which has no byline yet.
     */
    val from: String?,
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
 */
@Composable
fun PaymentRequest.ticket(
    viewer: ID?,
    requesterFirstName: String,
    title: String?,
    paidPayers: List<Payer>,
    viewerPayer: Payer?,
    now: Instant = Clock.System.now(),
): PaymentRequestTicket? {
    val collection = collection ?: return null
    val each = collection.amountEach ?: return null
    val amountText = each.ticketText()
    val isCreator = viewer != null && viewer == creator
    val isOpen = isOpen(now)
    val paidCount = payerSummary?.paidCount ?: paidPayers.size
    val audience = if (isDm) PaymentRequestTicket.Audience.Dm else PaymentRequestTicket.Audience.Group
    val isDmPaid = isDm && paidCount >= 1

    val headline = when {
        !isOpen -> PaymentRequestTicket.Headline.Closed
        isDm -> PaymentRequestTicket.Headline.Amount(amountText)
        else -> PaymentRequestTicket.Headline.Amount(stringResource(Res.string.label_requestEachAmount, amountText))
    }
    val from = when {
        !isDm && isCreator -> stringResource(Res.string.label_requestTicket_fromGroupYou)
        !isDm -> stringResource(Res.string.label_requestTicket_fromGroup, requesterFirstName)
        isCreator -> stringResource(Res.string.label_requestTicket_fromYou)
        else -> stringResource(Res.string.label_requestTicket_from, requesterFirstName)
    }
    val status = if (isDm) {
        PaymentRequestTicket.Status.Dm(isDmPaid)
    } else {
        PaymentRequestTicket.Status.Group(paidCount, paidPayers.map { it.userId })
    }
    val viewerHasPaid = viewerPayer?.isPaid == true || (!isCreator && isDmPaid)
    val action = when {
        viewer == null -> PaymentRequestTicket.Action.None
        isCreator -> if (isDm) {
            PaymentRequestTicket.Action.None
        } else {
            // A collection always has a total: zero until the summary says otherwise.
            PaymentRequestTicket.Action.Collected(checkNotNull(collectionPaid).ticketText())
        }
        viewerHasPaid -> {
            val paidAt = (viewerPayer?.status as? Payer.Status.Paid)?.paid?.paidAt
            // An unset protobuf timestamp decodes to the Unix epoch.
            val date = paidAt?.takeIf { !isOpen && it.epochSeconds > 0 }?.let { paymentDate(it) }
            PaymentRequestTicket.Action.Paid(amountText, paidOn = date)
        }
        // In a DM the payer summary settles whether the viewer paid; in a group, their own row.
        isOpen && (if (isDm) payerSummary != null else viewerPayer != null) ->
            PaymentRequestTicket.Action.Pay(stringResource(Res.string.action_payShare, amountText))
        else -> PaymentRequestTicket.Action.None
    }
    return PaymentRequestTicket(
        audience = audience,
        headline = headline,
        title = if (isDm) null else title?.trim()?.takeIf { it.isNotEmpty() },
        from = from,
        status = status,
        action = action,
    )
}

/**
 * The draft as the thread will draw it once sent: the byline the creator's own ticket reads, and the
 * title trimmed as [ticket] trims it. The send flight draws this, so the ticket that lands has the
 * lines of the row it lands in, and only the byline's space still has to open.
 */
@Composable
fun PaymentRequestTicket.asSent(): PaymentRequestTicket {
    val line = from ?: stringResource(
        if (audience == PaymentRequestTicket.Audience.Dm) {
            Res.string.label_requestTicket_fromYou
        } else {
            Res.string.label_requestTicket_fromGroupYou
        },
    )
    return copy(from = line, title = title?.trim()?.takeIf { it.isNotEmpty() })
}

/**
 * The viewer's payer row in a request whose paid payers are [paid]: their paid row, an unpaid row
 * once a read of the list has answered without them, or null until one has.
 */
fun viewerPayerOf(paid: PaymentRequests.PaidPayers?, viewer: ID?): Payer? {
    paid ?: return null
    viewer ?: return null
    return paid.payers.firstOrNull { it.userId == viewer && it.isPaid }
        ?: if (paid.fromCache) null else Payer(userId = viewer, amountDueQuarks = 0, amountPaidQuarks = 0, status = Payer.Status.Unpaid)
}

internal expect fun paymentDate(instant: Instant): String

/** A ticket's amount: in the viewer's display currency, with its cents (D11). */
@Composable
internal fun Fiat.ticketText(): String = inDisplayCurrency().formatted(Fiat.FormattingRule.None)

@Composable
fun PaymentRequestTicket.Headline.text(): String = when (this) {
    is PaymentRequestTicket.Headline.Amount -> text
    PaymentRequestTicket.Headline.Closed -> stringResource(Res.string.label_requestClosed)
}

@Composable
fun PaymentRequestTicket.Status.text(): String = when (this) {
    is PaymentRequestTicket.Status.Group ->
        if (paidCount == 0) {
            stringResource(Res.string.label_requestTicket_nobodyPaid)
        } else {
            pluralStringResource(Res.plurals.label_requestTicket_paidCount, paidCount, paidCount)
        }
    is PaymentRequestTicket.Status.Dm ->
        stringResource(if (isPaid) Res.string.label_dmRequest_paid else Res.string.label_dmRequest_notPaid)
}

/** "You paid $46.60", with " · Nov 21" once [PaymentRequestTicket.Action.Paid.paidOn] is known. */
@Composable
fun PaymentRequestTicket.Action.Paid.text(): String {
    val paid = stringResource(Res.string.label_sharePayment_self, amount)
    return paidOn?.let { stringResource(Res.string.label_requestTicket_paidOn, paid, it) } ?: paid
}

/**
 * What a screen reader says for the whole ticket, in reading order: "Request, $46.60 each, Dinner,
 * From Sam · anyone in the group, 1 paid, Pay $46.60". A sealed title is never spoken.
 */
@Composable
fun PaymentRequestTicket.spokenText(includeFoot: Boolean = true): String {
    val action = when (val action = action) {
        is PaymentRequestTicket.Action.Pay -> action.label
        is PaymentRequestTicket.Action.Paid -> action.text()
        is PaymentRequestTicket.Action.Collected ->
            "${stringResource(Res.string.label_requestTicket_collected)} ${action.total}"
        PaymentRequestTicket.Action.None -> ""
    }
    return listOf(
        stringResource(Res.string.label_paymentRequest_card),
        headline.text(),
        title.orEmpty(),
        from.orEmpty(),
        if (includeFoot) status.text() else "",
        if (includeFoot) action else "",
    ).filter { it.isNotEmpty() }.joinToString(", ")
}
