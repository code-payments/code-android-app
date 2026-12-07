package com.flipcash.app.funding

/**
 * Whether the Coinbase (Google Pay) onramp is offered.
 *
 * [serverOffers] is what the server's supported providers say. [forceOff] is the debug-only
 * "Force Onramp Off" flag, which lets a debug build reach the USDC deposit paths the onramp
 * otherwise sits in front of. A release build has no such flag (its observer is a stub that is
 * always off), so it reads the server value only.
 */
fun coinbaseOnRampAvailable(serverOffers: Boolean, forceOff: Boolean): Boolean =
    if (forceOff) false else serverOffers

/**
 * Whether the onramp is known to be off, which is what asks a payer who is short for a USDC deposit
 * in place of a Google Pay top-up. Not the same as `!coinbaseOnRampAvailable`: that is also true
 * before the server's flags have loaded, and a payer whose onramp is on must not be sent to a
 * deposit by that default. [flagsResolved] is whether the server's flags (or their cached copy) have
 * been read; a debug build's [forceOff] counts without them.
 */
fun coinbaseOnRampOff(flagsResolved: Boolean, serverOffers: Boolean, forceOff: Boolean): Boolean =
    if (forceOff) true else flagsResolved && !serverOffers

/**
 * Whether [coinbaseOnRampOff] is an answer yet: "not off" before the flags load means "not known",
 * and the same value after they say the onramp is on. A caller that must tell the two apart (the
 * payment method sheet, which routes a short payer by it) waits for this first. A debug build's
 * [forceOff] settles it at once.
 */
fun coinbaseOnRampSettled(flagsResolved: Boolean, forceOff: Boolean): Boolean = forceOff || flagsResolved
