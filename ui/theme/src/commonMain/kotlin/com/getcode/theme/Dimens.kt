package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.getcode.utils.BuildFlags

val topBarHeight = 56.dp

/**
 * The capsule buttons' metrics, from the shared tokens' `metrics.button`. Fixed dp, not scaled with
 * the window size class.
 */
object ButtonMetrics {
    /** A full-width button's height: M3's, where iOS draws 54. */
    val Height: Dp = 56.dp

    /** A compact button's height: M3's, where iOS draws 44. */
    val CompactHeight: Dp = 40.dp

    /** A text link's full-width tap box: M3's minimum touch target, where iOS draws 44. */
    val TextLinkHeight: Dp = 48.dp

    /**
     * An inline pill's height in a row: M3's chip height, where iOS's `JoinRequestCapsuleStyle`
     * draws 30. Not a shared token: iOS keeps that style in its screen.
     */
    val PillHeight: Dp = 32.dp

    /** An inline pill's label inset from its round ends, as iOS's `JoinRequestCapsuleStyle`. */
    val PillInset: Dp = 14.dp

    /** Between two buttons that sit together, stacked or side by side. */
    val Gap: Dp = 12.dp

    /** A label's inset from the round ends, and a screen's button inset. */
    val HorizontalInset: Dp = 20.dp

    /**
     * A screen-ending button's gap above the device's bottom edge (or the 3-button bar or keyboard
     * over it): the same as its inset from the sides, as iOS's `bottomEdgePadding()`.
     */
    val BottomEdgeInset: Dp = HorizontalInset

    /**
     * The least gap above the glass in gesture navigation, where the handle is drawn about 10 dp
     * from the edge. Android only: iOS keeps [BottomEdgeInset] (its indicator is thinner against a
     * larger corner). The 3-button bar and the keyboard still take [BottomEdgeInset] above them.
     */
    val BottomEdgeInsetGesture: Dp = 32.dp

    /**
     * The gap under a screen-ending text link's 48 dp box, which clears its label of the gesture
     * handle; iOS's `Metrics.buttonPaddingUnderTextLink`.
     */
    val BottomEdgeInsetUnderTextLink: Dp = 32.dp

    /** How far a one-line label shrinks before it ellipsizes. */
    const val MinimumScaleFactor: Float = 0.8f
}

internal val LocalDimens = staticCompositionLocalOf<Dimensions> {
    error("No Dimensions provided")
}

@Composable
fun calculateDimensions(
    logDimensions: Boolean = BuildFlags.isDebug,
    screenSizeDp: ScreenSizeDp = currentScreenSizeDp()
): Dimensions {

    val screenWidthDp = screenSizeDp.widthDp
    val screenHeightDp = screenSizeDp.heightDp

    val (widthSizeClass, heightSizeClass) = rememberWindowSizeClass(
        logDimensions = logDimensions, screenSizeDp = screenSizeDp
    )

    return Dimensions(
        screenWidth = screenWidthDp.dp,
        screenHeight = screenHeightDp.dp,
        inset = when (widthSizeClass) {
            WindowSizeClass.COMPACT -> 10.dp
            WindowSizeClass.NORMAL -> 20.dp
            WindowSizeClass.MEDIUM,
            WindowSizeClass.LARGE,
            -> 30.dp
        },
        grid = when (widthSizeClass) {
            WindowSizeClass.COMPACT -> GridDimensionSet(
                2.5.dp,
                5.dp,
                7.5.dp,
                10.dp,
                12.5.dp,
                15.dp,
                17.5.dp,
                20.dp,
                22.5.dp,
                25.dp,
                27.5.dp,
                30.dp,
                32.5.dp,
                35.dp,
                37.5.dp,
                40.dp,
                42.5.dp,
                45.dp,
                47.5.dp,
                50.dp
            )

            WindowSizeClass.NORMAL -> GridDimensionSet(
                5.dp,
                10.dp,
                15.dp,
                20.dp,
                25.dp,
                30.dp,
                35.dp,
                40.dp,
                45.dp,
                50.dp,
                55.dp,
                60.dp,
                65.dp,
                70.dp,
                75.dp,
                80.dp,
                85.dp,
                90.dp,
                95.dp,
                100.dp
            )

            WindowSizeClass.MEDIUM,
            WindowSizeClass.LARGE,
            -> GridDimensionSet(
                7.5.dp,
                15.dp,
                22.5.dp,
                30.dp,
                37.5.dp,
                45.dp,
                52.5.dp,
                60.dp,
                67.5.dp,
                75.dp,
                82.5.dp,
                90.dp,
                97.5.dp,
                105.dp,
                112.5.dp,
                120.dp,
                127.5.dp,
                135.dp,
                142.5.dp,
                150.dp
            )
        },
        widthWindowSizeClass = widthSizeClass,
        heightWindowSizeClass = heightSizeClass,
    )
}


@Composable
fun ProvideDimens(
    dimensions: Dimensions,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalDimens provides dimensions, content = content)
}

enum class WindowSizeClass { COMPACT, NORMAL, MEDIUM, LARGE }

/** Fixed 8pt grid **/
private val staticGridPreset =
    GridDimensionSet(
        x1 = 4.dp,
        x2 = 8.dp,
        x3 = 12.dp,
        x4 = 16.dp,
        x5 = 20.dp,
        x6 = 24.dp,
        x7 = 28.dp,
        x8 = 32.dp,
        x9 = 36.dp,
        x10 = 40.dp,
        x11 = 44.dp,
        x12 = 48.dp,
        x13 = 52.dp,
        x14 = 56.dp,
        x15 = 60.dp,
        x16 = 64.dp,
        x17 = 68.dp,
        x18 = 72.dp,
        x19 = 76.dp,
        x20 = 80.dp,
    )

/** Fixed 5pt grid **/
private val static5GridPreset =
    GridDimensionSet(
        x1 = 5.dp,
        x2 = 10.dp,
        x3 = 15.dp,
        x4 = 20.dp,
        x5 = 25.dp,
        x6 = 30.dp,
        x7 = 35.dp,
        x8 = 40.dp,
        x9 = 45.dp,
        x10 = 50.dp,
        x11 = 55.dp,
        x12 = 60.dp,
        x13 = 65.dp,
        x14 = 70.dp,
        x15 = 75.dp,
        x16 = 80.dp,
        x17 = 85.dp,
        x18 = 90.dp,
        x19 = 95.dp,
        x20 = 100.dp
    )

class Dimensions(
    val none: Dp = 0.dp,
    val border: Dp = 1.dp,
    val thickBorder: Dp = 2.dp,
    val modalHeightRatio: Float = 0.925f,
    val inset: Dp,
    val screenWidth: Dp = Dp.Unspecified,
    val screenHeight: Dp = Dp.Unspecified,
    val widthWindowSizeClass: WindowSizeClass = WindowSizeClass.NORMAL,
    val heightWindowSizeClass: WindowSizeClass = WindowSizeClass.NORMAL,
    /**
     * Material design has grid spacings by 4dp increments for normal use cases
     * This field is dynamically sized based on screen size
     */
    val grid: GridDimensionSet,
    /**
     * A static grid that is screen size independent based on Material design 4dp spacing
     */
    val staticGrid: GridDimensionSet = static5GridPreset,
) {
    val isMediumWidth: Boolean
        get() = widthWindowSizeClass == WindowSizeClass.MEDIUM

    val isLargeWidth: Boolean
        get() = widthWindowSizeClass == WindowSizeClass.LARGE
}

data class GridDimensionSet(
    val x1: Dp,
    val x2: Dp,
    val x3: Dp,
    val x4: Dp,
    val x5: Dp,
    val x6: Dp,
    val x7: Dp,
    val x8: Dp,
    val x9: Dp,
    val x10: Dp,
    val x11: Dp,
    val x12: Dp,
    val x13: Dp,
    val x14: Dp,
    val x15: Dp,
    val x16: Dp,
    val x17: Dp,
    val x18: Dp,
    val x19: Dp,
    val x20: Dp,
)
