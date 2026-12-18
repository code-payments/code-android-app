package com.flipcash.app.messenger.internal.screens.components

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.positionInWindow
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.flipcash.app.messenger.internal.ChatViewModel.Event
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.core.R as CoreR
import com.flipcash.shared.chat.ui.ChatAnimations
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.FlipcashIcon
import com.getcode.util.resources.icons.CentralIcon
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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
    isOpen: Boolean,
    dropInPlace: Boolean,
    keyboardUp: Boolean,
    canSend: Boolean,
    onDismiss: () -> Unit,
    onClosed: () -> Unit,
    onPick: (MoneyMenuAction) -> Unit,
    reducedMotion: Boolean = rememberReducedMotion(),
) {
    BackHandler(enabled = isOpen, onBack = onDismiss)
    val progress = remember { Animatable(0f) }
    val fadeOnly = reducedMotion || dropInPlace
    LaunchedEffect(isOpen, fadeOnly) {
        val target = if (isOpen) 1f else 0f
        if (fadeOnly) {
            withContext(MenuFadeDuration) { progress.animateTo(target, ChatAnimations.moneyMenuDropFade) }
        } else {
            progress.animateTo(target, if (isOpen) ChatAnimations.moneyMenuEnter else ChatAnimations.moneyMenuExit)
        }
        if (!isOpen) onClosed()
    }

    // The scrim releases the button as soon as closing starts. Another tap then reverses
    // the same animation, cancelling onClosed before it can remove the reopened menu.
    if (isOpen) {
        Box(
            Modifier.fillMaxSize()
                .pointerInput(onDismiss) { detectTapGestures { onDismiss() } }
                .clearAndSetSemantics {}
        )
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val inset = CodeTheme.dimens.inset
    val statusBars = WindowInsets.statusBars
    val requestFocus = remember { FocusRequester() }
    // While typing, let TalkBack enter the pane in traversal order without taking input focus.
    LaunchedEffect(isOpen) {
        if (isOpen && !keyboardUp) requestFocus.requestFocus()
    }
    MoneyMenuCard(
        canSend = canSend,
        requestModifier = Modifier.focusRequester(requestFocus),
        onPick = { action ->
            if (isOpen && (reducedMotion || progress.value >= 0.6f)) onPick(action)
        },
        modifier = Modifier
            .layout { measurable, constraints ->
                val margin = inset.roundToPx()
                val top = statusBars.getTop(this) + 8.dp.roundToPx()
                val maxWidth = (constraints.maxWidth - 2 * margin).coerceAtLeast(0)
                val bottom = anchor.top.roundToInt() - 16.dp.roundToPx()
                val card = measurable.measure(
                    constraints.copy(
                        minWidth = 0, maxWidth = maxWidth,
                        minHeight = 0, maxHeight = (bottom - top).coerceAtLeast(0),
                    )
                )
                layout(constraints.maxWidth, constraints.maxHeight) {
                    val origin = coordinates?.positionInWindow() ?: Offset.Zero
                    val x = (if (rtl) anchor.left else anchor.right - card.width) - origin.x
                    val right = constraints.maxWidth - margin - card.width
                    card.place(
                        x.roundToInt().coerceIn(margin, right.coerceAtLeast(margin)),
                        (bottom - card.height).coerceAtLeast(top) - origin.y.roundToInt(),
                    )
                }
            }
            .graphicsLayer {
                val remaining = 1f - progress.value
                transformOrigin = TransformOrigin(if (rtl) 0f else 1f, 1f)
                alpha = progress.value.coerceIn(0f, 1f)
                scaleX = if (fadeOnly) 1f else 1f - remaining * if (isOpen) 0.10f else 0.06f
                scaleY = scaleX
                translationY = if (fadeOnly) 0f else remaining * (if (isOpen) 10.dp else 4.dp).toPx()
            }
            .then(if (isOpen) Modifier else Modifier.clearAndSetSemantics {}),
    )
}

@Composable
private fun MoneyMenuCard(
    canSend: Boolean,
    modifier: Modifier = Modifier,
    requestModifier: Modifier = Modifier,
    onPick: (MoneyMenuAction) -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val title = stringResource(CoreR.string.action_sendCash)
    Column(
        modifier.width(240.dp)
            .shadow(3.dp, shape, clip = false)
            .clip(shape)
            .background(CodeTheme.colors.backgroundSecondary)
            .testTag("money_menu")
            .semantics {
                isTraversalGroup = true
                paneTitle = title
            }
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
        Column {
            MoneyMenuCard(canSend = true) {}
            MoneyMenuCard(canSend = false) {}
        }
    }
}
