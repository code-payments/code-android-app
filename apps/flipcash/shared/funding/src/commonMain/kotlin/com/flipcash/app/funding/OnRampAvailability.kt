package com.flipcash.app.funding

/**
 * Whether the Coinbase (Google Pay) onramp is offered.
 *
 * [serverOffers] is what the server's supported providers say. [forceOff] is the debug-only
 * "Force Onramp Off" flag, which lets a debug build reach the USDC deposit paths the onramp
 * otherwise sits in front of. [isDebug] gates it: a release build reads the server value only,
 * whatever a stored flag says.
 */
fun coinbaseOnRampAvailable(serverOffers: Boolean, forceOff: Boolean, isDebug: Boolean): Boolean =
    if (isDebug && forceOff) false else serverOffers

/**
 * Whether the onramp is known to be off, which is what asks a payer who is short for a USDC deposit
 * in place of a Google Pay top-up. Not the same as `!coinbaseOnRampAvailable`: that is also true
 * before the server's flags have loaded, and a payer whose onramp is on must not be sent to a
 * deposit by that default. [flagsResolved] is whether the server's flags (or their cached copy) have
 * been read; a debug build's [forceOff] counts without them.
 */
fun coinbaseOnRampOff(flagsResolved: Boolean, serverOffers: Boolean, forceOff: Boolean, isDebug: Boolean): Boolean =
    if (isDebug && forceOff) true else flagsResolved && !serverOffers
