package com.flipcash.shared.chat.ui.request

import androidx.compose.ui.geometry.Rect
import com.getcode.opencode.model.core.ID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The send flight's phases and timings (spec R6): the ticket lifts off the tray, settles into its
 * slot in the thread on one spring, and lands. The motion itself is drawn by the overlay; this holds
 * the rules it follows.
 */
class RequestSendFlightTest {

    private val id: ID = listOf<Byte>(1, 2, 3)
    private val other: ID = listOf<Byte>(9)
    private val source = Rect(16f, 400f, 376f, 640f)
    private val slot = Rect(120f, 700f, 384f, 900f)

    private fun launched(reduced: Boolean = false) = RequestSendFlight().also {
        it.launch(id, source, reduced)
    }

    @Test
    fun startsIdleAndHoldsNothing() {
        val flight = RequestSendFlight()
        assertEquals(FlightPhase.Idle, flight.phase)
        assertFalse(flight.holdsRow(id))
        assertFalse(flight.holdsLabel(id))
        assertEquals(1f, flight.rowAlpha(id))
    }

    @Test
    fun launchLiftsAndHoldsTheRowAndItsLabel() {
        val flight = launched()
        assertEquals(FlightPhase.Lifting, flight.phase)
        assertTrue(flight.holdsRow(id))
        assertTrue(flight.holdsLabel(id))
        assertEquals(0f, flight.rowAlpha(id))
        assertEquals(source, flight.source)
    }

    @Test
    fun onlyTheLaunchedRequestIsHeld() {
        val flight = launched()
        assertFalse(flight.holdsRow(other))
        assertFalse(flight.holdsLabel(other))
        assertEquals(1f, flight.rowAlpha(other))
    }

    @Test
    fun aSecondLaunchWhileOneFliesIsIgnored() {
        val flight = launched()
        assertFalse(flight.launch(other, Rect(0f, 0f, 1f, 1f), reducedMotion = false))
        assertTrue(flight.holdsRow(id))
        assertFalse(flight.holdsRow(other))
    }

    @Test
    fun theSlotIsTakenFromTheLaunchedRequestOnly() {
        val flight = launched()
        flight.reportSlot(other, slot)
        assertNull(flight.slot)
        flight.reportSlot(id, slot)
        assertEquals(slot, flight.slot)
    }

    @Test
    fun settleNeedsTheSlot() {
        val flight = launched()
        assertFalse(flight.beginSettle())
        assertEquals(FlightPhase.Lifting, flight.phase)
        flight.reportSlot(id, slot)
        assertTrue(flight.beginSettle())
        assertEquals(FlightPhase.Settling, flight.phase)
        assertTrue(flight.holdsRow(id))
    }

    @Test
    fun landingShowsTheRowAtOnceAndReleasesTheLabel() {
        val flight = launched()
        flight.reportSlot(id, slot)
        flight.beginSettle()
        flight.land()
        assertEquals(FlightPhase.Landed, flight.phase)
        assertFalse(flight.holdsRow(id))
        assertFalse(flight.holdsLabel(id))
        assertEquals(1f, flight.rowAlpha(id))
    }

    @Test
    fun aFlightWithNoSlotLandsFromLifting() {
        val flight = launched()
        assertTrue(flight.land())
        assertEquals(FlightPhase.Landed, flight.phase)
        assertFalse(flight.holdsRow(id))
    }

    @Test
    fun finishClearsTheFlight() {
        val flight = launched()
        flight.reportSlot(id, slot)
        flight.beginSettle()
        flight.land()
        flight.finish()
        assertEquals(FlightPhase.Idle, flight.phase)
        assertNull(flight.requestId)
        assertNull(flight.slot)
        assertTrue(flight.launch(other, source, reducedMotion = false))
    }

    @Test
    fun reducedMotionSkipsTheFlightAndFadesTheRowInAtItsSlot() {
        val flight = launched(reduced = true)
        assertEquals(FlightPhase.Fading, flight.phase)
        // The row fades in on a hand-driven clock; the flying copy never draws.
        assertFalse(flight.holdsRow(id))
        assertTrue(flight.holdsLabel(id))
        flight.fadeElapsedMillis = 0
        assertEquals(0f, flight.rowAlpha(id))
        flight.fadeElapsedMillis = RequestSendFlightMotion.LandedFadeMillis / 2
        assertEquals(0.5f, flight.rowAlpha(id), 0.001f)
        flight.fadeElapsedMillis = RequestSendFlightMotion.LandedFadeMillis
        assertEquals(1f, flight.rowAlpha(id))
        flight.land()
        assertEquals(FlightPhase.Landed, flight.phase)
        assertFalse(flight.holdsLabel(id))
    }

    @Test
    fun fadeAlphaRunsLinearlyAndClamps() {
        assertEquals(0f, fadeInAlpha(-5, 150))
        assertEquals(0f, fadeInAlpha(0, 150))
        assertEquals(0.5f, fadeInAlpha(75, 150), 0.001f)
        assertEquals(1f, fadeInAlpha(150, 150))
        assertEquals(1f, fadeInAlpha(900, 150))
        assertEquals(1f, fadeInAlpha(0, 0))
    }

    @Test
    fun timingsFollowTheSpec() {
        // 2b: the tray and scrim leave on 0.26 s, bounce 0; 2c: the settle is 0.40 s, bounce 0.12.
        assertEquals(0.26f, RequestSendFlightMotion.Lift.duration)
        assertEquals(0f, RequestSendFlightMotion.Lift.bounce)
        assertEquals(0.40f, RequestSendFlightMotion.Settle.duration)
        assertEquals(0.12f, RequestSendFlightMotion.Settle.bounce)
        assertEquals(0.88f, RequestSendFlightMotion.Settle.dampingRatio, 0.0001f)
        // 2d: Delivered fades in over 0.15 s. The lift is 1.0 to 1.02 and a 14% shadow.
        assertEquals(150, RequestSendFlightMotion.LandedFadeMillis)
        assertEquals(1.02f, RequestSendFlightMotion.LiftScale)
        assertEquals(0.14f, RequestSendFlightMotion.LiftShadowAlpha)
    }

    @Test
    fun liftProgressScalesAndShadowsOnlyWhileTheTicketIsUp() {
        // At rest on the tray nothing is lifted; fully lifted and not yet settling, both are at their peak.
        assertEquals(1f, flightScale(lift = 0f, settle = 0f))
        assertEquals(RequestSendFlightMotion.LiftScale, flightScale(lift = 1f, settle = 0f))
        assertEquals(0f, flightShadowAlpha(lift = 0f, settle = 0f))
        assertEquals(RequestSendFlightMotion.LiftShadowAlpha, flightShadowAlpha(lift = 1f, settle = 0f))
        // Settled: back to 1.0 with no shadow, as a delivered bubble sits.
        assertEquals(1f, flightScale(lift = 1f, settle = 1f))
        assertEquals(0f, flightShadowAlpha(lift = 1f, settle = 1f))
        // The settle spring may overshoot (bounce 0.12): scale and shadow never go negative.
        assertTrue(flightScale(lift = 1f, settle = 1.05f) >= 0.99f)
        assertEquals(0f, flightShadowAlpha(lift = 1f, settle = 1.05f))
    }

    @Test
    fun theBylineOpensGentlyAndIsDoneBeforeTheTicketCanLand() {
        // The byline's row (about 20 dp) opens while the ticket lifts, never during the settle, so the
        // rows under the title move at most a dp a frame and the landing swap has nothing left to move.
        val bylineRowDp = 20f
        val frameMillis = 1_000f / 60f
        assertTrue(
            bylineRowDp * frameMillis / RequestSendFlightMotion.BylineRevealMillis <= 1f,
            "the byline row opens faster than 1 dp a frame",
        )
        val earliestLandingMillis =
            (RequestSendFlightMotion.Lift.duration + RequestSendFlightMotion.Settle.duration) * 1_000f
        assertTrue(
            RequestSendFlightMotion.BylineRevealMillis <= earliestLandingMillis,
            "the byline is still opening when the row swaps in",
        )
    }

    // ---------------------------------------------------------------
    // Settled: the signal the notification prompt waits on
    // ---------------------------------------------------------------

    @Test
    fun settledFiresOnceWithTheIdOnlyWhenTheFlightFinishes() {
        val settled = mutableListOf<ID>()
        val flight = RequestSendFlight(onSettled = { settled += it })

        flight.launch(id, source, reducedMotion = false)
        flight.reportSlot(id, slot)
        flight.beginSettle()
        flight.land()
        assertEquals(emptyList(), settled, "landed but the label has not arrived")

        flight.finish()
        flight.finish()
        assertEquals(listOf(id), settled)
    }

    @Test
    fun aLaunchTheFlightRefusesStillReleasesThatRequest() {
        val settled = mutableListOf<ID>()
        val flight = RequestSendFlight(onSettled = { settled += it })

        flight.launch(id, source, reducedMotion = false)
        assertFalse(flight.launch(other, source, reducedMotion = false))

        // The refused ticket will not fly, so what waits on it is released; the live flight is not.
        assertEquals(listOf(other), settled)
        assertEquals(id, flight.requestId)
    }

    @Test
    fun aRefusedLaunchForTheRequestAlreadyFlyingDoesNotReleaseIt() {
        val settled = mutableListOf<ID>()
        val flight = RequestSendFlight(onSettled = { settled += it })

        flight.launch(id, source, reducedMotion = false)
        assertFalse(flight.launch(id, source, reducedMotion = false))

        assertEquals(emptyList(), settled)
        flight.finish()
        assertEquals(listOf(id), settled)
    }

    @Test
    fun finishingAnIdleFlightSettlesNothing() {
        val settled = mutableListOf<ID>()
        val flight = RequestSendFlight(onSettled = { settled += it })

        flight.finish()

        assertEquals(emptyList(), settled)
    }
}
