package com.flipcash.app.messenger.internal.screens.components

import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import com.getcode.ui.components.chat.ChatInputDefaults
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.services.models.chat.ChatType
import com.flipcash.features.messenger.R
import com.getcode.theme.CodeTheme
import com.getcode.theme.rememberDynamicAccent
import com.getcode.ui.core.addIf
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur

/**
 * The currency symbol's size once the button has condensed to the symbol alone. The profile's Send
 * Cash shortcut draws its symbol at this size too, so the two read as the same control.
 */
internal val CondensedSymbolFontSize = 22.sp

/** The composer's Send Cash button. */
internal const val SendCashButtonTag = "chat_send_cash_button"

@Composable
internal fun RowScope.SendCashButton(
    state: ChatViewModel.State,
    hazeState: HazeState,
    hazeMaterial: HazeBlurStyle,
    onClick: () -> Unit,
) {
    // Beside a composer the button is always the condensed (dark, symbol-only) "$". It used to expand
    // to a white "Send $" whenever the composer was empty, which flashed as text came and went.
    val canType = state.typingConstraints.enabled

    // ...except where there is no composer to sit beside (a contact DM before its first payment),
    // when this button is the entire bar and stays the white "Send $" call to action.
    // A group is condensed too: the group is not one counterparty to "Send $" to.
    val isGroupChat = state.chatType == ChatType.GROUP
    val isTyping = canType || isGroupChat
    // Group Money's group composer (frames 1-06, 1-08, node 13729:670) fills the condensed "$" with
    // the device's wallpaper accent (the theme's blue below API 31) and drops the rim: it is the group's one money action.
    val (accent, onAccent) = rememberDynamicAccent(
        fallbackAccent = CodeTheme.colors.badgeFocus,
        fallbackOnAccent = CodeTheme.colors.onAction,
    )
    val blue = isTyping && isGroupChat && LocalNavBarShell.current == NavBarShell.GroupMoney

    // Colors ease slowly and independently of the width/label so the fill change reads as one calm
    // transition instead of snapping with the resize — but NOT on the first settle. A tip chat opens
    // before its kind is known, briefly reading as a non-tip chat (white); easing that initial commit
    // would fade white→transparent in view. Snap until the kind resolves and the button commits its
    // first appearance, then ease subsequent typing toggles.
    val kindResolved = state.chatType != ChatType.UNKNOWN
    var hasSettled by remember { mutableStateOf(false) }
    LaunchedEffect(kindResolved) { if (kindResolved) hasSettled = true }
    val colorSpec: AnimationSpec<Color> =
        if (hasSettled) tween(durationMillis = 350) else snap()
    val backgroundColor by animateColorAsState(
        targetValue = when {
            blue -> accent
            isTyping -> ChatInputDefaults.ContainerColor
            else -> Color.White
        },
        animationSpec = colorSpec,
        label = "send button background",
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            blue -> onAccent
            isTyping -> CodeTheme.colors.textMain
            else -> Color.Black
        },
        animationSpec = colorSpec,
        label = "send button content",
    )
    val borderColor by animateColorAsState(
        targetValue = if (isTyping) Color.White.copy(alpha = 0.1f) else Color.Transparent,
        animationSpec = colorSpec,
        label = "send button border",
    )

    // One spring drives the pill's width; the input's weight(1f) fills whatever the pill gives
    // up, so the whole row resizes as a single coordinated motion.
    val widthSpec = spring<IntSize>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMediumLow,
    )

    // The symbol grows from textMedium to textLarge as the button condenses. Animating the
    // fontUnit (rather than swapping styles) lets it ease alongside the width spring so the
    // resize and the type scale read as one motion. Sizes come from the theme so they track
    // any typography change.
    val expandedSymbolSize = CodeTheme.typography.textMedium.fontSize.value
    val symbolFontSize by animateFloatAsState(
        targetValue = if (isTyping) {
            CondensedSymbolFontSize.value
        } else {
            expandedSymbolSize
        },
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "send button symbol size",
    )

    val shape = if (canType) CircleShape else CodeTheme.shapes.small

    Row(
        modifier = Modifier
            .addIf(!canType) { Modifier.weight(1f) }
            .testTag(SendCashButtonTag)
            // Match the chat input's single-line height (~54dp; driven by its trailing send-icon
            // stack). Equal min width keeps the collapsed "$" state a square with even padding
            // instead of a short rectangle; the expanded "Send $" content grows past it.
            .defaultMinSize(minWidth = ChatInputDefaults.OutsideSize, minHeight = ChatInputDefaults.OutsideSize)
            .clip(shape)
            // Haze sits under the fill — hidden while the background is opaque white, revealed
            // naturally as the background eases to transparent when typing begins.
            .hazeBlur(HazeInput.Sources(hazeState), hazeMaterial)
            .background(backgroundColor, shape)
            .then(if (isTyping && !blue) Modifier.border(CodeTheme.dimens.border, ChatInputDefaults.RimBrush, shape) else Modifier)
            .clickable(onClick = onClick)
            .padding(
                horizontal = CodeTheme.dimens.staticGrid.x3,
                vertical = CodeTheme.dimens.staticGrid.x2,
            ),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // "action_sendCashViaSymbol" is "Send %1$s" — literally "Send " + the currency symbol.
        // Keep the symbol mounted at all times and only collapse the "Send " prefix, so the
        // symbol never crossfades against a wider label (which garbled into "$nd $").
        val fullText = stringResource(R.string.action_sendCashViaSymbol, state.cashSymbol)
        val prefix = remember(fullText, state.cashSymbol) {
            fullText.removeSuffix(state.cashSymbol)
        }

        AnimatedVisibility(
            visible = !isTyping,
            enter = fadeIn() + expandHorizontally(widthSpec, expandFrom = Alignment.Start),
            exit = fadeOut() + shrinkHorizontally(widthSpec, shrinkTowards = Alignment.Start),
        ) {
            Text(
                text = prefix,
                color = contentColor,
                style = CodeTheme.typography.textMedium,
                maxLines = 1,
                softWrap = false,
            )
        }
        // Condensed, the symbol is alone in a circle, where centring its line box leaves the glyph
        // low: "$" hangs below the baseline. Shift it by the gap between the box's centre and the
        // glyph's, eased in with the font size so the expanded "Send $" keeps one baseline.
        val condensedFraction = ((symbolFontSize - expandedSymbolSize) / (CondensedSymbolFontSize.value - expandedSymbolSize))
            .coerceIn(0f, 1f)
        var inkOffset by remember { mutableFloatStateOf(0f) }
        val fontFamilyResolver = LocalFontFamilyResolver.current
        Text(
            modifier = Modifier.graphicsLayer { translationY = inkOffset * condensedFraction },
            text = state.cashSymbol,
            color = contentColor,
            // Base style stays textMedium; the animated fontSize carries it up to textLarge in
            // the condensed state so the symbol matches the "Send " prefix when expanded.
            style = CodeTheme.typography.textMedium.copy(
                fontSize = symbolFontSize.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            ),
            maxLines = 1,
            softWrap = false,
            onTextLayout = { layout ->
                inkOffset = layout.glyphCenterOffset(fontFamilyResolver)
            },
        )
    }
}

/**
 * How far to move this one-line text so its drawn glyphs, rather than its line box, sit at the
 * box's vertical centre. Text layout only reports line metrics, so the ink bounds come from the
 * resolved typeface.
 */
private fun TextLayoutResult.glyphCenterOffset(fontFamilyResolver: FontFamily.Resolver): Float {
    val text = layoutInput.text.text
    if (text.isEmpty()) return 0f
    val style = layoutInput.style
    val typeface = fontFamilyResolver.resolve(
        fontFamily = style.fontFamily,
        fontWeight = style.fontWeight ?: FontWeight.Normal,
        fontStyle = style.fontStyle ?: FontStyle.Normal,
        fontSynthesis = style.fontSynthesis ?: FontSynthesis.All,
    ).value as? Typeface ?: return 0f
    val paint = Paint().apply {
        this.typeface = typeface
        textSize = with(layoutInput.density) { style.fontSize.toPx() }
    }
    val ink = Rect().also { paint.getTextBounds(text, 0, text.length, it) }
    if (ink.isEmpty) return 0f
    // getTextBounds is relative to the baseline.
    val inkCenter = firstBaseline + (ink.top + ink.bottom) / 2f
    return size.height / 2f - inkCenter
}

