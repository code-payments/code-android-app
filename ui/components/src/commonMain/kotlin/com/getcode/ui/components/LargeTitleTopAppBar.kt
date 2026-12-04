package com.getcode.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.DecayAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.animation.rememberSplineBasedDecay
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.TopAppBarState
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import com.getcode.theme.CodeTheme
import kotlin.math.abs

/**
 * A tab home's title bar: [title] large under the bar's controls, collapsing into the bar's own row
 * as the content scrolls (M3's [LargeFlexibleTopAppBar] driven by [scrollBehavior], built with
 * [rememberLargeTitleScrollBehavior]). [navigationIcon] and [actions] stay in the top row. The bar
 * is transparent, so a list passing under it shows through, and pads itself below the status bar.
 *
 * The title keeps M3's sizes for each row and takes SemiBold, the family's heaviest weight, where
 * iOS draws its tab titles Bold. [titleTestTag] tags the title text for UI tests.
 */
@Composable
fun LargeTitleTopAppBar(
    title: String,
    scrollBehavior: TopAppBarScrollBehavior?,
    modifier: Modifier = Modifier,
    titleTestTag: String? = null,
    navigationIcon: @Composable () -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
) {
    LargeFlexibleTopAppBar(
        title = {
            Text(
                modifier = Modifier
                    .semantics { heading() }
                    .then(if (titleTestTag != null) Modifier.testTag(titleTestTag) else Modifier),
                text = title,
                // The bar hands each row its own M3 style; only the weight is Flipcash's.
                style = LocalTextStyle.current.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        navigationIcon = navigationIcon,
        actions = actions,
        titleHorizontalAlignment = Alignment.Start,
        windowInsets = WindowInsets.statusBars,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            scrolledContainerColor = Color.Transparent,
            navigationIconContentColor = CodeTheme.colors.textMain,
            titleContentColor = CodeTheme.colors.textMain,
            actionIconContentColor = CodeTheme.colors.textMain,
        ),
        scrollBehavior = scrollBehavior,
    )
}

/**
 * The scroll behavior of a [LargeTitleTopAppBar]: M3's exit-until-collapsed, where a scroll into
 * the content collapses the title before the content moves, and the title comes back only once the
 * content is back at rest. Attach its `nestedScrollConnection` to a parent of the scrolling content.
 *
 * [isAtRest] says where rest is. Null means the content's start, M3's own rule. A list that comes to
 * rest below its start (the chat list parks its filter chips out of view) passes its own, so the
 * title returns at the park rather than only once the hidden chips are pulled on. A release that
 * ends at rest with the title part-way opens it fully; elsewhere it snaps to the nearer state.
 *
 * [canScroll] false leaves every scroll to the content, as M3's own `canScroll` does: pass it when
 * the bar can be swapped out (select mode) while the connection stays on the content.
 */
@Composable
fun rememberLargeTitleScrollBehavior(
    isAtRest: (() -> Boolean)? = null,
    canScroll: () -> Boolean = { true },
    state: TopAppBarState = rememberTopAppBarState(),
): TopAppBarScrollBehavior {
    val atRest = rememberUpdatedState(isAtRest)
    val enabled = rememberUpdatedState(canScroll)
    val decay = rememberSplineBasedDecay<Float>()
    return remember(state, decay) {
        LargeTitleScrollBehavior(
            state = state,
            snapAnimationSpec = LargeTitleSnapSpec,
            flingAnimationSpec = decay,
            isAtRest = { atRest.value?.invoke() },
            canScroll = { enabled.value() },
        )
    }
}

/**
 * The tokens' `snap` spring (0.4 s, no bounce): damping 1, stiffness (2π / 0.4)² ≈ 247. The title
 * settles on it when a release leaves it part-way.
 */
internal val LargeTitleSnapSpec: AnimationSpec<Float> = spring(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = 247f,
)

/**
 * See [rememberLargeTitleScrollBehavior]. [isAtRest] returns null when the caller gave no rule of
 * its own, which leaves expanding to what the content can't scroll (M3's rule).
 */
@Stable
internal class LargeTitleScrollBehavior(
    override val state: TopAppBarState,
    override val snapAnimationSpec: AnimationSpec<Float>?,
    override val flingAnimationSpec: DecayAnimationSpec<Float>?,
    private val isAtRest: () -> Boolean?,
    private val canScroll: () -> Boolean = { true },
) : TopAppBarScrollBehavior {

    override val isPinned: Boolean = false

    /**
     * Until the bar has been laid out there is no limit, and nothing to collapse. The limit outlives
     * the bar, so a bar swapped out is gated by [canScroll] instead.
     */
    private val isActive: Boolean
        get() = canScroll() && state.heightOffsetLimit != -Float.MAX_VALUE && state.heightOffsetLimit < 0f

    override val nestedScrollConnection: NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (!isActive) return Offset.Zero
            val dy = available.y
            // Into the content: the title collapses first. Back toward rest: it opens first only
            // once the content is at its own rest, which a caller with a rule decides here.
            val collapsing = dy < 0f
            val opening = dy > 0f && isAtRest() == true
            if (!collapsing && !opening) return Offset.Zero
            return Offset(0f, offsetBy(dy))
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (!isActive) return Offset.Zero
            state.contentOffset += consumed.y
            // The content ran out of room toward its start, so it is at rest by M3's rule.
            if (available.y > 0f) return Offset(0f, offsetBy(available.y))
            return Offset.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (isActive) settle()
            return Velocity.Zero
        }
    }

    /** Moves the title by [dy] within its range and returns how much of [dy] that took. */
    private fun offsetBy(dy: Float): Float {
        val before = state.heightOffset
        state.heightOffset = before + dy
        return state.heightOffset - before
    }

    /** The target a release settles on, or null when the title already sits at one. */
    internal fun settleTarget(): Float? {
        val fraction = state.collapsedFraction
        val atRest = isAtRest() == true
        val target = when {
            atRest -> 0f
            fraction == 0f || fraction == 1f -> return null
            fraction < 0.5f -> 0f
            else -> state.heightOffsetLimit
        }
        return target.takeUnless { abs(it - state.heightOffset) < 0.5f }
    }

    private suspend fun settle() {
        val target = settleTarget() ?: return
        val spec = snapAnimationSpec
        if (spec == null) {
            state.heightOffset = target
            return
        }
        AnimationState(initialValue = state.heightOffset).animateTo(target, spec) {
            state.heightOffset = value
        }
    }
}
