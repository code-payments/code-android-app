package com.flipcash.app.messenger.internal.request

import com.flipcash.app.tokens.CollectionFundingLine
import com.flipcash.app.tokens.CollectionFundingSlot

// The Pay tray's state, opened from a collection ticket in a group or a tip DM. Mirrors iOS
// `PaymentRequestPayTray.swift`. Types only: the Pay tray slice builds the content and the tray.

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
    /** The funding line; null while the plan loads. */
    val funding: CollectionFundingLine?,
    /** The currency menu's rows; empty when the pill is hidden. */
    val currencies: List<PaymentRequestPayCurrencyRow>,
    val slot: PaymentRequestPayTraySlot,
)
