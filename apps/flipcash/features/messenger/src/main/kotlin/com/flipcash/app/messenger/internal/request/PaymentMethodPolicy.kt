package com.flipcash.app.messenger.internal.request

/**
 * Whether Select Payment Method still shows the Deposit USDC row when no deposit can be suggested
 * for the request (no usable rate for its currency, or an amount or balance out of range).
 *
 * Always: the deposit is USDC/USDF at 1:1 and never needs a quote. The screen it opens leaves out
 * the "Needed to pay this request" card, and its bill shows the deposit in USD at 1:1 when the app
 * holds no usable rate (see `DepositOffer.Unavailable`).
 *
 * The one place this is decided. Pay Another Way never depends on it: the requester's DM is offered
 * whenever its inputs exist.
 */
internal fun showDepositWhenQuoteUnavailable(): Boolean = true
