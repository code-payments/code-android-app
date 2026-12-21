package com.flipcash.shared.chat.ui.request

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.flipcash.shared.chat.ui.ChatStyle
import com.getcode.opencode.model.core.ID
import com.getcode.theme.DurationBounce
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/**
 * The timings and lift values of the request send flight (spec R6, 2b to 2d). The settle is
 * [com.flipcash.shared.chat.ui.ChatAnimations.delivered]'s physics (0.40 s, bounce 0.12): 0.88
 * damping, 250 stiffness.
 */
object RequestSendFlightMotion {
    /** 2b: the tray and scrim leave and the ticket lifts, 0.26 s, bounce 0. */
    val Lift = DurationBounce(duration = 0.26f, bounce = 0f)

    /** 2c: the ticket narrows to message width and moves to its slot, 0.40 s, bounce 0.12. */
    val Settle = DurationBounce(duration = 0.40f, bounce = 0.12f)

    /** 2d: "Delivered" fades in over 0.15 s. */
    const val LandedFadeMillis = 150

    /** The lifted ticket scales 1.0 to 1.02 and its shadow reaches 14%. */
    const val LiftScale = 1.02f
    const val LiftShadowAlpha = 0.14f

    /** How long a landed row may take to report its slot before the flight lands where it is. */
    const val SlotWaitMillis = 600L

    /**
     * The byline's row opens over this long from the first frame of the lift, so it is fully open before
     * the settle and the landing swap has nothing left to move. Linear, so no frame moves it by much.
     */
    const val BylineRevealMillis = 400
}

/** Where the flight is. */
enum class FlightPhase {
    Idle,

    /** The tray and scrim leave first; the ticket detaches and lifts. */
    Lifting,

    /** The ticket narrows and moves to its slot in the thread. */
    Settling,

    /** The ticket is the row; the label arrives. */
    Landed,

    /** Remove animations: no flight, the row fades in at its slot. */
    Fading,
}

/** [elapsedMillis] of [durationMillis] as a 0..1 fade-in alpha. */
fun fadeInAlpha(elapsedMillis: Int, durationMillis: Int): Float {
    if (durationMillis <= 0) return 1f
    return (elapsedMillis.toFloat() / durationMillis).coerceIn(0f, 1f)
}

/** The lifted ticket's scale: 1.0 on the tray, [RequestSendFlightMotion.LiftScale] up, back to 1.0 settled. */
fun flightScale(lift: Float, settle: Float): Float {
    val held = lift * (1f - settle).coerceIn(0f, 1f)
    return RequestSendFlightMotion.LiftScale * held + (1f - held)
}

/** The lifted ticket's shadow alpha: 0 on the tray, [RequestSendFlightMotion.LiftShadowAlpha] up, gone settled. */
fun flightShadowAlpha(lift: Float, settle: Float): Float =
    RequestSendFlightMotion.LiftShadowAlpha * lift * (1f - settle).coerceIn(0f, 1f)

/**
 * One ticket's flight from the request tray to its row in the thread. It lives above the tray and the
 * thread, since the tray's composition ends the moment it is dismissed. The overlay
 * ([RequestSendFlightOverlay]) draws it; the thread's row and its label stay hidden until it lands.
 */
@Stable
class RequestSendFlight(
    /**
     * Told once a request's ticket is done with the screen: [finish] after it landed and its label
     * arrived, or a [launch] this flight refused (that ticket will not fly). Never before.
     */
    private val onSettled: (ID) -> Unit = {},
) {
    var phase by mutableStateOf(FlightPhase.Idle)
        private set
    var requestId: ID? by mutableStateOf(null)
        private set
    var ticket: PaymentRequestTicket? by mutableStateOf(null)
        private set

    /** The in-tray ticket's bounds in the window. */
    var source: Rect by mutableStateOf(Rect.Zero)
        private set

    /** The thread row's bounds in the window, once it reports them. */
    var slot: Rect? by mutableStateOf(null)
        private set

    /** Counts launches, so the overlay's effect restarts for each. */
    var launches: Int by mutableIntStateOf(0)
        private set

    /** Reduced motion's hand-driven fade clock. */
    var fadeElapsedMillis: Int by mutableIntStateOf(0)

    /** Starts the flight for [requestId]; ignored while another is under way. */
    fun launch(
        requestId: ID,
        source: Rect,
        reducedMotion: Boolean,
        ticket: PaymentRequestTicket? = null,
    ): Boolean {
        if (phase != FlightPhase.Idle) {
            // A refused launch for the id already in the air must not release it: that ticket
            // is still flying and settles through finish().
            if (requestId != this.requestId) onSettled(requestId)
            return false
        }
        this.requestId = requestId
        this.ticket = ticket
        this.source = source
        this.slot = null
        this.fadeElapsedMillis = 0
        this.launches += 1
        this.phase = if (reducedMotion) FlightPhase.Fading else FlightPhase.Lifting
        return true
    }

    fun reportSlot(id: ID, bounds: Rect) {
        if (phase == FlightPhase.Idle || id != requestId) return
        slot = bounds
    }

    /** Lifting to Settling, once the row's slot is known. */
    fun beginSettle(): Boolean {
        if (phase != FlightPhase.Lifting || slot == null) return false
        phase = FlightPhase.Settling
        return true
    }

    fun land(): Boolean {
        if (phase == FlightPhase.Idle || phase == FlightPhase.Landed) return false
        phase = FlightPhase.Landed
        return true
    }

    fun finish() {
        val settled = requestId
        phase = FlightPhase.Idle
        requestId = null
        ticket = null
        slot = null
        fadeElapsedMillis = 0
        if (settled != null) onSettled(settled)
    }

    /** The thread's row for [id] is the flying copy's, so it stays hidden. */
    fun holdsRow(id: ID): Boolean =
        id == requestId && (phase == FlightPhase.Lifting || phase == FlightPhase.Settling)

    /** The row's receipt label waits for the landing (2d). */
    fun holdsLabel(id: ID): Boolean =
        id == requestId && (holdsRow(id) || phase == FlightPhase.Fading)

    fun rowAlpha(id: ID): Float {
        if (id != requestId) return 1f
        return when (phase) {
            FlightPhase.Lifting, FlightPhase.Settling -> 0f
            FlightPhase.Fading -> fadeInAlpha(fadeElapsedMillis, RequestSendFlightMotion.LandedFadeMillis)
            else -> 1f
        }
    }
}

/** The flight above the chat flow; null where there is none (previews, tests). */
val LocalRequestSendFlight = compositionLocalOf<RequestSendFlight?> { null }

/** Marks a thread row as the slot for request [id]: reports its bounds and hides it while it flies. */
fun Modifier.requestFlightSlot(flight: RequestSendFlight?, id: ID): Modifier {
    if (flight == null) return this
    return this
        .onGloballyPositioned { coordinates ->
            if (flight.requestId == id) flight.reportSlot(id, coordinates.boundsInWindow())
        }
        .graphicsLayer { alpha = flight.rowAlpha(id) }
}

/**
 * Draws the flight and drives its phases. Put it above the tray's sheet layer. Under reduced motion
 * ([reduceMotion]) nothing flies: the row fades in at its slot on a hand-driven clock.
 */
@Composable
fun RequestSendFlightOverlay(
    flight: RequestSendFlight,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    ticketContent: @Composable (PaymentRequestTicket, Modifier, Float) -> Unit = { ticket, m, byline ->
        PaymentRequestTicketCard(ticket = ticket, modifier = m, bylineReveal = byline)
    },
) {
    val lift = remember { Animatable(0f) }
    val settle = remember { Animatable(0f) }
    val bylineReveal = remember { Animatable(0f) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current

    // A launch followed by this overlay leaving before the effect below restarts never reaches its
    // `finally`, so release a non-idle flight here too (finish is a no-op while idle).
    DisposableEffect(flight) {
        onDispose { if (flight.phase != FlightPhase.Idle) flight.finish() }
    }

    LaunchedEffect(flight, flight.launches) {
        if (flight.phase == FlightPhase.Idle) return@LaunchedEffect
        try {
            lift.snapTo(0f)
            settle.snapTo(0f)
            bylineReveal.snapTo(0f)
            if (flight.phase == FlightPhase.Fading || reduceMotion) {
                // The hand-driven clock, as the Pay tray's ring uses under Remove animations.
                var start = -1L
                while (flight.fadeElapsedMillis < RequestSendFlightMotion.LandedFadeMillis) {
                    val now = withFrameNanos { it }
                    if (start < 0) start = now
                    flight.fadeElapsedMillis = ((now - start) / 1_000_000L).toInt()
                }
                flight.land()
                // Under reduced motion the label snaps in on the frame after the landing lifts its
                // hold, so wait for that frame before releasing what waits on the receipt.
                withFrameNanos { }
                flight.finish()
                return@LaunchedEffect
            }
            val liftSpec = RequestSendFlightMotion.Lift
            // The byline's space opens with the lift, beside it, not with the settle.
            launch {
                bylineReveal.animateTo(
                    1f,
                    tween(RequestSendFlightMotion.BylineRevealMillis, easing = LinearEasing),
                )
            }
            lift.animateTo(1f, spring(liftSpec.dampingRatio, liftSpec.stiffness))
            withTimeoutOrNull(RequestSendFlightMotion.SlotWaitMillis) {
                while (!flight.beginSettle()) withFrameNanos { }
            }
            if (flight.phase == FlightPhase.Settling) {
                val settleSpec = RequestSendFlightMotion.Settle
                settle.animateTo(1f, spring(settleSpec.dampingRatio, settleSpec.stiffness))
            }
            // No slot (the row never composed): land where it is rather than hang.
            flight.land()
            delay(RequestSendFlightMotion.LandedFadeMillis.toLong())
            flight.finish()
        } finally {
            // The overlay left composition (or the effect was cancelled) mid-flight: the ticket will
            // not land, so release whatever waits on it rather than leak the hold.
            if (flight.phase != FlightPhase.Idle) flight.finish()
        }
    }

    Box(
        modifier
            .fillMaxSize()
            .onGloballyPositioned { origin = it.positionInWindow() },
    ) {
        val ticket = flight.ticket
        val flying = flight.phase == FlightPhase.Lifting || flight.phase == FlightPhase.Settling
        if (flying && ticket != null) {
            val from = flight.source
            val to = flight.slot ?: from
            // The ticket that lands, byline and all: the byline's space opens with the lift, so the
            // ticket is already the row's height before the settle and when it swaps in, and nothing
            // below the head moves while it lands.
            ticketContent(
                ticket.asSent(),
                Modifier
                    .offset {
                        val t = settle.value
                        val x = from.left + (to.left - from.left) * t - origin.x
                        val y = from.top + (to.top - from.top) * t - origin.y
                        IntOffset(x.roundToInt(), y.roundToInt())
                    }
                    .width(
                        with(density) {
                            (from.width + (to.width - from.width) * settle.value).toDp()
                        },
                    )
                    .graphicsLayer {
                        val scale = flightScale(lift.value, settle.value)
                        scaleX = scale
                        scaleY = scale
                        val shadow = flightShadowAlpha(lift.value, settle.value)
                        shadowElevation = 14.dp.toPx() * (shadow / RequestSendFlightMotion.LiftShadowAlpha).coerceIn(0f, 1f)
                        ambientShadowColor = DefaultShadowColor.copy(alpha = shadow)
                        spotShadowColor = DefaultShadowColor.copy(alpha = shadow)
                        shape = ChatStyle.cardShape
                        clip = false
                    },
                bylineReveal.value,
            )
        }
    }
}
