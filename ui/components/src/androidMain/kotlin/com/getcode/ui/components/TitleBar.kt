package com.getcode.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.rounded.RestorePage
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.util.resources.icons.CentralIcon
import com.getcode.navigation.core.LocalCodeNavigator
import dev.chrisbanes.haze.HazeState
import com.getcode.navigation.flow.FlowDismissStyle
import com.getcode.navigation.flow.LocalFlowDismissStyle
import com.getcode.navigation.scenes.LocalSheetNavigator
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.AppBarDefaults.EndActionSlotHolder
import com.getcode.ui.utils.calculateHorizontalPadding
import kotlin.math.max

object AppBarDefaults {
    val ContentPadding: PaddingValues
        @Composable get() = PaddingValues(
            vertical = CodeTheme.dimens.grid.x1,
            horizontal = CodeTheme.dimens.grid.x2
        )

    internal val IconSize = 20.dp

    /** A Central glyph's size in a bar control, the size iOS's bar draws it. */
    internal val CentralGlyphSize = 22.dp

    // The bar's own height and the padding its leading and trailing slots put around a control.
    // Named because [leadingControlTouchOutset] has to agree with [TopAppBarBase] on both.
    internal val BarHeight = 56.dp
    internal val SlotPadding = 5.dp

    /**
     * How far the bar's leading and trailing controls sit from the screen edge, for content under
     * the bar that should line up with them.
     */
    val ControlInset: Dp
        @Composable get() = CodeTheme.dimens.grid.x2 + SlotPadding

    /**
     * How far a leading control's touch target can grow past it, for a start-aligned title: to the bar's
     * leading edge, top and bottom, and across the gap up to where the title starts. For use with
     * `Modifier.expandedTouchTarget` on a control whose title is tappable too, so a tap that misses
     * the control lands on it rather than in dead space next to the title.
     */
    @Composable
    fun leadingControlTouchOutset(
        contentPadding: PaddingValues = ContentPadding,
        controlSize: Dp = CircularIconButtonDefaults.ButtonSize,
    ): PaddingValues {
        val direction = LocalLayoutDirection.current
        val start = contentPadding.calculateStartPadding(direction)
        val end = contentPadding.calculateEndPadding(direction)
        // Mirrors TopAppBarBase: the slot is centred in the bar and then pushed down by the top
        // padding, and the title starts one slot plus both horizontal paddings in.
        val controlTop = (BarHeight - (controlSize + SlotPadding * 2)) / 2 +
            contentPadding.calculateTopPadding() + SlotPadding
        return PaddingValues(
            start = start + SlotPadding,
            top = controlTop,
            end = SlotPadding + end,
            bottom = BarHeight - controlTop - controlSize,
        )
    }

    @Composable
    fun UpNavigation(modifier: Modifier = Modifier, hazeState: HazeState? = null, onClick: () -> Unit) {
        CircularIconButton(
            modifier = modifier,
            hazeState = hazeState,
            onClick = onClick,
            testTag = "action_back"
        ) { size ->
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                contentDescription = "",
                tint = Color.White,
                modifier = Modifier.requiredSize(size),
            )
        }
    }

    /**
     * A ✕ that calls [onClick]. Given a [glyph], it draws that Central glyph at [CentralGlyphSize]
     * instead of Material's ✕, for the screens whose iOS counterpart moved to Central.
     */
    @Composable
    fun Close(
        modifier: Modifier = Modifier,
        hazeState: HazeState? = null,
        glyph: CentralIcon? = null,
        onClick: () -> Unit,
    ) {
        CircularIconButton(
            modifier = modifier,
            hazeState = hazeState,
            onClick = onClick,
            testTag = "action_close"
        ) { size ->
            if (glyph != null) {
                FlipcashIcon(icon = glyph, contentDescription = "", size = CentralGlyphSize, tint = Color.White)
            } else {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "",
                    tint = Color.White,
                    modifier = Modifier.requiredSize(size),
                )
            }
        }
    }

    /**
     * Trailing "+" — a title bar's create action (e.g. starting a new chat). A non-null
     * [containerColor] draws a solid filled circle (no glass, no rim) with the icon in [contentColor].
     * It takes precedence over [hazeState], which is ignored while it is set.
     */
    @Composable
    fun Add(
        modifier: Modifier = Modifier,
        hazeState: HazeState? = null,
        containerColor: Color? = null,
        contentColor: Color = Color.White,
        onClick: () -> Unit,
    ) {
        CircularIconButton(
            modifier = modifier,
            hazeState = hazeState,
            containerColor = containerColor,
            onClick = onClick,
            testTag = "action_add"
        ) { size ->
            Icon(
                imageVector = Icons.Outlined.Add,
                contentDescription = "",
                tint = contentColor,
                modifier = Modifier.requiredSize(size),
            )
        }
    }

    @Composable
    fun Share(modifier: Modifier = Modifier, hazeState: HazeState? = null, onClick: () -> Unit) {
        CircularIconButton(
            modifier = modifier,
            hazeState = hazeState,
            onClick = onClick,
            testTag = "action_share"
        ) { _ ->
            FlipcashIcon(
                icon = CentralIcon.shareOs,
                contentDescription = "",
                size = CentralGlyphSize,
                tint = Color.White,
            )
        }
    }

    @Composable
    fun Leave(modifier: Modifier = Modifier, onClick: () -> Unit) {
        CircularIconButton(modifier = modifier, onClick = onClick) { size ->
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Logout,
                contentDescription = "",
                tint = Color.White,
                modifier = Modifier.requiredSize(size),
            )
        }
    }

    @Composable
    fun Settings(modifier: Modifier = Modifier, onClick: () -> Unit) {
        CircularIconButton(modifier = modifier, onClick = onClick) { size ->
            Icon(
                painter = painterResource(R.drawable.ic_settings_outline),
                contentDescription = "",
                tint = Color.White,
                modifier = Modifier.requiredSize(size),
            )
        }
    }

    @Composable
    fun Overflow(
        modifier: Modifier = Modifier,
        onClick: () -> Unit
    ) {
        CircularIconButton(modifier = modifier, onClick = onClick) { size ->
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = "",
                tint = Color.White,
                modifier = Modifier.requiredSize(size),
            )
        }
    }

    @Composable
    fun Reset(
        modifier: Modifier = Modifier,
        onClick: () -> Unit
    ) {
        CircularIconButton(modifier = modifier, onClick = onClick) { size ->
            Icon(
                imageVector = Icons.Rounded.RestorePage,
                contentDescription = "",
                tint = Color.White,
                modifier = Modifier.requiredSize(size),
            )
        }
    }

    @Composable
    fun Title(
        modifier: Modifier = Modifier,
        text: String = "",
        style: TextStyle = CodeTheme.typography.screenTitle,
    ) {
        Text(
            modifier = modifier,
            text = text,
            style = style,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }

    @Composable
    internal fun EndActionSlotHolder(content: @Composable RowScope.() -> Unit) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(
                CodeTheme.dimens.grid.x2
            )
        ) {
            content()
        }
    }
}

@Composable
fun AppBarWithTitle(
    modifier: Modifier = Modifier,
    title: String = "",
    titleTextStyle: TextStyle = CodeTheme.typography.screenTitle,
    titleContent: (@Composable () -> Unit)? = null,
    titleAlignment: Alignment.Horizontal = Alignment.Start,
    contentPadding: PaddingValues = AppBarDefaults.ContentPadding,
    onBackIconClicked: (() -> Unit)? = null,
    // Force the leading control to be a Close (✕) in the LEADING (left) slot rather than a back arrow —
    // for screens that are a modal dismiss, not a true back nav (e.g. currency-info). This differs from
    // the sheet-root Close, which sits on the trailing edge.
    leadingDismiss: Boolean = false,
    hazeState: HazeState? = null,
    // A screen's own leading control, for a root screen with no back or close to put there. Ignored
    // when [onBackIconClicked] asks for the nav control. A centred title keeps its place whether
    // this draws anything or not: the base reserves a back button's width either way.
    leadingContent: @Composable () -> Unit = { },
    endContent: @Composable RowScope.() -> Unit = { },
) {
    val navigator = LocalCodeNavigator.current
    val flowDismissStyle = LocalFlowDismissStyle.current

    // A non-null [onBackIconClicked] asks for a leading nav control; its icon adapts to context.
    // It's a Close (✕) when this screen can only leave its scope — the root of a sheet's own back
    // stack, or a flow that opted into [FlowDismissStyle.Close] — and a back arrow (←) when it can
    // pop within that scope. This internalizes the back-vs-close branch sheet screens used to
    // hand-roll. We only treat it as a sheet root for plain bottom-sheet content
    // ([LocalSheetNavigator] present); full-screen roots keep a back arrow, and a flow drives its
    // own swap through [flowDismissStyle] — a flow's inner stack is always depth-1 at its first
    // step, so reading its size here would wrongly show a Close even when the flow was pushed on
    // top of other content (e.g. Swap opened from Token Info).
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
                    AppBarDefaults.Close(hazeState = hazeState) { onBackIconClicked() }
                } else if (!showClose) {
                    AppBarDefaults.UpNavigation(hazeState = hazeState) { onBackIconClicked() }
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
        // conventional dismiss position. [TopAppBarBase] already lays these out in an
        // [EndActionSlotHolder], so a back arrow never has to share the leading slot with a close.
        rightContents = {
            endContent()
            if (showClose) {
                AppBarDefaults.Close(hazeState = hazeState) { onBackIconClicked() }
            }
        },
    )
}

/**
 * A tab home's title bar: [title] in the large screen title style, flush with the inset, and
 * [endContent] at the end, with no leading control. Tabs that sit side by side draw their titles
 * through this, so switching between them leaves the title where it is.
 */
@Composable
fun AppBarWithLargeTitle(
    title: String,
    modifier: Modifier = Modifier,
    endContent: @Composable RowScope.() -> Unit = { },
) {
    AppBarWithTitle(
        modifier = modifier,
        title = title,
        titleTextStyle = CodeTheme.typography.screenTitleLarge,
        // With nothing in the leading slot, a Start title sits at the inset.
        titleAlignment = Alignment.Start,
        endContent = endContent,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopAppBarBase(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = AppBarDefaults.ContentPadding,
    leftIcon: @Composable () -> Unit = { },
    titleRegion: @Composable () -> Unit = { },
    rightContents: @Composable RowScope.() -> Unit = { },
    titleAlignment: Alignment.Horizontal = Alignment.CenterHorizontally // New parameter
) {
    val inset = CodeTheme.dimens.inset
    val horizontal = contentPadding.calculateHorizontalPadding()

    val emptyLeftSlot = @Composable {
        Box(modifier = Modifier.padding(AppBarDefaults.SlotPadding)) {
            AppBarDefaults.UpNavigation { }
        }
    }
    val leftSlot = @Composable {
        Box(modifier = Modifier.padding(AppBarDefaults.SlotPadding)) {
            leftIcon()
        }
    }

    val rightSlot = @Composable {
        Box(modifier = Modifier.padding(AppBarDefaults.SlotPadding)) {
            EndActionSlotHolder {
                rightContents()
            }
        }
    }

    val isInsideSheet = LocalSheetNavigator.current != null

    SubcomposeLayout(
        modifier = modifier
            .then(
                if (!isInsideSheet) {
                    Modifier.windowInsetsPadding(WindowInsets.statusBars)
                } else Modifier
            )
            .height(AppBarDefaults.BarHeight),
    ) { constraints ->
        // A centered title needs a phantom leading slot (a back button's worth of width) so it
        // stays optically centered against the end actions even when there's no real leading
        // control. A start/end-aligned title has no such need — reserving it would only indent the
        // title past a control that isn't there — so skip it and let the title sit flush.
        val isCentered = titleAlignment == Alignment.CenterHorizontally

        // Measure left icon, if provided
        val emptyLeftIconPlaceable = if (isCentered) {
            subcompose("empty_leftIcon", emptyLeftSlot).firstOrNull()?.measure(
                constraints.copy(minWidth = 0, minHeight = 0)
            )
        } else {
            null
        }
        val leftIconPlaceable = subcompose("leftIcon", leftSlot).firstOrNull()?.measure(
            constraints.copy(minWidth = 0, minHeight = 0)
        )
        // [leftSlot] wraps [leftIcon] in a 5dp-padded Box, so it has width even when the icon
        // renders nothing. Probe the raw icon to tell an actual leading control from an empty slot.
        val hasLeadingControl = subcompose("leftIcon_probe", leftIcon).firstOrNull()
            ?.measure(constraints.copy(minWidth = 0, minHeight = 0))
            ?.let { it.width > 0 } ?: false

        // Measure right contents, if provided
        val rightContentsPlaceable =
            subcompose("rightContents", rightSlot).firstOrNull()?.measure(
                constraints.copy(minWidth = 0, minHeight = 0)
            )

        // Calculate the remaining space for the title region. A slot with no real control
        // contributes no leading width, so a start-aligned title falls through to the flush
        // `inset` position instead of being indented past a control that isn't there.
        val realLeftWidth = if (hasLeadingControl) leftIconPlaceable?.width ?: 0 else 0
        val leftIconWidth = max(realLeftWidth, emptyLeftIconPlaceable?.width ?: 0)
        val rightContentsWidth = rightContentsPlaceable?.width ?: 0
        val remainingWidth =
            constraints.maxWidth - leftIconWidth - rightContentsWidth - (contentPadding.calculateLeftPadding(
                layoutDirection
            ).roundToPx() * 2) - (contentPadding.calculateRightPadding(layoutDirection)
                .roundToPx() * 2)

        // Measure title region with the remaining space, if provided
        val titleRegionPlaceable = subcompose("titleRegion", titleRegion).firstOrNull()?.measure(
            constraints.copy(minWidth = 0, minHeight = 0, maxWidth = remainingWidth)
        )

        layout(constraints.maxWidth, constraints.maxHeight) {
            // Place the leading control only when there is one. The centered phantom slot reserves
            // width (to keep the title optically centered) but is never drawn.
            if (hasLeadingControl) {
                leftIconPlaceable?.let { placeable ->
                    placeable.placeRelative(
                        x = contentPadding.calculateLeftPadding(layoutDirection).roundToPx(),
                        y = (constraints.maxHeight - placeable.height) / 2 +
                            contentPadding.calculateTopPadding().roundToPx()
                    )
                }
            }

            // Place right contents, if present
            rightContentsPlaceable?.placeRelative(
                x = constraints.maxWidth - rightContentsWidth - contentPadding.calculateRightPadding(
                    layoutDirection
                ).roundToPx(),
                y = (constraints.maxHeight - rightContentsPlaceable.height) / 2 + contentPadding.calculateTopPadding()
                    .roundToPx()
            )

            // Place title region with configurable alignment
            val titleX = when (titleAlignment) {
                Alignment.Start -> {
                    if (leftIconWidth == 0) inset.roundToPx()
                    else leftIconWidth + horizontal.roundToPx()
                }

                Alignment.End -> constraints.maxWidth - rightContentsWidth - contentPadding.calculateRightPadding(
                    layoutDirection
                ).roundToPx() - (titleRegionPlaceable?.width ?: 0)

                else -> (constraints.maxWidth - (titleRegionPlaceable?.width ?: 0)) / 2
            }

            // Place title region
            titleRegionPlaceable?.placeRelative(
                x = titleX,
                y = (constraints.maxHeight - (titleRegionPlaceable.height)) / 2 + contentPadding.calculateTopPadding()
                    .roundToPx()
            )
        }
    }
}

@Preview
@Composable
fun Preview_TitleBar(

) {
    DesignSystem {
        AppBarWithTitle(onBackIconClicked = {}, title = "Hey")
    }
}