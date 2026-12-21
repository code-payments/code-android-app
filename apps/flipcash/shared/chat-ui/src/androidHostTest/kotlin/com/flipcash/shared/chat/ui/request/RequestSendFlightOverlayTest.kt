package com.flipcash.shared.chat.ui.request

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.junit4.createComposeRule
import com.getcode.opencode.model.core.ID
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * When the real overlay reports a request's ticket as settled, which is what the first-message push
 * ask waits on. The overlay is driven on the test clock, so the lift spring, the slot wait and the
 * landed fade run in order with no sleeps; each test asserts the callback has not fired before the
 * flight is over, not only that it fires after.
 */
@RunWith(RobolectricTestRunner::class)
class RequestSendFlightOverlayTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val id: ID = listOf<Byte>(1, 2, 3)
    private val source = Rect(16f, 400f, 376f, 640f)
    private val slot = Rect(120f, 700f, 384f, 900f)

    private val settled = mutableListOf<ID>()
    private val flight = RequestSendFlight(onSettled = { settled += it })
    private var overlayShown by mutableStateOf(true)

    private fun show(reduceMotion: Boolean) {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            if (overlayShown) {
                RequestSendFlightOverlay(
                    flight = flight,
                    reduceMotion = reduceMotion,
                    ticketContent = { _, _, _ -> },
                )
            }
        }
    }

    private fun launch(reducedMotion: Boolean) {
        composeTestRule.runOnIdle {
            assertTrue(flight.launch(id, source, reducedMotion))
            // The real app's writes on the main thread notify the composer through its global write
            // observer; the paused test clock needs the nudge to restart the overlay's effect.
            Snapshot.sendApplyNotifications()
        }
    }

    private fun advance(millis: Long) = composeTestRule.mainClock.advanceTimeBy(millis)

    @Test
    fun `normal motion settles only after the ticket lands and its label fades in`() {
        show(reduceMotion = false)
        launch(reducedMotion = false)
        advance(100)
        assertEquals(emptyList(), settled, "mid-lift")

        composeTestRule.runOnIdle {
            flight.reportSlot(id, slot)
            Snapshot.sendApplyNotifications()
        }
        // Run the lift and the settle spring: the ticket lands, the label has not finished fading.
        var steps = 0
        while (flight.phase != FlightPhase.Landed && steps++ < 400) advance(16)
        assertEquals(FlightPhase.Landed, flight.phase)
        assertEquals(emptyList(), settled, "landed, label still arriving")

        advance(RequestSendFlightMotion.LandedFadeMillis.toLong() + 32)
        assertEquals(listOf(id), settled)
        assertEquals(FlightPhase.Idle, flight.phase)
    }

    @Test
    fun `reduced motion settles after the row's fade, not at launch`() {
        show(reduceMotion = true)
        launch(reducedMotion = true)
        advance(64)
        assertEquals(emptyList(), settled, "the fade is still running")

        advance(RequestSendFlightMotion.LandedFadeMillis.toLong() + 64)
        assertEquals(listOf(id), settled)
        assertEquals(FlightPhase.Idle, flight.phase)
    }

    @Test
    fun `reduced motion waits one frame after landing so the label has arrived before it settles`() {
        show(reduceMotion = true)
        launch(reducedMotion = true)

        var steps = 0
        while (flight.phase != FlightPhase.Landed && steps++ < 100) advance(16)
        assertEquals(FlightPhase.Landed, flight.phase)
        assertEquals(emptyList(), settled, "the frame it lands in lifts the label's hold; not yet settled")

        advance(16)
        assertEquals(listOf(id), settled)
        assertEquals(FlightPhase.Idle, flight.phase)
    }

    @Test
    fun `a launch whose overlay leaves before the effect restarts still releases once`() {
        show(reduceMotion = false)
        composeTestRule.runOnIdle {
            assertTrue(flight.launch(id, source, false))
            overlayShown = false
            // One apply: the overlay's removal and the launch land together, so the launch effect
            // never starts and only the disposal can release the hold.
            Snapshot.sendApplyNotifications()
        }
        advance(32)

        assertEquals(listOf(id), settled)
        assertEquals(FlightPhase.Idle, flight.phase)
    }

    @Test
    fun `a row that never reports its slot settles after the wait runs out, not before`() {
        show(reduceMotion = false)
        launch(reducedMotion = false)
        advance(RequestSendFlightMotion.SlotWaitMillis / 2)
        assertEquals(emptyList(), settled, "still waiting for the slot")

        var steps = 0
        while (flight.phase != FlightPhase.Landed && steps++ < 400) advance(16)
        assertEquals(emptyList(), settled, "landed where it is, label still arriving")

        advance(RequestSendFlightMotion.LandedFadeMillis.toLong() + 32)
        assertEquals(listOf(id), settled)
    }

    @Test
    fun `the overlay leaving composition mid-flight releases the hold once`() {
        show(reduceMotion = false)
        launch(reducedMotion = false)
        advance(100)
        assertEquals(emptyList(), settled)

        overlayShown = false
        composeTestRule.runOnIdle { Snapshot.sendApplyNotifications() }
        advance(32)

        assertEquals(listOf(id), settled)
        assertEquals(FlightPhase.Idle, flight.phase)

        advance(2_000)
        assertEquals(listOf(id), settled, "no second release after the effect is gone")
    }

    @Test
    fun `a second launch while one flies releases that request without disturbing the flight`() {
        show(reduceMotion = false)
        launch(reducedMotion = false)
        val refused: ID = listOf<Byte>(7)
        composeTestRule.runOnIdle { assertEquals(false, flight.launch(refused, source, false)) }

        assertEquals(listOf(refused), settled)
        assertEquals(id, flight.requestId)
    }

    @Test
    fun `a second launch for the id already flying does not release it mid-flight`() {
        show(reduceMotion = false)
        launch(reducedMotion = false)
        composeTestRule.runOnIdle { assertEquals(false, flight.launch(id, source, false)) }
        advance(100)

        assertEquals(emptyList(), settled, "that ticket is still in the air")
        assertEquals(FlightPhase.Lifting, flight.phase)
    }
}
