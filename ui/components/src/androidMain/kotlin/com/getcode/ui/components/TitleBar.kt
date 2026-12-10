package com.getcode.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.rounded.RestorePage
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.FlowDismissStyle
import com.getcode.navigation.flow.LocalFlowDismissStyle
import com.getcode.navigation.scenes.LocalSheetNavigator
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.icons.CentralIcon
import dev.chrisbanes.haze.HazeState

/**
 * The pieces of a screen's top app bar: M3's [TopAppBar] geometry and the controls that go in its
 * slots. Every control is an M3 [IconButton] (a 48dp target, a 24dp glyph, a bounded ripple) in
 * `textMain`; system glyphs are Material Symbols Rounded, Flipcash glyphs Central.
 */
object AppBarDefaults {
    /** The padding before the bar's leading slot and after its trailing slot: M3's. */
    val ContentPadding: PaddingValues
        get() = TopAppBarDefaults.ContentPadding

    internal val IconSize = 24.dp

    /** A Central glyph's size in a bar control, the size iOS's bar draws it. */
    internal val CentralGlyphSize = 22.dp

    /** The bar's height below the status bar: M3's small top app bar. */
    internal val BarHeight: Dp
        get() = TopAppBarDefaults.TopAppBarExpandedHeight

    // An IconButton's laid-out size (its minimum touch target), the 40dp circle it draws centred in
    // that, and the 4dp M3 sets around the leading and trailing slots.
    internal val ControlSize = 48.dp
    private val CircleSize = 40.dp
    private val SlotPadding = 4.dp

    /**
     * How far the bar's leading and trailing control circles sit from the screen edge (the 16dp
     * keyline, where iOS draws its bar buttons), for content under the bar that should line up with
     * them.
     */
    val ControlInset: Dp = 16.dp

    // What the bar adds inside M3's slot padding, before a leading control and after the trailing
    // ones, so a 48dp control's circle lands on [ControlInset] rather than 8dp in. A slot with
    // nothing in it takes none, so a title-only bar keeps its title on the keyline.
    internal val SlotInset: Dp
        get() = ControlInset - SlotPadding - (ControlSize - CircleSize) / 2

    /**
     * The frame a bar control that draws to its own edges (a bare 40dp [CircularIconButton], a text
     * capsule) wears, so it lays out as an [IconButton] does: 4dp clear at each side, and at least a
     * 48dp target. Its circle or capsule then lands on [ControlInset] like every other control.
     */
    val ControlFrame: Modifier
        get() = Modifier
            .minimumInteractiveComponentSize()
            .padding(horizontal = (ControlSize - CircleSize) / 2)

    /**
     * How far a leading control's touch target can grow past it, for a start-aligned title: to the
     * bar's leading edge, top and bottom, and across the gap up to where the title starts. For use
     * with `Modifier.expandedTouchTarget` on a control whose title is tappable too, so a tap that
     * misses the control lands on it rather than in dead space next to the title.
     */
    @Composable
    fun leadingControlTouchOutset(
        contentPadding: PaddingValues = ContentPadding,
        controlSize: Dp = ControlSize,
    ): PaddingValues {
        val direction = LocalLayoutDirection.current
        val start = contentPadding.calculateStartPadding(direction) + SlotInset
        // M3 centres the control in the bar and starts a start-aligned title just past the
        // navigation slot, which is the slot's padding, the bar's inset and its control.
        val controlTop = (BarHeight - controlSize) / 2
        val titleStart = start + controlSize + TitleGap
        return PaddingValues(
            start = start,
            top = controlTop,
            end = titleStart - start - controlSize,
            bottom = BarHeight - controlTop - controlSize,
        )
    }

    // The gap M3 leaves between the navigation slot and a start-aligned title.
    private val TitleGap = 4.dp

    /** The bar's colours: transparent, so what lies under the bar shows, with `textMain` content. */
    @Composable
    fun colors(): TopAppBarColors = TopAppBarDefaults.topAppBarColors(
        containerColor = Color.Transparent,
        scrolledContainerColor = Color.Transparent,
        navigationIconContentColor = CodeTheme.colors.textMain,
        titleContentColor = CodeTheme.colors.textMain,
        actionIconContentColor = CodeTheme.colors.textMain,
    )

    /**
     * A bar control: an M3 [IconButton] drawn as the app's 40dp circle, on `fillControl` (as
     * [CircularIconButton] draws it) unless [containerColor] says otherwise, in [contentColor]
     * (dimmed when disabled) around [content], tagged [testTag] for UI tests. Its touch target stays
     * M3's 48dp.
     */
    @Composable
    fun IconAction(
        onClick: () -> Unit,
        modifier: Modifier = Modifier,
        enabled: Boolean = true,
        testTag: String? = null,
        containerColor: Color = CodeTheme.colors.fillControl,
        contentColor: Color = CodeTheme.colors.textMain,
        content: @Composable () -> Unit,
    ) {
        IconButton(
            onClick = onClick,
            modifier = modifier.then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
            enabled = enabled,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = containerColor,
                contentColor = contentColor,
            ),
            content = content,
        )
    }

    /**
     * The up arrow (Material Symbols Rounded `arrow_back`), on the bar control's circle unless
     * [glass] puts it on the round glass button over [hazeState].
     */
    @Composable
    fun UpNavigation(
        modifier: Modifier = Modifier,
        hazeState: HazeState? = null,
        glass: Boolean = false,
        onClick: () -> Unit,
    ) {
        NavigationControl(onClick, modifier, hazeState.takeIf { glass }, testTag = "action_back") {
            Icon(painter = painterResource(R.drawable.ic_symbol_arrow_back), contentDescription = "")
        }
    }

    /**
     * A ✕ that calls [onClick]. Given a [glyph], it draws that Central glyph at [CentralGlyphSize]
     * instead of Material's ✕, for the screens whose iOS counterpart moved to Central. It draws bare
     * unless [glass] puts it on the round glass button over [hazeState].
     */
    @Composable
    fun Close(
        modifier: Modifier = Modifier,
        hazeState: HazeState? = null,
        glyph: CentralIcon? = null,
        glass: Boolean = false,
        onClick: () -> Unit,
    ) {
        NavigationControl(onClick, modifier, hazeState.takeIf { glass }, testTag = "action_close") {
            if (glyph != null) {
                FlipcashIcon(icon = glyph, contentDescription = "", size = CentralGlyphSize)
            } else {
                Icon(imageVector = Icons.Outlined.Close, contentDescription = "")
            }
        }
    }

    /** [IconAction], or the round glass button over [glassOver] when one is given. */
    @Composable
    private fun NavigationControl(
        onClick: () -> Unit,
        modifier: Modifier,
        glassOver: HazeState?,
        testTag: String,
        content: @Composable () -> Unit,
    ) {
        if (glassOver == null) {
            IconAction(onClick = onClick, modifier = modifier, testTag = testTag, content = content)
        } else {
            CircularIconButton(modifier = ControlFrame.then(modifier), hazeState = glassOver, onClick = onClick, testTag = testTag) {
                CompositionLocalProvider(LocalContentColor provides CodeTheme.colors.textMain, content = content)
            }
        }
    }

    /**
     * Trailing "+" — a title bar's create action (e.g. starting a new chat): a bar control whose
     * circle is filled with [containerColor] when it is set, with the icon in [contentColor].
     * [hazeState] is unused: the bar is tonal-free.
     */
    @Composable
    fun Add(
        modifier: Modifier = Modifier,
        @Suppress("UNUSED_PARAMETER") hazeState: HazeState? = null,
        containerColor: Color? = null,
        contentColor: Color = CodeTheme.colors.textMain,
        onClick: () -> Unit,
    ) {
        IconAction(
            onClick = onClick,
            modifier = modifier,
            testTag = "action_add",
            containerColor = containerColor ?: CodeTheme.colors.fillControl,
            contentColor = contentColor,
        ) {
            Icon(imageVector = Icons.Outlined.Add, contentDescription = "")
        }
    }

    @Composable
    fun Share(
        modifier: Modifier = Modifier,
        @Suppress("UNUSED_PARAMETER") hazeState: HazeState? = null,
        onClick: () -> Unit,
    ) {
        IconAction(onClick = onClick, modifier = modifier, testTag = "action_share") {
            FlipcashIcon(icon = CentralIcon.shareOs, contentDescription = "", size = CentralGlyphSize)
        }
    }

    @Composable
    fun Leave(modifier: Modifier = Modifier, onClick: () -> Unit) {
        IconAction(onClick = onClick, modifier = modifier) {
            Icon(imageVector = Icons.AutoMirrored.Outlined.Logout, contentDescription = "")
        }
    }

    @Composable
    fun Settings(modifier: Modifier = Modifier, onClick: () -> Unit) {
        IconAction(onClick = onClick, modifier = modifier) {
            Icon(painter = painterResource(R.drawable.ic_settings_outline), contentDescription = "")
        }
    }

    /** The overflow (Material Symbols Rounded `more_vert`). */
    @Composable
    fun Overflow(
        modifier: Modifier = Modifier,
        onClick: () -> Unit
    ) {
        IconAction(onClick = onClick, modifier = modifier) {
            Icon(painter = painterResource(R.drawable.ic_symbol_more_vert), contentDescription = "")
        }
    }

    @Composable
    fun Reset(
        modifier: Modifier = Modifier,
        onClick: () -> Unit
    ) {
        IconAction(onClick = onClick, modifier = modifier) {
            Icon(imageVector = Icons.Rounded.RestorePage, contentDescription = "")
        }
    }

    /**
     * A bar title's style: M3's `titleLarge` at SemiBold, the weight a tab home's large title takes
     * once it collapses into the same row, so a bar title has one weight across the app.
     */
    val TitleStyle: TextStyle
        @Composable get() = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold)

    /** A bar title: one line, ellipsized, in [style] ([TitleStyle] by default). */
    @Composable
    fun Title(
        modifier: Modifier = Modifier,
        text: String = "",
        style: TextStyle = TitleStyle,
    ) {
        Text(
            modifier = modifier,
            text = text,
            style = style,
            color = CodeTheme.colors.textMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * A screen's top app bar on M3's [TopAppBar]: [title] at [titleAlignment] (start or centre), an
 * optional leading nav control, and [endContent] at the end. The bar is transparent and pads itself
 * below the status bar, except inside a sheet.
 *
 * A non-null [onBackIconClicked] asks for a leading nav control whose glyph adapts to context: a
 * Close (✕) when this screen can only leave its scope — the root of a sheet's own back stack, or a
 * flow that opted into [FlowDismissStyle.Close] — and a back arrow when it can pop within it.
 *
 * [contentPadding] is M3's: its top and bottom add to the bar's 64dp height. [glassNavigation] puts
 * the nav control on the round glass button over [hazeState], for a bar over a cover photo.
 */
@Composable
fun AppBarWithTitle(
    modifier: Modifier = Modifier,
    title: String = "",
    titleTextStyle: TextStyle = AppBarDefaults.TitleStyle,
    titleContent: (@Composable () -> Unit)? = null,
    titleAlignment: Alignment.Horizontal = Alignment.Start,
    contentPadding: PaddingValues = AppBarDefaults.ContentPadding,
    onBackIconClicked: (() -> Unit)? = null,
    // Force the leading control to be a Close (✕) in the LEADING (left) slot rather than a back arrow —
    // for screens that are a modal dismiss, not a true back nav (e.g. currency-info). This differs from
    // the sheet-root Close, which sits on the trailing edge.
    leadingDismiss: Boolean = false,
    hazeState: HazeState? = null,
    glassNavigation: Boolean = false,
    // A screen's own leading control, for a root screen with no back or close to put there. Ignored
    // when [onBackIconClicked] asks for the nav control.
    leadingContent: @Composable () -> Unit = { },
    endContent: @Composable RowScope.() -> Unit = { },
) {
    val navigator = LocalCodeNavigator.current
    val flowDismissStyle = LocalFlowDismissStyle.current

    // We only treat it as a sheet root for plain bottom-sheet content ([LocalSheetNavigator]
    // present); full-screen roots keep a back arrow, and a flow drives its own swap through
    // [flowDismissStyle] — a flow's inner stack is always depth-1 at its first step, so reading its
    // size here would wrongly show a Close even when the flow was pushed on top of other content
    // (e.g. Swap opened from Token Info).
    val isSheetRoot = LocalSheetNavigator.current != null &&
            !navigator.isFlowNavigator &&
            navigator.backStack.size <= 1
    val showBack = onBackIconClicked != null
    // A trailing-edge Close for sheet roots / flows that opted in — suppressed when the caller asks for a
    // leading Close, which owns the dismiss instead.
    val showClose = showBack && !leadingDismiss &&
            (flowDismissStyle == FlowDismissStyle.Close || isSheetRoot)

    TopAppBarBase(
        modifier = modifier,
        contentPadding = contentPadding,
        leftIcon = {
            if (showBack) {
                if (leadingDismiss) {
                    AppBarDefaults.Close(hazeState = hazeState, glass = glassNavigation) { onBackIconClicked() }
                } else if (!showClose) {
                    AppBarDefaults.UpNavigation(hazeState = hazeState, glass = glassNavigation) { onBackIconClicked() }
                }
            } else {
                leadingContent()
            }
        },
        titleRegion = {
            if (titleContent != null) titleContent() else AppBarDefaults.Title(text = title, style = titleTextStyle)
        },
        titleAlignment = titleAlignment,
        // The caller's end actions always render; a Close (when the leading control resolves to
        // one) is appended after them so it sits furthest toward the screen edge — the
        // conventional dismiss position.
        rightContents = {
            endContent()
            if (showClose) {
                AppBarDefaults.Close(hazeState = hazeState, glass = glassNavigation) { onBackIconClicked() }
            }
        },
    )
}

@Composable
fun AppBarWithTitle(
    modifier: Modifier = Modifier,
    title: @Composable () -> Unit,
    titleAlignment: Alignment.Horizontal = Alignment.Start,
    contentPadding: PaddingValues = AppBarDefaults.ContentPadding,
    leftIcon: @Composable () -> Unit = { },
    rightContents: @Composable RowScope.() -> Unit = { }
) {
    TopAppBarBase(
        modifier = modifier,
        leftIcon = leftIcon,
        rightContents = rightContents,
        contentPadding = contentPadding,
        titleRegion = title,
        titleAlignment = titleAlignment
    )
}

/**
 * M3's small top app bar: [CenterAlignedTopAppBar] for a centred title, [TopAppBar] otherwise (an
 * End alignment draws at the start). Below the status bar outside a sheet; a sheet starts below it
 * already.
 */
@Composable
private fun TopAppBarBase(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = AppBarDefaults.ContentPadding,
    leftIcon: @Composable () -> Unit = { },
    titleRegion: @Composable () -> Unit = { },
    rightContents: @Composable RowScope.() -> Unit = { },
    titleAlignment: Alignment.Horizontal = Alignment.CenterHorizontally,
) {
    val isInsideSheet = LocalSheetNavigator.current != null
    val windowInsets = if (isInsideSheet) WindowInsets(0) else WindowInsets.statusBars
    val navigationIcon: @Composable () -> Unit = {
        Box(Modifier.insetUnlessEmpty(start = AppBarDefaults.SlotInset)) { leftIcon() }
    }
    val actions: @Composable RowScope.() -> Unit = {
        Row(
            modifier = Modifier.insetUnlessEmpty(end = AppBarDefaults.SlotInset),
            verticalAlignment = Alignment.CenterVertically,
        ) { rightContents() }
    }
    if (titleAlignment == Alignment.CenterHorizontally) {
        CenterAlignedTopAppBar(
            title = titleRegion,
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = actions,
            expandedHeight = AppBarDefaults.BarHeight,
            windowInsets = windowInsets,
            colors = AppBarDefaults.colors(),
            contentPadding = contentPadding,
        )
    } else {
        TopAppBar(
            title = titleRegion,
            modifier = modifier,
            navigationIcon = navigationIcon,
            actions = actions,
            expandedHeight = AppBarDefaults.BarHeight,
            windowInsets = windowInsets,
            colors = AppBarDefaults.colors(),
            contentPadding = contentPadding,
        )
    }
}

/**
 * Pads the content by [start] and [end] when it has any width, and takes no room when it is empty,
 * so a slot with no control in it leaves the title where M3 puts it.
 */
private fun Modifier.insetUnlessEmpty(start: Dp = 0.dp, end: Dp = 0.dp): Modifier =
    layout { measurable, constraints ->
        val horizontal = (start + end).roundToPx()
        val placeable = measurable.measure(constraints.offset(horizontal = -horizontal))
        if (placeable.width == 0) {
            layout(0, placeable.height) { placeable.placeRelative(0, 0) }
        } else {
            layout(placeable.width + horizontal, placeable.height) {
                placeable.placeRelative(start.roundToPx(), 0)
            }
        }
    }

@Preview
@Composable
fun Preview_TitleBar() {
    DesignSystem {
        AppBarWithTitle(onBackIconClicked = {}, title = "Hey")
    }
}
