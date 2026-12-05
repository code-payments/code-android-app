package com.flipcash.app.messenger.internal.request

/**
 * Whether Select Payment Method still shows the Deposit USDC row when no deposit can be suggested
 * for the request (no usable rate for its currency, or an amount or balance out of range).
 *
 * The one place this is decided. Pay Another Way never depends on it: the requester's DM is offered
 * whenever its inputs exist.
 */
internal fun showDepositWhenQuoteUnavailable(): Boolean = false
