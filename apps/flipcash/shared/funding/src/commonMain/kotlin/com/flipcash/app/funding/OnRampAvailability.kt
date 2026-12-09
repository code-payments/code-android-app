package com.flipcash.app.funding

/**
 * Whether the Coinbase (Google Pay) onramp is offered.
 *
 * [serverOffers] is whether the supported providers include Coinbase. [override] is the Labs
 * "Enable Coinbase" toggle: null while it is unset, and the account follows [serverOffers]; `false`
 * hides the onramp the server offers (so a US account can reach the non-US USDC deposit paths), and
 * `true` offers it where the server does not. Any build with the beta override unlocked can set it.
 */
fun coinbaseOnRampAvailable(serverOffers: Boolean, override: Boolean?): Boolean =
    override ?: serverOffers

/**
 * Whether the onramp is known to be off, which is what asks a payer who is short for a USDC deposit
 * in place of a Google Pay top-up. Not the same as `!coinbaseOnRampAvailable`: that is also true
 * before the server's flags have loaded, and a payer whose onramp is on must not be sent to a
 * deposit by that default. [flagsResolved] is whether the server's flags (or their cached copy) have
 * been read; an explicit [override] counts without them.
 */
fun coinbaseOnRampOff(flagsResolved: Boolean, serverOffers: Boolean, override: Boolean?): Boolean =
    if (override != null) !override else flagsResolved && !serverOffers

/**
 * Whether [coinbaseOnRampOff] is an answer yet: "not off" before the flags load means "not known",
 * and the same value after they say the onramp is on. A caller that must tell the two apart (the
 * payment method sheet, which routes a short payer by it) waits for this first. An explicit
 * [override] settles it at once.
 */
fun coinbaseOnRampSettled(flagsResolved: Boolean, override: Boolean?): Boolean =
    override != null || flagsResolved
