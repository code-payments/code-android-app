package com.getcode.ui.components.tray

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.resources.Res
import com.getcode.ui.components.resources.cd_trayBack
import com.getcode.ui.components.resources.cd_trayClose
import com.getcode.ui.components.resources.cd_trayPane
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

/**
 * A tray for a stepped [flow]: the header (the step's [icon], or a [headerTitle] level with the X
 * for a step with no icon), the step's [page] (a [TrayPage]) and its [actions] in a [TrayActionBar].
 *
 * The X goes back a step, or calls [onClose] on the root; with [onClose] null the root shows no X.
 * System back and predictive back go back a step too, and on the root fall through to the host. A
 * change of step cross-fades the page (and a changed icon) on [TrayMotion] and the card grows or
 * shrinks to it on [TrayMotion.Resize], its top edge moving while the actions stay put.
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
            flow = flow, generation = flow.generation, step = flow.current, canGoBack = flow.canGoBack,
            interactive = true, onClose = onClose, actions = actions, modifier = modifier, icon = icon,
            headerTitle = headerTitle, style = style, page = page, onSendActionRunningChanged = {},
        )
        return
    }

    // In a sheet, a queued tray is a new tray: the sheet slides off with the one that finished, and
    // slides back up with the next. The flow has already moved on, so the outgoing tray's last step
    // stays on screen until the sheet is down.
    var presentedGeneration by remember { mutableIntStateOf(flow.generation) }
    val lastPresented = remember { LastPresentedStep(flow.current, flow.canGoBack) }
    val advancing = flow.generation != presentedGeneration
    val step = if (advancing) lastPresented.step else flow.current
    // The X keeps the outgoing step's back-or-close choice: the flow's own now belongs to the next tray.
    val canGoBack = if (advancing) lastPresented.canGoBack else flow.canGoBack
    SideEffect {
        if (!advancing) {
            lastPresented.step = flow.current
            lastPresented.canGoBack = flow.canGoBack
        }
    }
    // True from the moment a cycle starts until the next tray has risen. The shield only blocks
    // pointers, so the X, back and the actions are disabled for TalkBack and keyboards too while
    // the flow has moved on or the sheet is moving.
    var cycling by remember { mutableStateOf(false) }
    // True while the presented tray's send action runs. Its own completion moves the queue on after
    // the action, so this is false by then; any other advance waits, since the tray is locked.
    var sendActionRunning by remember { mutableStateOf(false) }

    // One loop for the tray's life, not one effect per advance: an advance landing mid-cycle must
    // not cancel the cycle under way, or the sheet could stop at hidden with no cycle to bring it
    // back up. The swap takes the newest tray, and anything that came after it gets a cycle of its own.
    val currentCycle by rememberUpdatedState(cycle)
    LaunchedEffect(flow) {
        while (true) {
            snapshotFlow { flow.generation != presentedGeneration && !sendActionRunning }.first { it }
            cycling = true
            try {
                currentCycle { presentedGeneration = flow.generation }
            } finally {
                cycling = false
            }
        }
    }

    // Keyed so the next tray starts fresh: its own height, page and X, with nothing carried over
    // from the tray before it.
    key(presentedGeneration) {
        TrayStackContent(
            flow = flow, generation = presentedGeneration, step = step, canGoBack = canGoBack,
            interactive = !advancing && !cycling, onClose = onClose, actions = actions,
            modifier = modifier, icon = icon, headerTitle = headerTitle, style = style, page = page,
            onSendActionRunningChanged = { sendActionRunning = it },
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
    interactive: Boolean,
    onClose: (() -> Unit)?,
    actions: (Step) -> List<TrayAction>,
    modifier: Modifier,
    icon: (Step) -> TrayIcon?,
    headerTitle: (Step) -> String?,
    style: TrayStyle,
    page: @Composable (Step) -> Unit,
    onSendActionRunningChanged: (Boolean) -> Unit,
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

    TrayBackHandler(enabled = canGoBack && !isSending && interactive) { flow.back() }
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
                content = header,
                titles = titles.takeIf { screenReaderOn },
                iconColor = style.iconColor,
                reducesMotion = reducesMotion,
                close = when {
                    canGoBack -> CloseAction(
                        description = Res.string.cd_trayBack,
                        enabled = !isSending && interactive,
                        onClick = { flow.back() },
                    )
                    onClose != null -> CloseAction(
                        description = Res.string.cd_trayClose,
                        enabled = !isSending && interactive,
                        onClick = { flow.close(onClose) },
                    )
                    else -> null
                },
            )
        },
        page = {
            CompositionLocalProvider(LocalTraySendInFlight provides isSending) {
                AnimatedContent(
                    targetState = stepIdentity,
                    transitionSpec = TrayMotion.pageTransition(reducesMotion),
                    contentAlignment = Alignment.TopStart,
                    label = "Tray page",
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
                    onSendActionRunningChanged = onSendActionRunningChanged,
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
private fun TrayHeader(
    content: HeaderContent,
    titles: TrayTitles?,
    iconColor: Color,
    reducesMotion: Boolean,
    close: CloseAction?,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        // The same icon on the next step stays put; only a change swaps it.
        AnimatedContent(
            targetState = content,
            modifier = Modifier.weight(1f),
            transitionSpec = {
                if (initialState.icon == null && targetState.icon == null) {
                    TrayMotion.headerTitleTransition<HeaderContent>().invoke(this)
                } else {
                    TrayMotion.pageTransition<HeaderContent>(reducesMotion).invoke(this)
                }
            },
            contentAlignment = Alignment.TopStart,
            label = "Tray header",
        ) { shown ->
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
                    else -> Spacer(Modifier.size(TrayMetrics.CloseSize))
                }
            }
        }
        if (close != null) {
            // Each queued tray brings its own X, fading in with its page. Only the incoming copy is
            // interactive and exposed to TalkBack so a double-tap mid-crossfade can't hit the
            // outgoing X.
            AnimatedContent(
                targetState = content.generation,
                transitionSpec = TrayMotion.pageTransition(reducesMotion),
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
        } else {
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
    LaunchedEffect(resize) { resize.run() }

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
                shape = TraySurfaceShape(TrayMetrics.CornerRadius, resize.surfaceHeight())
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
        val iconToTitle = TrayMetrics.IconToTitle.roundToPx()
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
            header.forEach { it.placeRelative(padding, headerY) }
            page.forEach { it.placeRelative(padding, headerY + headerHeight + iconToTitle) }
            actions.forEach { it.placeRelative(padding, height - bottom - actionsHeight) }
        }
    }
}

private fun Constraints.constrainHeight(height: Int): Int =
    height.coerceIn(minHeight, if (hasBoundedHeight) maxHeight else Int.MAX_VALUE)

/** The card's drawn surface: [surfaceHeight] tall at the bottom of the bounds, its top corners rounded. */
private class TraySurfaceShape(private val radius: Dp, private val surfaceHeight: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { radius.toPx() }
        return Outline.Rounded(
            RoundRect(
                left = 0f,
                top = (size.height - surfaceHeight).coerceAtLeast(0f),
                right = size.width,
                bottom = size.height,
                topLeftCornerRadius = CornerRadius(r, r),
                topRightCornerRadius = CornerRadius(r, r),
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
     * Records [height] from the card's measure. The comparison doesn't observe [target], so the
     * measure that writes it never re-runs for it.
     */
    fun record(height: Int) {
        if (Snapshot.withoutReadObservation { target } != height) target = height
    }

    /** The surface's drawn height: the spring's value, or the target before the first settle. */
    fun surfaceHeight(): Float = if (started) surface.value else target.toFloat()

    /** Springs the surface to each new target; the held height drops only once a shrink settles. */
    suspend fun run() {
        snapshotFlow { target }
            .filter { it > 0 }
            .collectLatest { next ->
                if (!started) {
                    surface.snapTo(next.toFloat())
                    held = next
                    started = true
                    return@collectLatest
                }
                held = maxOf(held, next)
                surface.animateTo(next.toFloat(), TrayMotion.Resize)
                held = next
            }
    }
}

@Composable
internal fun rememberTrayResizeState(): TrayResizeState = remember { TrayResizeState() }
