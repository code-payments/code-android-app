package com.flipcash.app.messenger.internal.screens.components

import android.content.res.Configuration
import android.os.Build
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.flipcash.app.messenger.internal.ChatViewModel.Event
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.core.R as CoreR
import com.flipcash.shared.chat.ui.ChatAnimations
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import com.getcode.theme.CodeTheme
import com.getcode.theme.accentRoles
import com.getcode.ui.components.FlipcashIcon
import com.getcode.util.resources.icons.CentralIcon
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class MoneyMenuAction(val label: Int, val icon: CentralIcon, val tag: String, val event: Event) {
    Request(CoreR.string.action_request, CentralIcon.arrowDownLeft, "money_menu_request", Event.NavigateToRequestMoney),
    Send(CoreR.string.action_send, CentralIcon.arrowUpRight, "money_menu_send", Event.OnMoneyMenuSend),
}

// Keep the opacity transition even when the system animator duration scale is zero.
private object MenuFadeDuration : MotionDurationScale {
    override val scaleFactor = 1f
}

@Composable
internal fun MoneyMenuOverlay(
    anchor: Rect,
    cashSymbol: String,
    isOpen: Boolean,
    dropInPlace: Boolean,
    keyboardUp: Boolean,
    canSend: Boolean,
    onDismiss: () -> Unit,
    onReopen: () -> Unit,
    onClosed: () -> Unit,
    onPick: (MoneyMenuAction) -> Unit,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    // As in AttachSurface, handle Back ahead of the IME so dismissing keeps the field focused.
    BackHandler(enabled = isOpen, onBack = onDismiss)
    if (isOpen && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val dispatcher = LocalActivity.current?.onBackInvokedDispatcher
        val dismiss by rememberUpdatedState(onDismiss)
        DisposableEffect(dispatcher) {
            val callback = OnBackInvokedCallback { dismiss() }
            dispatcher?.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_OVERLAY, callback)
            onDispose { dispatcher?.unregisterOnBackInvokedCallback(callback) }
        }
    }

    // A draft or a moving keyboard can take the button away mid-spring. Cancel the spring
    // and fade its last frame, without first expanding it to the full menu.
    val expansion = remember { Animatable(if (reducedMotion) 1f else 0f, visibilityThreshold = 0.001f) }
    val opacity = remember { Animatable(if (reducedMotion) 0f else 1f) }
    LaunchedEffect(isOpen, dropInPlace, reducedMotion) {
        val target = if (isOpen) 1f else 0f
        if (reducedMotion || dropInPlace) {
            withContext(MenuFadeDuration) { opacity.animateTo(target, ChatAnimations.moneyMenuDropFade) }
        } else {
            if (isOpen && opacity.value < 1f) {
                launch(MenuFadeDuration) { opacity.animateTo(1f, ChatAnimations.moneyMenuDropFade) }
            }
            expansion.animateTo(target, if (isOpen) ChatAnimations.moneyMenuEnter else ChatAnimations.moneyMenuExit)
        }
        if (!isOpen) onClosed()
    }
    val progress = { expansion.value.coerceIn(0f, 1f) }
    val fadeStart = 0.6f
    val rowsAlpha = { ((progress() - fadeStart) / (1f - fadeStart)).coerceIn(0f, 1f) }
    val scrim = CodeTheme.colors.scrim.copy(alpha = BACKDROP_DIM)
    Box(
        Modifier.fillMaxSize()
            .drawBehind { drawRect(scrim, alpha = progress() * opacity.value) }
            .then(if (isOpen) Modifier.pointerInput(onDismiss) { detectTapGestures { onDismiss() } } else Modifier)
            .clearAndSetSemantics {},
    )

    val requestFocus = remember { FocusRequester() }
    // While typing, let TalkBack enter the pane in traversal order without taking input focus.
    LaunchedEffect(isOpen) {
        if (isOpen && !keyboardUp) requestFocus.requestFocus()
    }

    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val inset = CodeTheme.dimens.inset
    val statusBars = WindowInsets.statusBars
    val accent = CodeTheme.accentRoles
    val panel = CodeTheme.colors.backgroundSecondary
    val density = LocalDensity.current
    val title = stringResource(CoreR.string.action_sendCash)
    Box(
        modifier = Modifier
            .layout { measurable, constraints ->
                val margin = inset.roundToPx()
                val top = statusBars.getTop(this) + 8.dp.roundToPx()
                val available = if (rtl) constraints.maxWidth - anchor.left else anchor.right
                val card = measurable.measure(
                    Constraints(
                        maxWidth = (available.roundToInt() - margin).coerceAtLeast(0),
                        maxHeight = (anchor.bottom.roundToInt() - top).coerceAtLeast(0),
                    )
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val origin = coordinates?.positionInRoot() ?: Offset.Zero
                    val x = if (rtl) anchor.left else anchor.right - card.width
                    card.place(
                        (x - origin.x).roundToInt(),
                        (anchor.bottom - card.height - origin.y).roundToInt(),
                    )
                }
            }
            .graphicsLayer {
                val p = progress()
                val radius = lerp(minOf(anchor.width, anchor.height) / 2f, 16.dp.toPx(), p)
                shape = RoundedCornerShape(CornerSize(radius))
                clip = true
                shadowElevation = 3.dp.toPx() * p
                alpha = opacity.value
            }
            .drawBehind { drawRect(lerp(accent.container, panel, progress())) }
            .testTag("money_menu")
            .then(if (isOpen) Modifier.semantics {
                isTraversalGroup = true
                paneTitle = title
            } else Modifier.clearAndSetSemantics {})
            // Measure once at the final width so labels keep their line breaks throughout the morph.
            .layout { measurable, constraints ->
                val content = measurable.measure(constraints)
                val p = progress()
                val width = lerp(anchor.width, content.width.toFloat(), p).roundToInt()
                val height = lerp(anchor.height, content.height.toFloat(), p).roundToInt()
                layout(width, height) {
                    content.placeRelative(width - content.width, height - content.height)
                }
            },
        contentAlignment = Alignment.BottomEnd,
    ) {
        MoneyMenuRows(
            canSend = canSend,
            requestModifier = Modifier.focusRequester(requestFocus),
            onPick = { action ->
                if (isOpen && opacity.value > 0f && rowsAlpha() >= 1f / 3f) onPick(action)
            },
            modifier = Modifier.graphicsLayer {
                // Fit both rows inside the clip from the same bottom corner, even on reversal.
                val fit = minOf(anchor.width / size.width, anchor.height / size.height, 1f)
                val scale = lerp(fit, 1f, progress())
                transformOrigin = TransformOrigin(if (rtl) 0f else 1f, 1f)
                scaleX = scale
                scaleY = scale
                alpha = rowsAlpha()
            },
        )
        // The opaque surface covers the real button throughout the morph. Reuse its centred
        // glyph at the same bounds until the rows take over, including on a reversed spring.
        Box(
            Modifier.size(with(density) { anchor.width.toDp() }, with(density) { anchor.height.toDp() })
                .graphicsLayer { alpha = (1f - progress() / 0.5f).coerceIn(0f, 1f) }
                .then(if (!isOpen && !dropInPlace) Modifier.pointerInput(onReopen) {
                    detectTapGestures { onReopen() }
                } else Modifier)
                .clearAndSetSemantics {}
                .padding(horizontal = CodeTheme.dimens.staticGrid.x3, vertical = CodeTheme.dimens.staticGrid.x2),
            contentAlignment = Alignment.Center,
        ) {
            CashSymbol(cashSymbol, accent.content, CondensedSymbolFontSize.value, condensedFraction = 1f)
        }
    }
}

@Composable
private fun MoneyMenuRows(
    canSend: Boolean,
    modifier: Modifier = Modifier,
    requestModifier: Modifier = Modifier,
    onPick: (MoneyMenuAction) -> Unit,
) {
    Column(
        modifier.width(240.dp)
            .verticalScroll(rememberScrollState())
            .padding(10.dp)
    ) {
        MoneyMenuAction.entries.forEach { action ->
            val enabled = action != MoneyMenuAction.Send || canSend
            Row(
                modifier = (if (action == MoneyMenuAction.Request) requestModifier else Modifier)
                    .testTag(action.tag)
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 60.dp)
                    .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        interactionSource = null,
                        indication = ripple(),
                    ) { if (enabled) onPick(action) }
                    .padding(start = 14.dp, end = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).background(CodeTheme.colors.fillControl, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    FlipcashIcon(action.icon, size = 20.dp, tint = CodeTheme.colors.textMain)
                }
                Spacer(Modifier.width(14.dp))
                val style = CodeTheme.typography.textMenu
                BasicText(
                    text = stringResource(action.label),
                    style = style.copy(color = CodeTheme.colors.textMain),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(minFontSize = style.fontSize * 0.8f, maxFontSize = style.fontSize),
                )
            }
        }
    }
}

@Preview(uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES)
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun MoneyMenuPreview() {
    FlipcashTheme(darkTheme = isSystemInDarkTheme()) {
        val shape = MaterialTheme.shapes.large
        val card = Modifier.shadow(3.dp, shape).background(CodeTheme.colors.backgroundSecondary)
        Column {
            MoneyMenuRows(canSend = true, modifier = card) {}
            MoneyMenuRows(canSend = false, modifier = card) {}
        }
    }
}
