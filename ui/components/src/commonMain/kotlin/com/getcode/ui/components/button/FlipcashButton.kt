package com.getcode.ui.components.button

import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonShapes
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.util.resources.icons.CentralIcon

/**
 * The house button styles, iOS's `.filled`, `.subtle`, `.textLink`, `.filled05` and `.icon`, plus
 * the tray's destructive capsule and the Bleed page's outline pill.
 */
@Immutable
sealed interface FlipcashButtonStyle {
    /** The screen's next step: an `action` capsule with a `textAction` label. One per screen. */
    data object Filled : FlipcashButtonStyle

    /** A secondary action: an `actionSecondary` capsule with a `textMain` label. */
    data object Subtle : FlipcashButtonStyle

    /** A help or escape link: no fill, `textMain` at 60%, in a 48 dp tap box. */
    data object TextLink : FlipcashButtonStyle

    /** An action that reads as one more card: `action` at 5% with a `textMain` label. */
    data object Filled05 : FlipcashButtonStyle

    /** A leading Central [icon] beside the label in an `actionSecondary` capsule that hugs both. */
    data class Icon(val icon: CentralIcon) : FlipcashButtonStyle

    /**
     * An action that can't be undone, in the primary's place: a `bannerError` capsule with the
     * dark scheme's `textMain` label, white in both appearances (iOS's `TrayButtonStyle` for the
     * destructive role).
     */
    data object Destructive : FlipcashButtonStyle

    /**
     * A quiet action over imagery or a coloured page: no fill, and a 1.5 dp capsule stroke in the
     * label's colour, `textSecondary` unless the caller passes its own (iOS's
     * `PublicGroupOutlineButtonStyle`).
     */
    data object Outline : FlipcashButtonStyle
}

/**
 * A capsule's size: [Regular] is 56 dp and [Compact] 40 dp, both labelled in `textMedium`; [Pill] is
 * iOS's `JoinRequestCapsuleStyle`, a 32 dp capsule labelled in `textSmall` for an action inline in a
 * list row. Text links and icon buttons ignore it.
 */
enum class FlipcashButtonSize { Regular, Compact, Pill }

/**
 * A house button with a one-line [text] label that shrinks to 80% before it ellipsizes. While
 * [isLoading] it shows a spinner and while [isSuccess] a check, and in both it never calls
 * [onClick], whatever [enabled] says. It is as wide as its label; pass `Modifier.fillMaxWidth()`
 * for a full-width button.
 *
 * [containerColor] and [contentColor], when specified, replace the style's fill (enabled and
 * disabled) and enabled label colour, for a button on a surface the theme's slots don't describe,
 * such as a page coloured from an image (`BleedPalette`). Leave them unspecified everywhere else.
 */
@Composable
fun FlipcashButton(
    text: String,
    modifier: Modifier = Modifier,
    style: FlipcashButtonStyle = FlipcashButtonStyle.Filled,
    size: FlipcashButtonSize = FlipcashButtonSize.Regular,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    FlipcashButtonCore(
        onClick = onClick,
        modifier = modifier,
        style = style,
        size = size,
        enabled = enabled,
        isLoading = isLoading,
        isSuccess = isSuccess,
        containerColor = containerColor,
        contentColor = contentColor,
    ) {
        ButtonLabel(text)
    }
}

/** [FlipcashButton] with a styled [text] label and its [inlineContent]. */
@Composable
fun FlipcashButton(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    inlineContent: Map<String, InlineTextContent> = emptyMap(),
    style: FlipcashButtonStyle = FlipcashButtonStyle.Filled,
    size: FlipcashButtonSize = FlipcashButtonSize.Regular,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    onClick: () -> Unit,
) {
    FlipcashButtonCore(
        onClick = onClick,
        modifier = modifier,
        style = style,
        size = size,
        enabled = enabled,
        isLoading = isLoading,
        isSuccess = isSuccess,
        containerColor = containerColor,
        contentColor = contentColor,
    ) {
        ButtonLabel(text, inlineContent)
    }
}

/**
 * [FlipcashButton] with its own [content], drawn in the label's colour and text style. The content
 * sizes itself: it gets no one-line shrink.
 */
@Composable
fun FlipcashButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: FlipcashButtonStyle = FlipcashButtonStyle.Filled,
    size: FlipcashButtonSize = FlipcashButtonSize.Regular,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    isSuccess: Boolean = false,
    containerColor: Color = Color.Unspecified,
    contentColor: Color = Color.Unspecified,
    content: @Composable RowScope.() -> Unit,
) {
    FlipcashButtonCore(
        onClick = onClick,
        modifier = modifier,
        style = style,
        size = size,
        enabled = enabled,
        isLoading = isLoading,
        isSuccess = isSuccess,
        containerColor = containerColor,
        contentColor = contentColor,
        content = content,
    )
}

/** The colours and label style each [FlipcashButtonStyle] draws with. */
object FlipcashButtonDefaults {

    /** The label's text style for every style at the regular and compact sizes. */
    val labelStyle: TextStyle
        @Composable get() = CodeTheme.typography.textMedium

    /** The label's text style at [size]: `textSmall` on a pill, [labelStyle] otherwise. */
    @Composable
    fun labelStyle(size: FlipcashButtonSize): TextStyle = when (size) {
        FlipcashButtonSize.Regular,
        FlipcashButtonSize.Compact,
        -> labelStyle
        FlipcashButtonSize.Pill -> CodeTheme.typography.textSmall
    }

    /** The container and label colours of [style], enabled and disabled, from the theme's slots. */
    @Composable
    fun colors(style: FlipcashButtonStyle): ButtonColors {
        val colors = CodeTheme.colors
        val disabledLabel = colors.textMain.copy(alpha = DISABLED_LABEL_ALPHA)
        return when (style) {
            FlipcashButtonStyle.Filled -> ButtonDefaults.buttonColors(
                containerColor = colors.action,
                contentColor = colors.textAction,
                disabledContainerColor = colors.action.copy(alpha = DISABLED_FILL_ALPHA),
                disabledContentColor = disabledLabel,
            )

            FlipcashButtonStyle.Destructive -> ButtonDefaults.buttonColors(
                containerColor = colors.bannerError,
                // Black on the red reads weakly in light; the label stays white, as iOS draws it.
                contentColor = LocalDarkColorScheme.current.textMain,
                disabledContainerColor = colors.bannerError.copy(alpha = DISABLED_FILL_ALPHA),
                disabledContentColor = disabledLabel,
            )

            FlipcashButtonStyle.Filled05 -> {
                val fill = colors.action.copy(alpha = FILLED05_ALPHA)
                ButtonDefaults.buttonColors(
                    containerColor = fill,
                    contentColor = colors.textMain,
                    disabledContainerColor = fill,
                    disabledContentColor = disabledLabel,
                )
            }

            FlipcashButtonStyle.Subtle,
            is FlipcashButtonStyle.Icon,
            -> ButtonDefaults.filledTonalButtonColors(
                containerColor = colors.actionSecondary,
                contentColor = colors.textMain,
                disabledContainerColor = colors.actionSecondary,
                disabledContentColor = disabledLabel,
            )

            FlipcashButtonStyle.Outline -> ButtonDefaults.outlinedButtonColors(
                containerColor = Color.Transparent,
                contentColor = colors.textSecondary,
                disabledContainerColor = Color.Transparent,
                disabledContentColor = disabledLabel,
            )

            FlipcashButtonStyle.TextLink -> ButtonDefaults.textButtonColors(
                containerColor = Color.Transparent,
                contentColor = colors.textMain.copy(alpha = TEXT_LINK_ALPHA),
                disabledContainerColor = Color.Transparent,
                disabledContentColor = colors.textMain.copy(alpha = TEXT_LINK_DISABLED_ALPHA),
            )
        }
    }

    // iOS's opacities: FilledButtonStyle, SubtleButtonStyle and TextLinkButtonStyle.
    private const val DISABLED_FILL_ALPHA = 0.1f
    private const val DISABLED_LABEL_ALPHA = 0.2f
    private const val FILLED05_ALPHA = 0.05f
    private const val TEXT_LINK_ALPHA = 0.6f
    private const val TEXT_LINK_DISABLED_ALPHA = 0.3f
}

private enum class ButtonPhase { Idle, Loading, Success }

/**
 * Every [FlipcashButton] draws through here, and here alone decides whether a tap reaches
 * [onClick]: never while [isLoading] or [isSuccess]. [contentColor], when specified, replaces the
 * style's enabled label colour: a destructive dialog action's error label, the deprecated
 * `CodeButton`'s `textColor`, and a label on a Bleed page. [containerColor] replaces its fill.
 */
@Composable
internal fun FlipcashButtonCore(
    onClick: () -> Unit,
    modifier: Modifier,
    style: FlipcashButtonStyle,
    size: FlipcashButtonSize,
    enabled: Boolean,
    isLoading: Boolean,
    isSuccess: Boolean,
    contentColor: Color = Color.Unspecified,
    containerColor: Color = Color.Unspecified,
    content: @Composable RowScope.() -> Unit,
) {
    // The click gate. Disabling the M3 button stops taps, drops the ripple and reports the button
    // disabled to TalkBack; the guarded callback also stops a click action invoked on the node.
    val acceptsClicks = enabled && !isLoading && !isSuccess
    val currentAcceptsClicks by rememberUpdatedState(acceptsClicks)
    val currentOnClick by rememberUpdatedState(onClick)
    val gatedOnClick = remember { { if (currentAcceptsClicks) currentOnClick() } }
    val phase = when {
        isLoading -> ButtonPhase.Loading
        isSuccess -> ButtonPhase.Success
        else -> ButtonPhase.Idle
    }
    val styleColors = FlipcashButtonDefaults.colors(style)
    val colors = styleColors
        .let { if (contentColor.isSpecified) it.copy(contentColor = contentColor) else it }
        .let {
            if (containerColor.isSpecified) it.copy(containerColor = containerColor, disabledContainerColor = containerColor) else it
        }
    val body: @Composable RowScope.() -> Unit = {
        val labelStyle = FlipcashButtonDefaults.labelStyle(size)
        CompositionLocalProvider(LocalButtonLabelStyle provides labelStyle) {
            ProvideTextStyle(labelStyle) {
                PhasedContent(phase, style, content)
            }
        }
    }
    val capsulePadding = if (size == FlipcashButtonSize.Pill) PillPadding else CapsulePadding
    when (style) {
        FlipcashButtonStyle.Filled,
        FlipcashButtonStyle.Filled05,
        FlipcashButtonStyle.Destructive,
        -> Button(
            onClick = gatedOnClick,
            modifier = modifier.height(size.height),
            enabled = acceptsClicks,
            shapes = pressShapes(size.height),
            colors = colors,
            elevation = null,
            contentPadding = capsulePadding,
            content = body,
        )

        FlipcashButtonStyle.Subtle -> FilledTonalButton(
            onClick = gatedOnClick,
            modifier = modifier.height(size.height),
            enabled = acceptsClicks,
            shapes = pressShapes(size.height),
            colors = colors,
            elevation = null,
            contentPadding = capsulePadding,
            content = body,
        )

        is FlipcashButtonStyle.Icon -> FilledTonalButton(
            onClick = gatedOnClick,
            modifier = modifier,
            enabled = acceptsClicks,
            // Sized by its content: M3's default button height picks the pressed shape.
            shapes = pressShapes(ButtonDefaults.MinHeight),
            colors = colors,
            elevation = null,
            contentPadding = IconPadding,
            content = body,
        )

        FlipcashButtonStyle.Outline -> OutlinedButton(
            onClick = gatedOnClick,
            // A minimum, as iOS's outline pill: it grows with a large font scale's label.
            modifier = modifier.heightIn(min = size.height),
            enabled = acceptsClicks,
            shapes = pressShapes(size.height),
            colors = colors,
            border = BorderStroke(
                width = OutlineWidth,
                color = if (acceptsClicks || phase != ButtonPhase.Idle) colors.contentColor else colors.disabledContentColor,
            ),
            contentPadding = capsulePadding,
            content = body,
        )

        FlipcashButtonStyle.TextLink -> TextButton(
            onClick = gatedOnClick,
            modifier = modifier.height(ButtonMetrics.TextLinkHeight),
            enabled = acceptsClicks,
            shapes = pressShapes(ButtonMetrics.TextLinkHeight),
            colors = colors,
            contentPadding = CapsulePadding,
            content = body,
        )
    }
}

/**
 * The label, with the spinner and the check faded over it. The label stays laid out (invisible)
 * while either shows, so the button keeps its width.
 */
@Composable
private fun PhasedContent(
    phase: ButtonPhase,
    style: FlipcashButtonStyle,
    content: @Composable RowScope.() -> Unit,
) {
    val transition = updateTransition(phase, label = "FlipcashButton phase")
    val labelAlpha by transition.animateFloat(transitionSpec = { PhaseFade }, label = "label") {
        if (it == ButtonPhase.Idle) 1f else 0f
    }
    val spinnerAlpha by transition.animateFloat(transitionSpec = { PhaseFade }, label = "spinner") {
        if (it == ButtonPhase.Loading) 1f else 0f
    }
    val checkAlpha by transition.animateFloat(transitionSpec = { PhaseFade }, label = "check") {
        if (it == ButtonPhase.Success) 1f else 0f
    }
    Box(contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier.graphicsLayer { alpha = labelAlpha },
            horizontalArrangement = Arrangement.spacedBy(IconSpacing, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (style is FlipcashButtonStyle.Icon) {
                FlipcashIcon(style.icon, size = IconSize)
            }
            content()
        }
        if (transition.currentState == ButtonPhase.Loading || transition.targetState == ButtonPhase.Loading) {
            CodeCircularProgressIndicator(
                modifier = Modifier
                    .size(StateGlyphSize)
                    .graphicsLayer { alpha = spinnerAlpha },
                color = CodeTheme.colors.textSecondary,
                strokeWidth = CodeTheme.dimens.thickBorder,
            )
        }
        if (transition.currentState == ButtonPhase.Success || transition.targetState == ButtonPhase.Success) {
            // textMain, not the label colour: the button draws disabled while it succeeds.
            FlipcashIcon(
                icon = CentralIcon.checkmark1,
                modifier = Modifier.graphicsLayer { alpha = checkAlpha },
                size = StateGlyphSize,
                tint = CodeTheme.colors.textMain,
            )
        }
    }
}

/** A one-line label that shrinks to 80% before it ellipsizes. */
@Composable
internal fun ButtonLabel(text: String) {
    val style = LocalButtonLabelStyle.current ?: FlipcashButtonDefaults.labelStyle
    Text(
        text = text,
        style = style,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        autoSize = labelAutoSize(style),
    )
}

/** A one-line styled label that shrinks to 80% before it ellipsizes. */
@Composable
internal fun ButtonLabel(text: AnnotatedString, inlineContent: Map<String, InlineTextContent>) {
    val style = LocalButtonLabelStyle.current ?: FlipcashButtonDefaults.labelStyle
    Text(
        text = text,
        style = style,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        inlineContent = inlineContent,
        autoSize = labelAutoSize(style),
    )
}

private fun labelAutoSize(style: TextStyle): TextAutoSize = TextAutoSize.StepBased(
    minFontSize = style.fontSize * ButtonMetrics.MinimumScaleFactor,
    maxFontSize = style.fontSize,
    stepSize = 0.5.sp,
)

/**
 * M3 Expressive's press morph: a capsule at rest that squares toward the pressed corner M3 sets for
 * a button of [height], on the motion scheme's fast spatial spring, and springs back on release.
 */
@Composable
private fun pressShapes(height: Dp): ButtonShapes = ButtonDefaults.shapesFor(height)

private val FlipcashButtonSize.height
    get() = when (this) {
        FlipcashButtonSize.Regular -> ButtonMetrics.Height
        FlipcashButtonSize.Compact -> ButtonMetrics.CompactHeight
        FlipcashButtonSize.Pill -> ButtonMetrics.PillHeight
    }

/** The label style [ButtonLabel] draws in, provided by [FlipcashButtonCore] for the button's size. */
private val LocalButtonLabelStyle = staticCompositionLocalOf<TextStyle?> { null }

private val CapsulePadding = PaddingValues(horizontal = ButtonMetrics.HorizontalInset)
private val PillPadding = PaddingValues(horizontal = ButtonMetrics.PillInset)

// iOS's PublicGroupOutlineButtonStyle stroke.
private val OutlineWidth = 1.5.dp

// iOS's IconButtonStyle: an 18pt glyph 10pt from the label, padded 12 by 10.
private val IconPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
private val IconSize = 18.dp
private val IconSpacing = 10.dp

/**
 * The label, spinner and check cross-fade: an ease-out, the motion lens's curve for a fade, inside
 * its 0.17 to 0.45 s range. iOS's `ButtonStateLabel` swaps them under the caller's animation.
 */
private val PhaseFade = tween<Float>(durationMillis = 200, easing = EaseOut)

/** The spinner's and the check's size. */
private val StateGlyphSize = 20.dp

@Preview
@Composable
private fun FlipcashButtonPreview() {
    DesignSystem {
        Column(
            modifier = Modifier.padding(ButtonMetrics.HorizontalInset),
            verticalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap),
        ) {
            FlipcashButton("Next", Modifier.fillMaxWidth()) {}
            FlipcashButton("Next", Modifier.fillMaxWidth(), isLoading = true) {}
            FlipcashButton("Next", Modifier.fillMaxWidth(), isSuccess = true) {}
            FlipcashButton("Next", Modifier.fillMaxWidth(), enabled = false) {}
            FlipcashButton("Cancel", Modifier.fillMaxWidth(), style = FlipcashButtonStyle.Subtle) {}
            FlipcashButton("View Details", Modifier.fillMaxWidth(), style = FlipcashButtonStyle.Filled05) {}
            FlipcashButton("Delete", Modifier.fillMaxWidth(), style = FlipcashButtonStyle.Destructive) {}
            FlipcashButton("Accept", size = FlipcashButtonSize.Compact) {}
            FlipcashButton("Share", style = FlipcashButtonStyle.Outline, size = FlipcashButtonSize.Compact) {}
            FlipcashButton("Share", style = FlipcashButtonStyle.Icon(CentralIcon.shareOs)) {}
            FlipcashButton("Can't Find Your Access Key?", Modifier.fillMaxWidth(), style = FlipcashButtonStyle.TextLink) {}
        }
    }
}
