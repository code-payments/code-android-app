package com.flipcash.app.funding

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Port of iOS `BetaFlagsTests.forceOnrampOff_overridesEveryOnrampSource`. */
class OnRampAvailabilityTest {

    @Test
    fun `the server value decides when nothing is forced`() {
        assertTrue(coinbaseOnRampAvailable(serverOffers = true, forceOff = false))
        assertFalse(coinbaseOnRampAvailable(serverOffers = false, forceOff = false))
    }

    @Test
    fun `force off hides the onramp the server offers`() {
        assertFalse(coinbaseOnRampAvailable(serverOffers = true, forceOff = true))
    }

    @Test
    fun `force off never turns the onramp on`() {
        assertFalse(coinbaseOnRampAvailable(serverOffers = false, forceOff = true))
    }

    @Test
    fun `the onramp is not known to be off before the flags resolve`() {
        assertFalse(coinbaseOnRampOff(flagsResolved = false, serverOffers = false, forceOff = false))
    }

    @Test
    fun `the onramp is off once the flags resolve without it`() {
        assertTrue(coinbaseOnRampOff(flagsResolved = true, serverOffers = false, forceOff = false))
        assertFalse(coinbaseOnRampOff(flagsResolved = true, serverOffers = true, forceOff = false))
    }

    @Test
    fun `the onramp's state is settled once the flags resolve, or when a debug build forces it off`() {
        assertFalse(coinbaseOnRampSettled(flagsResolved = false, forceOff = false))
        assertTrue(coinbaseOnRampSettled(flagsResolved = true, forceOff = false))
        assertTrue(coinbaseOnRampSettled(flagsResolved = false, forceOff = true))
    }

    @Test
    fun `force off counts without the flags`() {
        assertTrue(coinbaseOnRampOff(flagsResolved = false, serverOffers = true, forceOff = true))
    }
}
