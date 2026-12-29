package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.getcode.theme.CodeTheme
import com.getcode.theme.PredictiveBackEasing
import com.getcode.ui.components.resources.Res
import com.getcode.ui.components.resources.cd_trayBack
import com.getcode.ui.components.resources.cd_trayClose
import com.getcode.ui.components.resources.cd_trayPane
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

/**
 * A tray for a stepped [flow]: the header (the step's [icon], or a [headerTitle] level with the X
 * for a step with no icon), the step's [page] (a [TrayPage]) and its [actions] in a [TrayActionBar].
 *
 * The X goes back a step, or calls [onClose] on the root; with [onClose] null the root shows no X.
 * System back goes back a step too, and on the root falls through to the host. A change of step
 * moves the page (and a changed icon) on M3's shared axis X ([TrayMotion.pageTransition]), and the
 * card grows or shrinks to it on the theme's spatial spring, its top edge moving while the actions
 * stay put. A predictive back gesture scrubs that transition back toward the previous step:
 * letting go finishes it, cancelling it springs the page back.
 *
 * Say which steps' pages bring the keyboard up with [showsKeyboard] (a page that focuses a field as
 * it appears). In a tray sheet, a step to such a page keeps the leaving page and the card where they
 * are until the keyboard starts to move, then moves the page, the card's height and the sheet on
 * the keyboard's own progress, so the card's bottom stays on the keyboard and its top edge makes one
 * move. A step from one to a page without it hides the keyboard at once, and the card resizes on the
 * keyboard's progress. A keyboard that has not started within [TrayMotion.KEYBOARD_WAIT_MILLIS] of a
 * step to such a page ([TrayMotion.COLD_KEYBOARD_WAIT_MILLIS] on its first show), as with a hardware
 * keyboard, lets the step finish on its own motion.
 *
 * This is the card alone. Present it with a tray host: a route marked `TraySheet`, or
 * `InWindowTraySheet`. A page taller than the screen allows scrolls between the header and actions.
 * When the flow moves on to a queued tray, the host's sheet slides off with the finished tray and
 * slides back up with the next one, as if each had been opened on its own.
 *
 * TalkBack names the card by the step's title (the header's, else the page's), and moves to that
 * title when the tray appears and on each change of step.
 *
 * With [sharesElements], the pages sit in one shared transition: a page reads
 * [LocalTraySharedElements] to carry an element across a change of step. Off by default, and with
 * animations off, so other trays lay out as they always have.
 *
 * [sendInFlight] holds the tray as a swipe's send does, for a send no swipe control here is running,
 * such as one still out when the tray is composed again.
 */
@Composable
fun <Step : Any> TrayStack(
    flow: TrayFlow<Step>,
    onClose: (() -> Unit)?,
    actions: (Step) -> List<TrayAction>,
    modifier: Modifier = Modifier,
    icon: (Step) -> TrayIcon? = { null },
    headerTitle: (Step) -> String? = { null },
    showsKeyboard: (Step) -> Boolean = { false },
    style: TrayStyle = TrayStyle.Standard,
    sharesElements: Boolean = false,
    sendInFlight: Boolean = false,
    page: @Composable (Step) -> Unit,
) {
    val cycle = rememberTraySheetCycle()
    if (cycle == null) {
        // No sheet to take down: a queued tray takes the old one's place in the card.
        TrayStackContent(
            flow = flow, generation = flow.generation, step = flow.current,
            canGoBack = flow.canGoBack, movedOn = false, interactive = true,
            close = { flow.close(it) }, onClose = onClose,
            actions = actions, modifier = modifier, icon = icon, headerTitle = headerTitle,
            style = style, showsKeyboard = showsKeyboard, sharesElements = sharesElements, page = page,
            onSendHoldsTrayChanged = {},
            sendInFlight = sendInFlight,
        )
        return
    }

    // In a sheet, a queued tray is a new tray: the sheet slides off with the one that finished, and
    // slides back up with the next. The flow has already moved on, so the outgoing tray's last step
    // stays on screen until the sheet is down.
    val handOff = remember { TrayHandOff(presentedGeneration = flow.generation) }
    val presentedGeneration = handOff.presentedGeneration
    val lastPresented = remember { LastPresentedStep(flow.current, flow.canGoBack) }
    val advancing = flow.generation != presentedGeneration
    val step = if (advancing) lastPresented.step else flow.current
    // While a failed send holds the tray after the queue moved on, its X reads Close and lets the
    // held tray go; while an unheld outgoing tray slides off during a cycle, keep its Back/Close
    // choice so the glyph doesn't flip mid-slide.
    val heldAfterAdvance = advancing && handOff.isHeldBySend
    val canGoBack = when {
        heldAfterAdvance -> false
        advancing -> lastPresented.canGoBack
        else -> flow.canGoBack
    }
    SideEffect {
        if (!advancing) {
            lastPresented.step = flow.current
            lastPresented.canGoBack = flow.canGoBack
        }
    }

    // One loop for the tray's life, not one effect per advance: an advance landing mid-cycle must
    // not cancel the cycle under way, or the sheet could stop at hidden with no cycle to bring it
    // back up. The swap takes the newest tray, and anything that came after it gets a cycle of its own.
    val currentCycle by rememberUpdatedState(cycle)
    LaunchedEffect(flow) {
        while (true) {
            snapshotFlow { flow.generation != handOff.presentedGeneration }.first { it }
            handOff.advance(flow) { swap -> currentCycle(swap) }
        }
    }

    // Keyed so the next tray starts fresh: its own height, page and X, with nothing carried over
    // from the tray before it.
    key(presentedGeneration) {
        TrayStackContent(
            flow = flow, generation = presentedGeneration, step = step,
            // Once the flow has moved on, the tray on screen has no step left to go back to, which
            // a send may hold there: its X and back both let it go to the next tray. While the
            // sheet cycles (or is about to with no send hold), disable the X, back and actions for
            // TalkBack and keyboards too, since the shield only blocks pointers.
            canGoBack = canGoBack, movedOn = heldAfterAdvance,
            interactive = !handOff.isCycling && (!advancing || handOff.isHeldBySend),
            close = { handOff.close(flow, it) }, onClose = onClose,
            actions = actions, modifier = modifier, icon = icon, headerTitle = headerTitle,
            style = style, showsKeyboard = showsKeyboard, sharesElements = sharesElements, page = page,
            onSendHoldsTrayChanged = { handOff.isHeldBySend = it },
            sendInFlight = sendInFlight,
        )
    }
}

private class LastPresentedStep<Step : Any>(var step: Step, var canGoBack: Boolean)

/**
 * The step last seen by the stack's keyboard cue, whether its page showed the keyboard, and whether
 * the change of step away from it cut short a ride of the keyboard ([TrayResizeState.startRide]).
 */
private class TrayKeyboardCue(var step: Any, var wantedKeyboard: Boolean, var leftRide: Boolean = false)

@Composable
private fun <Step : Any> TrayStackContent(
    flow: TrayFlow<Step>,
    generation: Int,
    step: Step,
    canGoBack: Boolean,
    movedOn: Boolean,
    interactive: Boolean,
    close: (dismiss: () -> Unit) -> Unit,
    onClose: (() -> Unit)?,
    actions: (Step) -> List<TrayAction>,
    modifier: Modifier,
    icon: (Step) -> TrayIcon?,
    headerTitle: (Step) -> String?,
    style: TrayStyle,
    showsKeyboard: (Step) -> Boolean,
    sharesElements: Boolean,
    page: @Composable (Step) -> Unit,
    onSendHoldsTrayChanged: (Boolean) -> Unit,
    sendInFlight: Boolean,
) {
    val reducesMotion = rememberTrayReducesMotion()
    val stepIdentity = TrayStepIdentity(generation = generation, step = step)

    // A step to or from a page that shows the keyboard: the card resizes with the keyboard, not
    // ahead of it. Leaving such a page sends the keyboard away now, where the page's field losing
    // focus would only do it once the page has gone. A step to one rides it (see the step's effect).
    val resize = rememberTrayResizeState()
    val softwareKeyboard = LocalSoftwareKeyboardController.current
    val wantsKeyboard = showsKeyboard(step)
    val keyboardCue = remember { TrayKeyboardCue(stepIdentity, wantsKeyboard) }
    SideEffect {
        if (keyboardCue.step != stepIdentity) {
            val rode = resize.riding
            resize.stopMove()
            resize.endRide()
            if (keyboardCue.wantedKeyboard && !wantsKeyboard && (resize.keyboardUp || rode)) {
                // A keyboard still to start has nothing to wait for: the card holds only for one that is up.
                if (resize.keyboardUp) resize.awaitKeyboard()
                softwareKeyboard?.hide()
            }
            keyboardCue.step = stepIdentity
            keyboardCue.wantedKeyboard = wantsKeyboard
            keyboardCue.leftRide = rode
        }
    }
    val stepActions = actions(step)
    val header = HeaderContent(generation = generation, icon = icon(step), title = headerTitle(step))

    var isSwipeSending by remember { mutableStateOf(false) }
    val isSending = isSwipeSending || sendInFlight
    // Set while a tray that just took the old one's place resizes, so a tap meant for the old one
    // can't land on the new one. Remember the initial generation so restoring mid-queue doesn't
    // block taps with no resize happening.
    var isSettling by remember { mutableStateOf(false) }
    var lastSettledGeneration by remember { mutableIntStateOf(generation) }

    val motion = MaterialTheme.motionScheme
    val density = LocalDensity.current
    // One transition drives the page and the header, so a back gesture can scrub both.
    val pages = remember { SeekableTransitionState(stepIdentity) }
    val transition = rememberTransition(pages, label = "Tray page")
    val scope = rememberCoroutineScope()
    // The spring home after a cancelled back gesture, stopped by the next gesture or change of step.
    var springBack by remember { mutableStateOf<Job?>(null) }
    // True from a back gesture's first progress until its transition settles: the page specs go
    // linear for it. A back with no progress (three-button navigation, Android 13 and below) never
    // sets it, so it moves on the springs, as the X does.
    var scrubbing by remember { mutableStateOf(false) }
    // True while a step to a keyboard page rides the keyboard: the page specs go linear, as for a
    // scrub, so the page can be seeked on the keyboard's progress. Set before the step's transition
    // starts, which is when the specs are read.
    var ridesKeyboard by remember { mutableStateOf(false) }
    // A queued tray taking the old one's place always moves forward, whatever its steps.
    val isBack: (TrayStepIdentity<Step>, TrayStepIdentity<Step>) -> Boolean = { initial, target ->
        initial.generation == target.generation && flow.isBack(initial.step, target.step)
    }

    // Keyed on the resize state too: one made anew mid-step (a new window, say) has a ride of its own to wait on.
    LaunchedEffect(stepIdentity, resize) {
        springBack?.cancel()
        // A scrub that let go already targets this step and finishes on its linear specs. Any other
        // change, such as a step pushed mid-gesture, moves on the springs.
        if (pages.targetState != stepIdentity) scrubbing = false
        // A step to a keyboard page keeps the leaving page, and the card's height and place, until
        // the keyboard really starts, then moves all of them on its progress. Not for a page a back
        // scrub has already brought part way in. The ride starts here, a frame after the step: a
        // keyboard page whose fixed parts differ from the leaving page's would have the surface
        // spring for that frame. The request tray's do not.
        val ride = if (
            wantsKeyboard && pages.currentState != stepIdentity && pages.targetState != stepIdentity
        ) resize.startRide() else 0
        when {
            ride != 0 -> try {
                ridesKeyboard = true
                pages.rideKeyboard(stepIdentity, resize)
            } finally {
                if (resize.endRide(ride)) ridesKeyboard = false
            }
            // Back before the keyboard came, or while it was coming: the page it brought in goes
            // back the way it came, from where it got to (from the start, at once).
            keyboardCue.leftRide && pages.currentState == stepIdentity && pages.targetState != stepIdentity ->
                pages.springBack(from = pages.targetState, to = stepIdentity, motion.defaultEffectsSpec())
            // A ride cut short by this step was ended before its own cleanup ran: drop its linear
            // specs before this transition reads them.
            else -> {
                ridesKeyboard = false
                pages.animateTo(stepIdentity)
            }
        }
        ridesKeyboard = false
        scrubbing = false
    }

    TrayBackHandler(enabled = (canGoBack || movedOn) && !isSending && interactive) { progress ->
        if (movedOn) {
            // The flow has already moved on to the next tray; nothing to scrub back to.
            progress.collect {}
            close {}
            return@TrayBackHandler
        }
        springBack?.cancel()
        val path = flow.path
        val current = TrayStepIdentity(generation, path.last())
        val previous = TrayStepIdentity(generation, path[path.lastIndex - 1])
        // A step pushed or a tray queued in mid-gesture owns the transition now; stop scrubbing it.
        val unchanged = { flow.path == path && flow.generation == generation }
        // A page still riding the keyboard in is not scrubbed: the transition is the keyboard's. Let
        // go, the gesture goes back all the same.
        var scrubbed = false
        try {
            progress.collect { value ->
                if (unchanged() && !ridesKeyboard) {
                    scrubbing = true
                    scrubbed = true
                    pages.seekTo(PredictiveBackEasing.transform(value), targetState = previous)
                }
            }
            // Let go: the step changes and the effect above finishes the scrubbed transition.
            if (unchanged()) close {}
        } catch (e: CancellationException) {
            if (unchanged() && scrubbed) {
                springBack = scope.launch {
                    pages.springBack(from = previous, to = current, motion.defaultEffectsSpec())
                    scrubbing = false
                }
            }
            throw e
        }
    }
    TrayDismissLockEffect(locked = isSending)

    LaunchedEffect(generation) {
        if (generation == lastSettledGeneration) return@LaunchedEffect
        lastSettledGeneration = generation
        isSettling = true
        delay(TrayMotion.RESIZE_SETTLE_MILLIS)
        isSettling = false
    }

    val titles = remember { TrayTitles(headerFocus = FocusRequester()) }
    val screenReaderOn = rememberTrayScreenReaderOn()
    val paneTitle = header.shownTitle ?: titles.pageTitle(stepIdentity) ?: stringResource(Res.string.cd_trayPane)
    if (screenReaderOn) {
        LaunchedEffect(stepIdentity) {
            // The page composes after this starts: wait for the step's title to attach.
            val title = snapshotFlow {
                when {
                    header.shownTitle != null -> titles.headerFocus.takeIf { titles.headerTitleShown }
                    else -> titles.pageTitle(stepIdentity)?.let { titles.pageFocus(stepIdentity) }
                }
            }.filterNotNull().first()
            title.requestFocus()
        }
    }

    TrayCard(
        style = style,
        resize = resize,
        modifier = modifier
            .then(
                if (isSettling) {
                    Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial)
                                    .changes
                                    .forEach { it.consume() }
                            }
                        }
                    }
                } else {
                    Modifier
                }
            )
            .semantics { this.paneTitle = paneTitle },
        header = {
            TrayHeader(
                transition = transition,
                contentOf = { HeaderContent(generation = it.generation, icon = icon(it.step), title = headerTitle(it.step)) },
                content = header,
                titles = titles.takeIf { screenReaderOn },
                iconColor = style.iconColor,
                pageTransition = { TrayMotion.pageTransition(motion, density, reducesMotion, isBack) { scrubbing || ridesKeyboard } },
                fadeTransition = { TrayMotion.fadeTransition(motion) { scrubbing || ridesKeyboard } },
                close = when {
                    canGoBack -> CloseAction(
                        description = Res.string.cd_trayBack,
                        enabled = !isSending && interactive,
                        onClick = { close {} },
                    )
                    // Closes this tray only: the flow already holds the next one.
                    movedOn -> CloseAction(
                        description = Res.string.cd_trayClose,
                        enabled = !isSending && interactive,
                        onClick = { close {} },
                    )
                    onClose != null -> CloseAction(
                        description = Res.string.cd_trayClose,
                        enabled = !isSending && interactive,
                        onClick = { close(onClose) },
                    )
                    else -> null
                },
            )
        },
        page = {
            CompositionLocalProvider(LocalTraySendInFlight provides isSending) {
                TraySharedTransition(shares = sharesElements, enabled = !reducesMotion) { sharedScope ->
                    transition.AnimatedContent(
                        transitionSpec = TrayMotion.pageTransition(motion, density, reducesMotion, isBack) { scrubbing || ridesKeyboard },
                        contentAlignment = Alignment.TopStart,
                    ) { shown ->
                        val pageTitle = remember(shown, screenReaderOn) {
                            TrayPageTitle(titles, shown, screenReaderOn)
                        }
                        val shared = sharedScope?.let { scope ->
                            remember(scope, this) {
                                TraySharedElements(
                                    transitionScope = scope,
                                    visibilityScope = this,
                                    isLinear = { scrubbing || ridesKeyboard },
                                    spatial = motion.defaultSpatialSpec(),
                                    otherStep = {
                                        // Only the step's two ends pair: a page still leaving a step that was
                                        // turned back pairs with nothing, nor does a page of another tray.
                                        val other = when (shown) {
                                            transition.targetState -> transition.currentState
                                            transition.currentState -> transition.targetState
                                            else -> null
                                        }
                                        other?.takeIf { it != shown && it.generation == shown.generation }?.step
                                    },
                                )
                            }
                        }
                        CompositionLocalProvider(
                            LocalTrayPageTitle provides pageTitle,
                            LocalTraySharedElements provides shared,
                        ) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .layout { measurable, constraints ->
                                        val placeable = measurable.measure(constraints)
                                        // Only the page the card is going to show: the container's own size
                                        // is the leaving page's for the first frame of a step. A shared
                                        // transition measures twice: the card takes the lookahead pass,
                                        // the page as it will rest, not one with a shared element in flight.
                                        if (shown == transition.targetState && isLookingAhead == sharesElements) {
                                            resize.recordIncomingPage(placeable.height)
                                        }
                                        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
                                    },
                            ) { page(shown.step) }
                        }
                    }
                }
            }
        },
        actions = if (stepActions.isEmpty()) null else {
            {
                TrayActionBar(
                    actions = stepActions,
                    stepIdentity = stepIdentity,
                    enabled = interactive,
                    onSendInFlightChanged = { isSwipeSending = it },
                    onSendHoldsTrayChanged = onSendHoldsTrayChanged,
                )
            }
        },
    )
}

/**
 * A one-step tray: a [title], an optional [message] and [content], the [icon] and the [actions].
 * The X calls [onClose]; with it null there is no X.
 */
@Composable
fun Tray(
    title: String,
    actions: List<TrayAction>,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: TrayIcon? = null,
    style: TrayStyle = TrayStyle.Standard,
    content: (@Composable () -> Unit)? = null,
) {
    // One step never moves, so there is nothing to restore.
    val flow = remember { TrayFlow(SingleStep) }
    TrayStack(
        flow = flow,
        onClose = onClose,
        actions = { actions },
        modifier = modifier,
        icon = { icon },
        style = style,
    ) {
        TrayPage(title = title, message = message, content = content)
    }
}

private object SingleStep

/**
 * One tray's step: the same step in a later queued tray is a new page, so its state (such as a
 * swipe thumb or TalkBack focus) starts over.
 */
internal data class TrayStepIdentity<Step : Any>(
    val generation: Int,
    val step: Step,
)

/**
 * Whether the tray's swipe action has a send out, from its commit until its check clears; a page
 * disables and dims its own controls (such as a token selector) while it is.
 */
val LocalTraySendInFlight = compositionLocalOf { false }

// Titles

/**
 * Each step's page title, as its [TrayPage] reports it, and the focus TalkBack moves to: the
 * header's title ([headerFocus]) or the step's page title.
 */
@Stable
internal class TrayTitles(val headerFocus: FocusRequester) {
    private val pageTitles = mutableStateMapOf<Any, String>()
    private val pageFocus = HashMap<Any, FocusRequester>()

    // Counted: across a cross-fade the incoming title can attach before the outgoing one leaves.
    internal var headerTitlesAttached: Int by mutableIntStateOf(0)

    /** Whether the header's title is on screen, so TalkBack can move to it. */
    val headerTitleShown: Boolean get() = headerTitlesAttached > 0

    /** The title [step]'s page shows, if any. */
    fun pageTitle(step: Any): String? = pageTitles[step]

    /** The focus of [step]'s page title. */
    fun pageFocus(step: Any): FocusRequester = pageFocus.getOrPut(step) { FocusRequester() }

    internal fun setPageTitle(step: Any, title: String?) {
        if (title == null) pageTitles.remove(step) else pageTitles[step] = title
    }
}

/** The step a [TrayPage] is drawn for, so its title can name the tray and take TalkBack's focus. */
internal class TrayPageTitle(val titles: TrayTitles, val step: Any, val focusable: Boolean)

internal val LocalTrayPageTitle = staticCompositionLocalOf<TrayPageTitle?> { null }

/** Reports [title] as this page's and makes it TalkBack's landing spot; nothing outside a tray. */
@Composable
internal fun Modifier.trayPageTitle(title: String): Modifier {
    val slot = LocalTrayPageTitle.current ?: return this
    DisposableEffect(slot.titles, slot.step, title) {
        slot.titles.setPageTitle(slot.step, title)
        onDispose { slot.titles.setPageTitle(slot.step, null) }
    }
    return focusRequester(slot.titles.pageFocus(slot.step)).focusable(enabled = slot.focusable)
}

/** Makes the header's title TalkBack's landing spot while it is on screen. */
@Composable
private fun Modifier.trayHeaderTitle(titles: TrayTitles): Modifier {
    DisposableEffect(titles) {
        titles.headerTitlesAttached++
        onDispose { titles.headerTitlesAttached-- }
    }
    return focusRequester(titles.headerFocus).focusable()
}

// Header

private data class HeaderContent(val generation: Int, val icon: TrayIcon?, val title: String?) {
    /** The title the header shows: only a step with no icon shows one. */
    val shownTitle: String? get() = title.takeIf { icon == null }
}

private class CloseAction(
    val description: StringResource,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
private fun <Step : Any> TrayHeader(
    transition: Transition<Step>,
    contentOf: (Step) -> HeaderContent,
    content: HeaderContent,
    titles: TrayTitles?,
    iconColor: Color,
    pageTransition: () -> AnimatedContentTransitionScope<Step>.() -> ContentTransform,
    fadeTransition: () -> AnimatedContentTransitionScope<Step>.() -> ContentTransform,
    close: CloseAction?,
) {
    val hasLeading = content.icon != null || content.shownTitle != null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        // Keyed on what the header shows: the same icon on the next step stays put, and only a
        // change moves it with the page. A title swapped for a title only fades.
        transition.AnimatedContent(
            modifier = Modifier.weight(1f),
            transitionSpec = {
                if (contentOf(initialState).icon == null && contentOf(targetState).icon == null) {
                    fadeTransition().invoke(this)
                } else {
                    pageTransition().invoke(this)
                }
            },
            contentAlignment = Alignment.TopStart,
            contentKey = contentOf,
        ) { step ->
            val shown = contentOf(step)
            // The weighted region hands its full width down as a minimum; this lets the icon keep
            // its own size at the top left instead of stretching and drawing centred.
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopStart) {
                when {
                    shown.icon != null -> TrayIconView(shown.icon, iconColor)
                    shown.title != null -> Box(
                        Modifier.heightIn(min = TrayMetrics.CloseSize),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            text = shown.title,
                            // iOS's header title, 20 Semibold.
                            style = CodeTheme.typography.textLarge,
                            color = CodeTheme.colors.textMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .semantics { heading() }
                                // Only the incoming title, not the one fading out.
                                .then(
                                    if (titles != null && shown == content) {
                                        Modifier.trayHeaderTitle(titles)
                                    } else Modifier
                                ),
                        )
                    }
                    close != null -> Spacer(Modifier.size(TrayMetrics.CloseSize))
                }
            }
        }
        if (close != null) {
            // Each queued tray brings its own X, fading in with its page. Only the incoming copy is
            // interactive and exposed to TalkBack so a double-tap mid-crossfade can't hit the
            // outgoing X.
            AnimatedContent(
                targetState = content.generation,
                transitionSpec = TrayMotion.fadeTransition(MaterialTheme.motionScheme),
                label = "Tray close",
            ) { shownGeneration ->
                val isCurrent = shownGeneration == content.generation
                TrayCloseButton(
                    contentDescription = stringResource(close.description),
                    onClick = close.onClick,
                    enabled = close.enabled && isCurrent,
                    // Read last, after the title, page and actions, as iOS's VoiceOver order has it.
                    modifier = if (isCurrent) {
                        Modifier.semantics { traversalIndex = 1f }
                    } else {
                        Modifier.clearAndSetSemantics {}
                    },
                )
            }
        } else if (hasLeading) {
            Spacer(Modifier.size(TrayMetrics.CloseSize))
        }
    }
}

// Card

/**
 * The card: [header], [page] and [actions] on the tray's surface, laid out at their natural height
 * and drawn at a height that springs to it.
 *
 * The card's own size is never the animated height. It takes a taller height at once and keeps a
 * shorter one's old height until the spring settles, so a host sheet sized from it jumps up at once
 * and drops after the card has settled, and never measures every frame (#1929). The surface is
 * drawn bottom-aligned in that size at the animated height; the header rides its top edge, the
 * actions sit on its bottom, and the page between them is clipped to it. The surface runs down
 * behind the navigation bar, edge to edge; the contents keep above it.
 *
 * In a tray sheet the keyboard lifts the card. The card leaves the keyboard's resting height out of
 * what its page may take, and while the keyboard shows or hides the surface resizes on the
 * keyboard's progress instead of the spring (see [TrayResizeState]), so the top edge moves once.
 */
@Composable
internal fun TrayCard(
    style: TrayStyle,
    header: @Composable () -> Unit,
    page: @Composable () -> Unit,
    actions: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
    resize: TrayResizeState = rememberTrayResizeState(),
) {
    val resizeSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(resize) { resize.run(resizeSpec) }
    val corners = MaterialTheme.shapes.extraLarge

    val navigationBars = WindowInsets.navigationBars
    val surface = CodeTheme.colors.backgroundSecondary
    // iOS's darkness is tuned for the dark card only; on the light card it reads as grey mud.
    val darkness = CodeTheme.colors.scrim
        .copy(alpha = if (CodeTheme.colors.isDark) TrayMetrics.ErrorFadeDarkness else 0f)
    val red = CodeTheme.colors.bannerError
    val fadesRed = style.fadesRed

    val pageScroll = rememberScrollState()
    Layout(
        contents = listOf(
            header,
            { Box(Modifier.verticalScroll(pageScroll)) { page() } },
            actions ?: {},
        ),
        modifier = modifier
            .fillMaxWidth()
            .semantics { isTraversalGroup = true }
            .graphicsLayer {
                shape = TraySurfaceShape(corners, resize.surfaceHeight())
                clip = true
            }
            .drawBehind {
                val height = resize.surfaceHeight()
                val top = size.height - height
                drawRect(surface, topLeft = Offset(0f, top), size = Size(size.width, height))
                if (fadesRed) {
                    drawRect(darkness, topLeft = Offset(0f, top), size = Size(size.width, height))
                    drawRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(red.copy(alpha = TrayMetrics.ErrorFadeStrength), red.copy(alpha = 0f)),
                            startY = top,
                            endY = top + height * TrayMetrics.ErrorFadeLength,
                        ),
                        topLeft = Offset(0f, top),
                        size = Size(size.width, height),
                    )
                }
            },
        measurePolicy = remember(resize, navigationBars) { TrayCardMeasurePolicy(resize, navigationBars) },
    )
}

private class TrayCardMeasurePolicy(
    private val resize: TrayResizeState,
    private val navigationBars: WindowInsets,
) : MultiContentMeasurePolicy {

    override fun MeasureScope.measure(
        measurables: List<List<Measurable>>,
        constraints: Constraints,
    ): MeasureResult {
        val (headerSlot, pageSlot, actionsSlot) = measurables
        val padding = TrayMetrics.Padding.roundToPx()
        val bottom = padding + navigationBars.getBottom(this)
        val width = constraints.maxWidth
        val inner = Constraints(maxWidth = (width - 2 * padding).coerceAtLeast(0))

        val header = headerSlot.map { it.measure(inner) }
        val actions = actionsSlot.map { it.measure(inner) }
        val headerHeight = header.maxOfOrNull { it.height } ?: 0
        val actionsHeight = actions.maxOfOrNull { it.height } ?: 0
        val iconToTitle = if (headerHeight > 0) TrayMetrics.IconToTitle.roundToPx() else 0
        val actionsGap = if (actionsHeight > 0) TrayMetrics.ContentToActions.roundToPx() else 0
        val fixed = padding + headerHeight + iconToTitle + actionsGap + actionsHeight + bottom

        // The keyboard's resting lift, not its live one: it changes once per show or hide, so the
        // card measures once for it and never on the frames between.
        val pageMax = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - resize.keyboardLift - fixed).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }
        val page = pageSlot.map { it.measure(inner.copy(maxHeight = pageMax)) }
        // The page the card is heading to, not the container's size: for the first frame of a step
        // that is still the leaving page's, which would send the surface to the wrong height.
        val pageHeight = resize.incomingPage?.coerceAtMost(pageMax) ?: page.maxOfOrNull { it.height } ?: 0

        val target = fixed + pageHeight
        resize.record(target, tallest = if (constraints.hasBoundedHeight) constraints.maxHeight else Int.MAX_VALUE)
        val height = constraints.constrainHeight(maxOf(resize.held, target))

        return layout(width, height) {
            val surfaceTop = height - resize.surfaceHeight().roundToInt()
            val headerY = surfaceTop + padding
            val pageY = headerY + headerHeight + iconToTitle
            // A step to a taller page measures it at its new height while the surface is still
            // growing toward it, so the page reaches past its band. Clip it at the band's foot so
            // it never draws over the actions or into the bottom padding.
            val band = TrayPageBand(
                left = -padding.toFloat(),
                top = -pageY.toFloat(),
                right = (width - padding).toFloat(),
                bottom = (height - bottom - actionsHeight - actionsGap - pageY).toFloat(),
            )
            header.forEach { it.placeRelative(padding, headerY) }
            page.forEach {
                it.placeRelativeWithLayer(padding, pageY) {
                    shape = band
                    clip = true
                }
            }
            actions.forEach { it.placeRelative(padding, height - bottom - actionsHeight) }
        }
    }
}

/**
 * The part of the card a step's page may draw in, relative to the page's origin: the card's width
 * and everything above the actions' gap. Its size ignores the page's own, which can run past it.
 */
private class TrayPageBand(
    private val left: Float,
    private val top: Float,
    private val right: Float,
    private val bottom: Float,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(left, top, right, maxOf(top, bottom)))
}

private fun Constraints.constrainHeight(height: Int): Int =
    height.coerceIn(minHeight, if (hasBoundedHeight) maxHeight else Int.MAX_VALUE)

/**
 * The card's drawn surface: [surfaceHeight] tall at the bottom of the bounds, its top corners those
 * of [corners] (the theme's `shapes.extraLarge`) and its bottom square.
 */
private class TraySurfaceShape(private val corners: CornerBasedShape, private val surfaceHeight: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val surface = Size(size.width, surfaceHeight)
        val start = corners.topStart.toPx(surface, density)
        val end = corners.topEnd.toPx(surface, density)
        val (left, right) = if (layoutDirection == LayoutDirection.Ltr) start to end else end to start
        return Outline.Rounded(
            RoundRect(
                left = 0f,
                top = (size.height - surfaceHeight).coerceAtLeast(0f),
                right = size.width,
                bottom = size.height,
                topLeftCornerRadius = CornerRadius(left, left),
                topRightCornerRadius = CornerRadius(right, right),
            )
        )
    }
}

/**
 * The card's heights: the [target] it measures at, the [held] height it reports (never below a
 * height the surface is still leaving), and the surface's drawn height.
 *
 * The surface springs to a new target, except around the [keyboard]. While the keyboard shows or
 * hides, the surface goes from the height it had to the target on the keyboard's own progress, so
 * the top edge (the sheet's lift plus this height) makes one move with the keyboard. A step that is
 * about to hide it ([awaitKeyboard]) holds the surface until the keyboard starts.
 *
 * A step that is about to show it ([startRide]) holds as well, and so does the stack's page: the
 * card keeps its height, its place and the leaving page until the keyboard really starts, then the
 * surface, the page ([rideProgress]) and the sheet's lift all move on the keyboard's progress. No
 * part of the card moves on a guess of where the keyboard will stop or when it will start, so its
 * bottom stays on the keyboard's top from the keyboard's first frame to its last.
 */
@Stable
internal class TrayResizeState(private val keyboard: TrayKeyboard = TrayKeyboard.None) {

    /** The card's natural height, recorded by its measure. */
    var target: Int by mutableIntStateOf(0)
        private set

    /** The height the card reports while a shrink is still settling. */
    var held: Int by mutableIntStateOf(0)
        private set

    /**
     * The lift the keyboard rests at or is heading to: what the card's measure leaves it room for.
     * While a step rides the keyboard in, the lift the keyboard started from, so the leaving page
     * keeps its room until the step is over.
     */
    val keyboardLift: Int
        get() = if (riding) keyboard.sourceLift else keyboard.targetLift

    /** Whether the keyboard is up, or on its way up. */
    val keyboardUp: Boolean get() = keyboard.targetLift > 0

    private var started by mutableStateOf(false)
    private val surface = Animatable(0f)

    /** The tallest the card's measure allowed it. Lifted, the surface stays as far inside it. */
    private var tallest by mutableIntStateOf(Int.MAX_VALUE)

    /** The lift the keyboard rested at when a step asked the surface to wait for it to move. */
    private var awaited: AwaitedKeyboard? by mutableStateOf(null)

    /** Set while the surface has followed the keyboard and the spring has yet to catch up with it. */
    private var followedKeyboard by mutableStateOf(false)

    /** Set from a step to a keyboard page ([startRide]) until the step is over ([endRide]). */
    var riding by mutableStateOf(false)
        private set

    /** Which ride is on, so the end of one that was cut short leaves the next alone. */
    private var ride = 0

    /** The lift the keyboard rested at when the ride began: the ride waits for it to leave. */
    private var rideFrom by mutableIntStateOf(0)

    /** Set once a ride stops waiting for a keyboard that has not come: the surface springs instead. */
    private var rideReleased by mutableStateOf(false)

    private val keyboardMoving: Boolean get() = keyboard.sourceLift != keyboard.targetLift

    /**
     * The height the page the card is heading to last measured at, or null before it has. Plain, not
     * state: it is written inside the measure that reads it, which a clean page's cached measure
     * skips, so it must stay what the page last measured.
     */
    private var lastIncomingPage: Int? = null

    /**
     * The incoming page's height while a step rides the keyboard; otherwise null, and every page
     * counts (a back scrub measures both). The leaving page is still on screen through the ride.
     */
    val incomingPage: Int? get() = if (riding) lastIncomingPage else null

    fun recordIncomingPage(height: Int) {
        lastIncomingPage = height
    }

    private val awaitingKeyboard: Boolean
        get() = (awaited?.restingLift == keyboard.targetLift && !keyboardMoving) ||
            (riding && !rideReleased && rideProgress == null)

    /**
     * Records [height] and the [tallest] the card may be from its measure. The comparisons don't
     * observe either, so the measure that writes them never re-runs for them.
     */
    fun record(height: Int, tallest: Int = Int.MAX_VALUE) {
        Snapshot.withoutReadObservation {
            if (target != height) target = height
            if (this.tallest != tallest) this.tallest = tallest
        }
    }

    /**
     * Holds the surface at its height until the keyboard starts to show or hide, for a change of
     * step that sends it away: the keyboard starts some frames after the step does, and a surface
     * that resized ahead of it would move the top edge twice. With no keyboard moving within
     * [TrayMotion.KEYBOARD_WAIT_MILLIS] the surface springs after all. Nothing to wait for outside a
     * sheet.
     */
    fun awaitKeyboard() {
        if (keyboard === TrayKeyboard.None || keyboardMoving) return
        awaited = AwaitedKeyboard(restingLift = keyboard.targetLift)
    }

    /**
     * For a change of step that brings the keyboard up: holds the surface, and the stack its leaving
     * page, until the keyboard starts, then hands the step to the keyboard's progress. Returns the
     * ride, for [endRide], or 0 with no keyboard to ride: outside a sheet, or one already up or on
     * its way.
     */
    fun startRide(): Int {
        if (keyboard === TrayKeyboard.None || keyboardMoving || keyboard.targetLift > 0) return 0
        awaited = null
        rideFrom = keyboard.targetLift
        lastIncomingPage = null
        rideReleased = false
        riding = true
        return ++ride
    }

    /**
     * How far the keyboard is through the show the ride waits on, from 0 to 1, or null before it
     * starts. One that comes to rest, or turns back, has done all the ride needs of it: 1.
     */
    val rideProgress: Float?
        get() {
            val from = keyboard.sourceLift
            val to = keyboard.targetLift
            return when {
                from == to && to == rideFrom -> null
                to > from -> ((keyboard.lift - from).toFloat() / (to - from)).coerceIn(0f, 1f)
                else -> 1f
            }
        }

    /** Stops holding for a keyboard that has not come (a hardware keyboard, say): the surface springs to the page. */
    fun releaseRide() {
        if (riding) rideReleased = true
    }

    /** Ends [ride], or whatever ride is on if none is named. Returns whether it was the one on. */
    fun endRide(ride: Int = this.ride): Boolean {
        if (ride != this.ride || !riding) return false
        riding = false
        rideReleased = false
        return true
    }

    /**
     * How long a ride waits for the keyboard to start. Before any keyboard has shown,
     * [TrayKeyboard.expectedLiftRange] is a span rather than a point, and the first show can start a
     * second or more late.
     */
    fun rideWaitMillis(): Long {
        val range = keyboard.expectedLiftRange
        return if (range.first < range.last) TrayMotion.COLD_KEYBOARD_WAIT_MILLIS else TrayMotion.KEYBOARD_WAIT_MILLIS
    }

    // The keyboard move the surface last followed, and the height it followed it from. Plain, not
    // state: written where they are read, in placement and drawing, which a move reaches every frame.
    private var followedMove = NO_MOVE
    private var followedFrom = Float.NaN
    private var lastDrawn = Float.NaN

    // Where a step taken while the keyboard moved stopped the surface ([stopMove]). Plain, as above.
    private var stoppedAt = Float.NaN

    /**
     * For a change of step while the keyboard moves (back while it comes up, a step to its page
     * while it goes down): stops the surface where it was last drawn. The move's progress counts
     * toward the old step's target, so the new one would jump the surface. The keyboard's next move
     * (turned back by the step) takes the surface from there, or it springs once the keyboard rests.
     */
    fun stopMove() {
        if (keyboardMoving && !lastDrawn.isNaN()) stoppedAt = lastDrawn
    }

    /**
     * The height a keyboard move from [from] to [to] takes the surface from: where the spring left it
     * for a move from rest, or where the surface was drawn for one that took over from another move
     * under way (the keyboard sent back as it came), or for one that came before the spring caught
     * up with the last, so the surface never jumps between them.
     */
    private fun moveBase(from: Int, to: Int): Float {
        val move = (from.toLong() shl 32) or (to.toLong() and 0xFFFF_FFFFL)
        if (move != followedMove) {
            followedFrom = if (followedMove == NO_MOVE && !followedKeyboard) Float.NaN else lastDrawn
            followedMove = move
            stoppedAt = Float.NaN
        }
        return if (followedFrom.isNaN()) surface.value else followedFrom
    }

    /**
     * The surface's drawn height. While the keyboard moves, it is as far from the height the move
     * found it at to the target as the keyboard is through its move; otherwise the spring's value,
     * or the target before the first settle. Stopped by a step ([stopMove]), it stays put until the
     * keyboard's next move or rest.
     *
     * The expressive spring overshoots a grow; the card's bounds stop the surface there, so its top
     * edge (and the header riding it) never leaves them. Lifted by the keyboard it stops short of
     * the bounds by that lift, which keeps the top edge where the sheet's cap put it.
     *
     * Reads the keyboard's live lift: for placement and drawing, never a measure.
     */
    fun surfaceHeight(): Float {
        val target = target.toFloat()
        if (!started) return target
        val from = keyboard.sourceLift
        val to = keyboard.targetLift
        if (from == to) followedMove = NO_MOVE
        val height = when {
            from != to -> {
                val base = moveBase(from, to)
                if (!stoppedAt.isNaN()) {
                    stoppedAt
                } else {
                    val progress = ((keyboard.lift - from).toFloat() / (to - from)).coerceIn(0f, 1f)
                    base + (target - base) * progress
                }
            }
            followedKeyboard -> if (stoppedAt.isNaN()) target else stoppedAt
            else -> surface.value
        }
        val bounds = maxOf(held, this.target)
        val room = if (tallest == Int.MAX_VALUE) bounds else tallest - keyboard.lift
        return height.coerceAtMost(minOf(bounds, room).toFloat()).also { lastDrawn = it }
    }

    /**
     * Springs the surface to each new target on [spec], or leaves it to the keyboard while that
     * moves or is awaited; the held height drops only once a shrink has settled.
     */
    suspend fun run(spec: FiniteAnimationSpec<Float>): Unit = coroutineScope {
        launch {
            snapshotFlow { awaited }.collectLatest { waiting ->
                if (waiting != null) {
                    delay(TrayMotion.KEYBOARD_WAIT_MILLIS)
                    if (awaited === waiting) awaited = null
                }
            }
        }
        snapshotFlow { Resize(target, keyboardMoving, awaitingKeyboard) }
            .filter { it.target > 0 }
            .collectLatest { (next, keyboardMoving, awaitingKeyboard) ->
                if (!started) {
                    surface.snapTo(next.toFloat())
                    held = next
                    started = true
                    return@collectLatest
                }
                held = maxOf(held, next)
                when {
                    // Cancelling the spring left the surface where the keyboard found it: it goes
                    // from there to the target on the keyboard's progress (surfaceHeight).
                    keyboardMoving -> {
                        awaited = null
                        followedKeyboard = true
                    }
                    followedKeyboard -> {
                        val stopped = stoppedAt
                        if (stopped.isNaN()) {
                            surface.snapTo(next.toFloat())
                        } else {
                            // Stopped short of the target by a change under the move: spring the rest.
                            surface.snapTo(stopped)
                            stoppedAt = Float.NaN
                        }
                        followedKeyboard = false
                        if (!stopped.isNaN()) surface.animateTo(next.toFloat(), spec)
                        held = next
                    }
                    awaitingKeyboard -> Unit
                    else -> {
                        surface.animateTo(next.toFloat(), spec)
                        held = next
                    }
                }
            }
    }

    private class AwaitedKeyboard(val restingLift: Int)

    private data class Resize(
        val target: Int,
        val keyboardMoving: Boolean,
        val awaitingKeyboard: Boolean,
    )

    private companion object {
        const val NO_MOVE = Long.MIN_VALUE
    }
}

@Composable
internal fun rememberTrayResizeState(): TrayResizeState {
    val keyboard = rememberTrayKeyboard()
    return remember(keyboard) { TrayResizeState(keyboard) }
}

/** Whether going from [initial] to [target] is a step back: [initial] has left the path, or [target] sits before it. */
internal fun <Step : Any> TrayFlow<Step>.isBack(initial: Step, target: Step): Boolean {
    val from = path.lastIndexOf(initial)
    return from < 0 || path.lastIndexOf(target) in 0 until from
}

/**
 * Springs a cancelled back scrub home: the fraction toward [from] runs back to 0 on [spec], then the
 * transition settles on [to] with nothing running.
 */
private suspend fun <Step : Any> SeekableTransitionState<Step>.springBack(
    from: Step,
    to: Step,
    spec: FiniteAnimationSpec<Float>,
) {
    if (targetState == from) {
        val scrub = Animatable(fraction)
        coroutineScope {
            val seeking = launch {
                snapshotFlow { scrub.value.coerceIn(0f, 1f) }.collect { seekTo(it, targetState = from) }
            }
            scrub.animateTo(0f, spec)
            seeking.cancel()
        }
    }
    snapTo(to)
}

/**
 * Brings [to] in on the keyboard its page asked for: the leaving page stays, whole, until the
 * keyboard starts, then the two cross on its progress, landing as it does. With no keyboard within
 * [TrayResizeState.rideWaitMillis] (a hardware keyboard, say), the card lets it go and the page
 * finishes on its own.
 */
private suspend fun <Step : Any> SeekableTransitionState<Step>.rideKeyboard(to: Step, resize: TrayResizeState) {
    seekTo(0f, targetState = to)
    val started = withTimeoutOrNull(resize.rideWaitMillis()) {
        snapshotFlow { resize.rideProgress }.first { it != null }
    }
    if (started == null) {
        resize.releaseRide()
        animateTo(to)
        return
    }
    snapshotFlow { resize.rideProgress ?: 1f }.first { progress ->
        seekTo(progress, targetState = to)
        progress >= 1f
    }
    snapTo(to)
}

/**
 * The page slot's shared transition. A stack that [shares] always lays its pages out in one, so
 * turning motion off or on never rebuilds the pages; [content] gets the scope only while [enabled].
 * A stack that doesn't share lays out unwrapped, with no lookahead pass.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
private fun TraySharedTransition(
    shares: Boolean,
    enabled: Boolean,
    content: @Composable (SharedTransitionScope?) -> Unit,
) {
    if (shares) {
        SharedTransitionLayout { content(takeIf { enabled }) }
    } else {
        content(null)
    }
}
