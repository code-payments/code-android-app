package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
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
import androidx.compose.foundation.layout.ime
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.mapLatest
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
 * This is the card alone. Present it with a tray host: a route marked `TraySheet`, or
 * `InWindowTraySheet`. A page taller than the screen allows scrolls between the header and actions.
 * When the flow moves on to a queued tray, the host's sheet slides off with the finished tray and
 * slides back up with the next one, as if each had been opened on its own.
 *
 * TalkBack names the card by the step's title (the header's, else the page's), and moves to that
 * title when the tray appears and on each change of step.
 */
@Composable
fun <Step : Any> TrayStack(
    flow: TrayFlow<Step>,
    onClose: (() -> Unit)?,
    actions: (Step) -> List<TrayAction>,
    modifier: Modifier = Modifier,
    icon: (Step) -> TrayIcon? = { null },
    headerTitle: (Step) -> String? = { null },
    style: TrayStyle = TrayStyle.Standard,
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
            style = style, page = page, onSendHoldsTrayChanged = {},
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
            style = style, page = page, onSendHoldsTrayChanged = { handOff.isHeldBySend = it },
        )
    }
}

private class LastPresentedStep<Step : Any>(var step: Step, var canGoBack: Boolean)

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
    page: @Composable (Step) -> Unit,
    onSendHoldsTrayChanged: (Boolean) -> Unit,
) {
    val reducesMotion = rememberTrayReducesMotion()
    val stepIdentity = TrayStepIdentity(generation = generation, step = step)
    val stepActions = actions(step)
    val header = HeaderContent(generation = generation, icon = icon(step), title = headerTitle(step))

    var isSending by remember { mutableStateOf(false) }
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
    // A queued tray taking the old one's place always moves forward, whatever its steps.
    val isBack: (TrayStepIdentity<Step>, TrayStepIdentity<Step>) -> Boolean = { initial, target ->
        initial.generation == target.generation && flow.isBack(initial.step, target.step)
    }

    LaunchedEffect(stepIdentity) {
        springBack?.cancel()
        // A scrub that let go already targets this step and finishes on its linear specs. Any other
        // change, such as a step pushed mid-gesture, moves on the springs.
        if (pages.targetState != stepIdentity) scrubbing = false
        pages.animateTo(stepIdentity)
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
        try {
            progress.collect { value ->
                if (unchanged()) {
                    scrubbing = true
                    pages.seekTo(PredictiveBackEasing.transform(value), targetState = previous)
                }
            }
            // Let go: the step changes and the effect above finishes the scrubbed transition.
            if (unchanged()) close {}
        } catch (e: CancellationException) {
            if (unchanged()) {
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
                pageTransition = { TrayMotion.pageTransition(motion, density, reducesMotion, isBack) { scrubbing } },
                fadeTransition = { TrayMotion.fadeTransition(motion) { scrubbing } },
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
                transition.AnimatedContent(
                    transitionSpec = TrayMotion.pageTransition(motion, density, reducesMotion, isBack) { scrubbing },
                    contentAlignment = Alignment.TopStart,
                ) { shown ->
                    val pageTitle = remember(shown, screenReaderOn) {
                        TrayPageTitle(titles, shown, screenReaderOn)
                    }
                    CompositionLocalProvider(LocalTrayPageTitle provides pageTitle) {
                        Box(Modifier.fillMaxWidth()) { page(shown.step) }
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
                    onSendInFlightChanged = { isSending = it },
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
    val ime = WindowInsets.ime
    val density = LocalDensity.current
    remember(resize, ime, navigationBars, density) {
        // Read only in draw and placement, never in measure (#1929), so the keyboard's frames
        // never re-measure the card.
        resize.imeLift = { (ime.getBottom(density) - navigationBars.getBottom(density)).coerceAtLeast(0).toFloat() }
    }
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
            {
                CompositionLocalProvider(LocalTrayResize provides resize) {
                    Box(Modifier.verticalScroll(pageScroll)) { page() }
                }
            },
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

        val pageMax = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - fixed).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }
        val page = pageSlot.map { it.measure(inner.copy(maxHeight = pageMax)) }
        val pageHeight = page.maxOfOrNull { it.height } ?: 0

        val target = fixed + pageHeight
        resize.record(target)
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
 * height the spring is still leaving), and the animated surface height.
 */
@Stable
internal class TrayResizeState {

    /** The card's natural height, recorded by its measure. */
    var target: Int by mutableIntStateOf(0)
        private set

    /** The height the card reports while a shrink is still settling. */
    var held: Int by mutableIntStateOf(0)
        private set

    private var started by mutableStateOf(false)
    private val surface = Animatable(0f)

    /**
     * The keyboard's lift in pixels, set by [TrayCard]. Read in draw and placement only: a read in
     * measure would re-measure the card on every frame of the keyboard's animation (#1929).
     */
    var imeLift: () -> Float = { 0f }

    /** Set by a page that raises the keyboard as it enters; the next resize consumes it. */
    private var keyboardCue by mutableStateOf(false)
    private var cueGeneration by mutableIntStateOf(0)

    /** The shrink the keyboard is coming for, while the card waits on it. */
    private var rise: KeyboardRise? by mutableStateOf(null)

    private class KeyboardRise(val from: Float, val lift: Float)

    /**
     * A page entering with the keyboard calls this before its card resizes. The keyboard starts
     * about 0.17 s after the step does, so a card that shrinks at once drops, then the lift raises
     * it again. The resize then holds the surface at [KeyboardRise.from] less the keyboard's lift so
     * far, so the card's top edge only ever rises.
     */
    fun expectKeyboard() {
        keyboardCue = true
        cueGeneration++
    }

    /**
     * Records [height] from the card's measure. The comparison doesn't observe [target], so the
     * measure that writes it never re-runs for it.
     */
    fun record(height: Int) {
        if (Snapshot.withoutReadObservation { target } != height) target = height
    }

    /**
     * The surface's drawn height: the spring's value, or the target before the first settle. The
     * expressive spring overshoots a grow; the card's bounds stop the surface there, so its top
     * edge (and the header riding it) never leaves them.
     */
    fun surfaceHeight(): Float {
        if (!started) return target.toFloat()
        val rise = rise
        val drawn = if (rise == null) surface.value else maxOf(surface.value, rise.from - (imeLift() - rise.lift))
        return drawn.coerceAtMost(maxOf(held, target).toFloat())
    }

    /**
     * Returns once the keyboard has done what it is going to for [rise]: covered the whole shrink, or
     * started and then stopped moving. A keyboard that never starts (a hardware one) times out.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitKeyboard(rise: KeyboardRise, needed: Float) {
        val started = withTimeoutOrNull(TrayMotion.KEYBOARD_GRACE_MILLIS) {
            snapshotFlow { imeLift() - rise.lift }.first { it != 0f }
        } != null
        if (!started) return
        snapshotFlow { imeLift() - rise.lift }
            .mapLatest { moved -> if (moved < needed) delay(TrayMotion.KEYBOARD_SETTLE_MILLIS) }
            .first()
    }

    /** Springs the surface to each new target on [spec]; the held height drops only once a shrink settles. */
    suspend fun run(spec: FiniteAnimationSpec<Float>) = coroutineScope {
        // A cue the next resize never takes (the page kept its size) must not clamp a later one.
        launch {
            snapshotFlow { cueGeneration }.collectLatest {
                if (keyboardCue) {
                    delay(TrayMotion.KEYBOARD_CUE_MILLIS)
                    keyboardCue = false
                }
            }
        }
        snapshotFlow { target }
            .filter { it > 0 }
            .collectLatest { next ->
                if (!started) {
                    surface.snapTo(next.toFloat())
                    held = next
                    started = true
                    return@collectLatest
                }
                val cued = keyboardCue
                keyboardCue = false
                // Take over from what is drawn now, a clamp a newer step interrupts included.
                val from = surfaceHeight()
                if (rise != null) surface.snapTo(from)
                rise = if (cued && from > next) KeyboardRise(from, imeLift()) else null
                held = maxOf(held, next)
                val r = rise
                if (r == null) {
                    surface.animateTo(next.toFloat(), spec)
                } else {
                    // The spring runs under the clamp while the keyboard comes, so the card's top
                    // only rises; whatever the keyboard leaves of the shrink then eases down.
                    coroutineScope {
                        val spring = launch { surface.animateTo(next.toFloat(), spec) }
                        awaitKeyboard(r, needed = r.from - next)
                        val now = surfaceHeight()
                        rise = null
                        spring.cancelAndJoin()
                        surface.snapTo(now)
                    }
                    surface.animateTo(next.toFloat(), spec)
                }
                held = next
            }
    }
}

@Composable
internal fun rememberTrayResizeState(): TrayResizeState = remember { TrayResizeState() }

/** The resize state of the card a page sits in, for [TrayPage]'s keyboard cue; null outside a card. */
internal val LocalTrayResize = staticCompositionLocalOf<TrayResizeState?> { null }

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
