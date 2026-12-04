package com.flipcash.app.funding

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Port of iOS `BetaFlagsTests.forceOnrampOff_overridesEveryOnrampSource`, plus the release rule. */
class OnRampAvailabilityTest {

    @Test
    fun `the server value decides when nothing is forced`() {
        assertTrue(coinbaseOnRampAvailable(serverOffers = true, forceOff = false, isDebug = true))
        assertFalse(coinbaseOnRampAvailable(serverOffers = false, forceOff = false, isDebug = true))
    }

    @Test
    fun `force off hides the onramp the server offers in a debug build`() {
        assertFalse(coinbaseOnRampAvailable(serverOffers = true, forceOff = true, isDebug = true))
    }

    @Test
    fun `force off never turns the onramp on`() {
        assertFalse(coinbaseOnRampAvailable(serverOffers = false, forceOff = true, isDebug = true))
    }

    @Test
    fun `a release build reads the server value only, whatever the stored flag says`() {
        for (serverOffers in listOf(true, false)) {
            for (forceOff in listOf(true, false)) {
                assertEquals(
                    serverOffers,
                    coinbaseOnRampAvailable(serverOffers, forceOff, isDebug = false),
                    "server=$serverOffers forceOff=$forceOff",
                )
            }
        }
    }
}
