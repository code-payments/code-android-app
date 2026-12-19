package com.flipcash.app.messenger.internal.request

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.flipcash.app.tokens.CollectionFundingFormatter
import com.flipcash.app.tokens.CollectionFundingLine
import com.flipcash.app.tokens.CollectionFundingPlan
import com.flipcash.app.tokens.CollectionFundingSlot
import com.flipcash.app.tokens.FundingBalance
import com.flipcash.features.messenger.R
import com.getcode.util.resources.ResourceHelper

// The Pay tray's state, opened from a collection ticket in a group or a tip DM. Mirrors iOS
// `PaymentRequestPayTray.swift`.

/**
 * A page of the one Pay tray, for a group collection or a tip-DM request. Every next step is a page
 * of the same tray; trays never stack.
 */
internal sealed interface PaymentRequestPayTrayPage {
    /** "Pay Sam": the amount, the note, the currency pill, the funding line and the slot. */
    data object Pay : PaymentRequestPayTrayPage

    /** "Payment Details": "Sam Gets", "You’ll Use" and "Total", opened from the funding line. */
    data object PaymentDetails : PaymentRequestPayTrayPage

    /**
     * "Add Money": "You need $7.90 more to pay Sam." over the Deposit USDC and Pay Sam Another Way
     * rows.
     */
    data object AddMoney : PaymentRequestPayTrayPage

    /** "Paying Sam": the requester's avatar inside the ring, with no close and no cancel. */
    data object Finishing : PaymentRequestPayTrayPage

    /** "Paid" over "Payment sent", held before the tray closes into the ticket. */
    data object Paid : PaymentRequestPayTrayPage

    /**
     * Added money hasn't arrived: "Your [topUp] is still on its way" over "You won’t be charged
     * again.", with the slot [PaymentRequestPayTraySlot.TryAgain].
     */
    data class TopUpPending(val topUp: String) : PaymentRequestPayTrayPage

    /**
     * The top-up arrived but the payment failed: "Your [topUp] is safe in your [currencyName]" over
     * "Sam wasn’t paid. Swipe to try again.", with the slot [PaymentRequestPayTraySlot.SwipeToPay].
     */
    data class Retry(val topUp: String, val currencyName: String) : PaymentRequestPayTrayPage
}

/**
 * What fills the Pay page's slot. [from] maps the vectors' two slots, which assume the rail is
 * available; the rest come from the tray's own state.
 */
internal enum class PaymentRequestPayTraySlot {
    /** "Swipe to Pay". */
    SwipeToPay,

    /** The platform pay button, whose sheet is the confirmation. */
    PayButton,

    /** "Add Money", which opens [PaymentRequestPayTrayPage.AddMoney], when short with no rail. */
    AddMoney,

    /** "Pay Sam Another Way", over today's limit. */
    PayAnotherWay,

    /** "Try Again", which checks a pending top-up and never places a second order. */
    TryAgain,
    ;

    companion object {
        /** The slot for [slot] when the rail is available. */
        fun from(slot: CollectionFundingSlot): PaymentRequestPayTraySlot = when (slot) {
            CollectionFundingSlot.SwipeToPay -> SwipeToPay
            CollectionFundingSlot.PayButton -> PayButton
        }
    }
}

/** The line under the Pay page's amount. */
internal sealed interface PaymentRequestPayTrayNote {
    /** "For " and the title as typed; never shown for an untitled request or a DM. */
    data class Title(val title: String) : PaymentRequestPayTrayNote

    /**
     * The red short note, as "You’re $7.90 short", which replaces the title when no rail can close
     * the gap.
     */
    data class Short(val short: String) : PaymentRequestPayTrayNote

    /** The red "Over today’s limit", which replaces the title before any swipe. */
    data object OverLimit : PaymentRequestPayTrayNote
}

/** One row of the currency menu the pill opens, headed "Pay Sam In". */
internal data class PaymentRequestPayCurrencyRow(
    /** The currency's id, as the funding plan names it. */
    val id: String,
    val name: String,
    /** The balance held, as "$82.10". */
    val balance: String,
    /**
     * What paying in this currency costs: "no fee", "~$0.51 fee" or "Google Pay adds $7.90"; null
     * when no plan can be made in it, and the row then shows the balance alone.
     */
    val cost: String?,
    val isSelected: Boolean,
    /** The currency's coin image, as the token cache holds it; null draws the placeholder. */
    val image: Any? = null,
) {
    /** The row's second line: "$82.10 · no fee". */
    val detail: String get() = if (cost == null) balance else "$balance · $cost"
}

/** What the Pay page draws. */
internal data class PaymentRequestPayTrayContent(
    /** "Pay Sam". */
    val title: String,
    /** The request's amount, two decimals: "$90.00". */
    val amount: String,
    /** Null for an untitled request with nothing red to say. */
    val note: PaymentRequestPayTrayNote?,
    /**
     * The one currency the requester gets, as "Dollars"; null hides the pill, as when the viewer
     * holds only Dollars or nothing.
     */
    val pill: String?,
    /** The pill's coin image; null with [pill], and for a currency the cache has no image of. */
    val pillImage: Any? = null,
    /** The funding line; null while the plan loads. */
    val funding: CollectionFundingLine?,
    /** The currency menu's rows; empty when the pill is hidden. */
    val currencies: List<PaymentRequestPayCurrencyRow>,
    val slot: PaymentRequestPayTraySlot,
)

/** "Pay Sam". */
internal fun payTrayTitle(payee: String, resources: ResourceHelper): String =
    resources.getString(R.string.title_payTray, payee)

/** The note's text: "For lift tickets", "You’re $7.90 short" or "Over today’s limit". */
internal fun PaymentRequestPayTrayNote.text(resources: ResourceHelper): String = when (this) {
    is PaymentRequestPayTrayNote.Title -> resources.getString(R.string.label_payTrayFor, title)
    is PaymentRequestPayTrayNote.Short -> short
    PaymentRequestPayTrayNote.OverLimit -> resources.getString(R.string.label_payTrayOverLimit)
}

/**
 * The Pay page for a payment to [payee] of [amount]. Mirrors iOS `PaymentRequestPayTrayContent.make`.
 *
 * @param payee the requester's first name, as "Sam".
 * @param amount the request's amount, two decimals.
 * @param title the request's title as typed; null or empty for a DM or an untitled request.
 * @param funding the plan and the inputs it was made from; null while it loads, and for a payment
 *   the planner doesn't fund.
 * @param offersRail whether Google Pay can add money here.
 * @param isOverLimit whether the payment is over today's send limit before any swipe.
 */
internal fun payTrayContent(
    payee: String,
    amount: String,
    title: String?,
    funding: PaymentRequestPayFunding?,
    offersRail: Boolean,
    isOverLimit: Boolean,
    resources: ResourceHelper,
): PaymentRequestPayTrayContent {
    val titleNote = title?.takeIf { it.isNotEmpty() }?.let(PaymentRequestPayTrayNote::Title)
    val pill = funding?.takeIf { it.showsPill }?.let { it.nameOf(it.plan.payingCurrency) }
    val currencies = if (pill == null) emptyList() else funding.currencyRows

    fun content(note: PaymentRequestPayTrayNote?, line: CollectionFundingLine?, slot: PaymentRequestPayTraySlot) =
        PaymentRequestPayTrayContent(
            title = payTrayTitle(payee, resources),
            amount = amount,
            note = note,
            pill = pill,
            pillImage = funding?.takeIf { pill != null }?.let { it.imageOf(it.plan.payingCurrency) },
            funding = line,
            currencies = currencies,
            slot = slot,
        )

    if (isOverLimit) return content(PaymentRequestPayTrayNote.OverLimit, null, PaymentRequestPayTraySlot.PayAnotherWay)
    if (funding == null) return content(titleNote, null, PaymentRequestPayTraySlot.SwipeToPay)
    val line = funding.line
    if (funding.plan.topUpMicros > 0 && !offersRail) {
        return content(
            note = line.shortBy?.let(PaymentRequestPayTrayNote::Short) ?: titleNote,
            line = null,
            slot = PaymentRequestPayTraySlot.AddMoney,
        )
    }
    return content(titleNote, line.takeIf { it.lines.isNotEmpty() }, PaymentRequestPayTraySlot.from(line.slot))
}

/**
 * A collection's funding plan with the exact inputs it was made from: the balances, the rail's
 * minimum and each currency's name. The funding line and the currency menu read these, so "Uses all
 * your", ", the minimum" and the names agree with the plan. Mirrors iOS `PaymentRequestPayFunding`.
 *
 * @param amountMicros the collection's amount, the one [plan] was made for.
 * @param dollarsId the id of the Dollars currency.
 */
internal class PaymentRequestPayFunding(
    val plan: CollectionFundingPlan,
    val amountMicros: Long,
    val balances: List<FundingBalance>,
    val minimumTopUpMicros: Long,
    val dollarsId: String,
    val nameOf: (String) -> String,
    val formatter: CollectionFundingFormatter,
    /** A currency's coin image; the default has none, so a row draws the placeholder. */
    val imageOf: (String) -> Any? = { null },
) {
    /** The funding line under the amount. */
    val line: CollectionFundingLine by lazy {
        formatter.fundingLine(plan, amountMicros, balances, minimumTopUpMicros, nameOf)
    }

    /** Whether the pill shows: the viewer holds a currency other than Dollars, or pays in one. */
    val showsPill: Boolean
        get() = plan.payingCurrency != dollarsId || balances.any { it.id != dollarsId && it.fiatMicros > 0 }

    /**
     * The currency menu's rows: Dollars, then each balance held, then the paying currency if it's
     * none of those, in the balances' order. The selected row's cost is read from [plan] itself, so
     * it agrees with the funding line and the slot; a currency no plan can be made in has no cost.
     */
    val currencyRows: List<PaymentRequestPayCurrencyRow> by lazy {
        val ids = mutableListOf(dollarsId)
        for (balance in balances) {
            if (balance.fiatMicros > 0 && balance.id !in ids) ids += balance.id
        }
        if (plan.payingCurrency !in ids) ids += plan.payingCurrency
        val held = balances.groupBy { it.id }.mapValues { (_, same) -> same.first().fiatMicros }
        ids.map { id ->
            PaymentRequestPayCurrencyRow(
                id = id,
                name = nameOf(id),
                balance = formatter.amount(held[id] ?: 0L),
                cost = cost(id),
                isSelected = id == plan.payingCurrency,
                image = imageOf(id),
            )
        }
    }

    private fun cost(id: String): String? {
        if (id == plan.payingCurrency) return formatter.menuCost(plan)
        return runCatching {
            formatter.menuCosts(listOf(id), amountMicros, minimumTopUpMicros, dollarsId, balances)[id]
        }.getOrNull()
    }

    /**
     * The swipe's spoken label: "Pay Sam 90 dollars in Dollars, plus about 51 cents in fees." The
     * fee clause reads the fee as the funding line does, and is left out when it costs nothing.
     */
    fun swipeLabel(payee: String, resources: ResourceHelper): String {
        val pays = formatter.spoken(amountMicros)
        val name = nameOf(plan.payingCurrency)
        val fee = formatter.spokenConversionFee(plan.totalFeeMicros)
            ?: return resources.getString(R.string.cd_payTraySwipe, payee, pays, name)
        return resources.getString(R.string.cd_payTraySwipeWithFee, payee, pays, name, fee)
    }

    /**
     * Payment Details' footer (R14): "Google Pay adds $5.00, the least it can add. The other $2.10
     * stays in your Dollars." for a top-up at the rail's own minimum, read from the planner's
     * converted [minimumTopUpMicros]; the second sentence drops when the payment uses all of it.
     * Null for any other top-up. Mirrors iOS `CollectionFundingLine.minimumFooter`.
     */
    fun minimumFooter(rail: String, resources: ResourceHelper): String? {
        if (plan.topUpMicros <= 0 || plan.topUpMicros != minimumTopUpMicros) return null
        val added = formatter.amount(plan.topUpMicros)
        val used = plan.legs.sumOf { it.dollarsSplit?.fromTopUpMicros ?: 0L }
        val left = plan.topUpMicros - used
        if (left <= 0) return resources.getString(R.string.label_payTrayDetailsMinimum, rail, added)
        return resources.getString(
            R.string.label_payTrayDetailsMinimumLeft,
            rail,
            added,
            formatter.amount(left),
            dollarsName,
        )
    }

    /** The name of the balance a top-up lands in, "Dollars". */
    val dollarsName: String get() = nameOf(dollarsId)

    /** The amount, spoken: "90 dollars". */
    val spokenAmount: String get() = formatter.spoken(amountMicros)

    /**
     * The Add Money page's message, "You need $7.90 more to pay Sam.", with the shortfall rounded up
     * so it never reads less than is missing; null when nothing is short.
     */
    fun needMore(payee: String, resources: ResourceHelper): String? =
        plan.shortfallMicros.takeIf { it > 0 }?.let {
            resources.getString(R.string.label_payTrayNeedMore, formatter.amountRoundedUp(it), payee)
        }

    /** The pay button's hint: "Adds 7 dollars 90 cents, then pays Sam 90 dollars." */
    fun payButtonHint(payee: String, resources: ResourceHelper): String =
        resources.getString(
            R.string.cd_payTrayPayButtonHint,
            formatter.spoken(plan.topUpMicros),
            payee,
            formatter.spoken(amountMicros),
        )
}

/**
 * The page the payment's state puts over the tray's own path, or null to show the path's page.
 * Paid wins over a running payment, which wins over a top-up still on its way, which wins over a
 * payment that failed after its top-up landed.
 *
 * @param topUpStillOnItsWay the added amount, as "$5.00", when it hasn't arrived.
 * @param topUpSafe the added amount, when it arrived but the payment after it was refused.
 * @param dollarsName the name of the balance a top-up lands in.
 */
internal fun payTrayPhase(
    isPaid: Boolean,
    isRunning: Boolean,
    topUpStillOnItsWay: String?,
    topUpSafe: String?,
    dollarsName: String,
): PaymentRequestPayTrayPage? = when {
    isPaid -> PaymentRequestPayTrayPage.Paid
    isRunning -> PaymentRequestPayTrayPage.Finishing
    topUpStillOnItsWay != null -> PaymentRequestPayTrayPage.TopUpPending(topUpStillOnItsWay)
    topUpSafe != null -> PaymentRequestPayTrayPage.Retry(topUpSafe, dollarsName)
    else -> null
}

/**
 * Whether this page holds the tray open: "Paying Sam" and "Paid" show no X and can't be swiped
 * away, from the ring's first frame until the tray closes into the ticket.
 */
internal val PaymentRequestPayTrayPage.holdsTray: Boolean
    get() = this == PaymentRequestPayTrayPage.Finishing || this == PaymentRequestPayTrayPage.Paid

/** What TalkBack announces as this page arrives: "Paying Sam", then "Paid. Payment sent." */
internal fun PaymentRequestPayTrayPage.announcement(payee: String, resources: ResourceHelper): String? = when (this) {
    PaymentRequestPayTrayPage.Finishing -> resources.getString(R.string.title_payTrayPaying, payee)
    PaymentRequestPayTrayPage.Paid -> resources.getString(R.string.announce_payTrayPaid)
    else -> null
}

/**
 * The haptic for the tray moving from [from] to [to]: the success tick as the ring lands on Paid
 * (R19), the error buzz as the Retry page takes over (R21). Staying on a page or leaving one is
 * silent, so a recomposition or a Retry that stays up never repeats it. A null is the plain Pay
 * page, so null to Retry or Paid still fires; the sheet seeds [from] with the first page it shows,
 * which keeps a first show or a rotation silent.
 */
internal fun payTrayHaptic(from: PaymentRequestPayTrayPage?, to: PaymentRequestPayTrayPage?): HapticFeedbackType? = when {
    to == from -> null
    to == PaymentRequestPayTrayPage.Paid -> HapticFeedbackType.Confirm
    to is PaymentRequestPayTrayPage.Retry && from !is PaymentRequestPayTrayPage.Retry -> HapticFeedbackType.Reject
    else -> null
}
