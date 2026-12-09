package com.flipcash.app.funding

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The Labs "Enable Coinbase" toggle (`override`) against what the server offers. */
class OnRampAvailabilityTest {

    @Test
    fun `unset follows the server`() {
        assertTrue(coinbaseOnRampAvailable(serverOffers = true, override = null))
        assertFalse(coinbaseOnRampAvailable(serverOffers = false, override = null))
    }

    @Test
    fun `off hides the onramp the server offers`() {
        assertFalse(coinbaseOnRampAvailable(serverOffers = true, override = false))
    }

    @Test
    fun `on offers the onramp the server does not`() {
        assertTrue(coinbaseOnRampAvailable(serverOffers = false, override = true))
        assertTrue(coinbaseOnRampAvailable(serverOffers = true, override = true))
    }

    @Test
    fun `the onramp is not known to be off before the flags resolve`() {
        assertFalse(coinbaseOnRampOff(flagsResolved = false, serverOffers = false, override = null))
    }

    @Test
    fun `the onramp is off once the flags resolve without it`() {
        assertTrue(coinbaseOnRampOff(flagsResolved = true, serverOffers = false, override = null))
        assertFalse(coinbaseOnRampOff(flagsResolved = true, serverOffers = true, override = null))
    }

    @Test
    fun `an explicit override decides off without the flags`() {
        assertTrue(coinbaseOnRampOff(flagsResolved = false, serverOffers = true, override = false))
        assertFalse(coinbaseOnRampOff(flagsResolved = false, serverOffers = false, override = true))
        assertTrue(coinbaseOnRampOff(flagsResolved = true, serverOffers = true, override = false))
        assertFalse(coinbaseOnRampOff(flagsResolved = true, serverOffers = false, override = true))
    }

    @Test
    fun `the onramp's state is settled once the flags resolve, or when an override is set`() {
        assertFalse(coinbaseOnRampSettled(flagsResolved = false, override = null))
        assertTrue(coinbaseOnRampSettled(flagsResolved = true, override = null))
        assertTrue(coinbaseOnRampSettled(flagsResolved = false, override = true))
        assertTrue(coinbaseOnRampSettled(flagsResolved = false, override = false))
    }
}
