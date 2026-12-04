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
