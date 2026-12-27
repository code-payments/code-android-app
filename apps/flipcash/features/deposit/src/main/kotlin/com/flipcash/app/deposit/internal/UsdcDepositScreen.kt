package com.flipcash.app.deposit.internal

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.app.tokens.ui.DepositReceiptHost
import com.flipcash.core.R
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.core.bottomEdgePaddingUnderTextLink
import com.getcode.ui.core.rememberAnimationScale
import com.getcode.ui.theme.ButtonState
import com.getcode.ui.theme.CodeButton
import com.getcode.ui.theme.CodeScaffold

/**
 * The Deposit USDC route: the address to send USDC to, what the request needs, and the wait.
 *
 * Leaving the screen keeps the wait (it is armed in the session-wide `DepositWait`). A bill that
 * lands while this screen is open is shown by [DepositReceiptHost] here, and the screen pops only
 * after the bill's sheet has finished leaving, so "Put in Wallet" never dismisses and pops in one tick.
 */
@Composable
internal fun UsdcDepositScreen(purpose: DepositUsdcPurpose) {
    val navigator = LocalCodeNavigator.current
    val viewModel = hiltViewModel<UsdcDepositViewModel, UsdcDepositViewModel.Factory>(
        key = purpose.toString(),
        creationCallback = { it.create(purpose) },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close by rememberUpdatedState { navigator.pop() }

    // Looks for the deposit only while the screen is in the foreground (STARTED).
    LifecycleStartEffect(viewModel) {
        viewModel.onForegroundChanged(true)
        onStopOrDispose { viewModel.onForegroundChanged(false) }
    }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                UsdcDepositViewModel.Effect.Close -> close()
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        UsdcDepositContent(
            state = state,
            onBack = { close() },
            onCopy = viewModel::copyAddress,
            onRetry = viewModel::retryRestatement,
        )
        DepositReceiptHost(onPutInWallet = { close() })
    }
}

@Composable
internal fun UsdcDepositContent(
    state: UsdcDepositViewModel.State,
    onBack: () -> Unit,
    onCopy: () -> Unit,
    onRetry: () -> Unit = {},
) {
    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(R.string.action_depositUsdc),
                onBackIconClicked = onBack,
                titleAlignment = Alignment.CenterHorizontally,
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CodeTheme.dimens.inset)
                    // iOS: `bottomEdgePaddingUnderTextLink()`, 32 under the Subtle button's box.
                    .bottomEdgePaddingUnderTextLink(),
                verticalArrangement = Arrangement.spacedBy(BUTTON_GAP),
            ) {
                CodeButton(
                    // The label swaps to "Address Copied": say so to a screen reader too.
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    buttonState = ButtonState.Filled,
                    text = stringResource(
                        if (state.isCopied) {
                            R.string.action_depositUsdcAddressCopied
                        } else {
                            R.string.action_depositUsdcCopyAddress
                        },
                    ),
                    onClick = onCopy,
                )
                CodeButton(
                    modifier = Modifier.fillMaxWidth(),
                    buttonState = ButtonState.Subtle,
                    text = stringResource(
                        if (state.isMoney) {
                            R.string.action_depositUsdcBackToMoney
                        } else {
                            R.string.action_depositUsdcBackToRequest
                        },
                    ),
                    onClick = onBack,
                )
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(top = CodeTheme.dimens.grid.x4),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x4),
        ) {
            state.card?.let { card -> AmountCard(card) }

            Text(
                text = stringResource(R.string.label_depositUsdcInstruction),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )

            AddressCard(address = state.address, onCopy = onCopy)

            // A landed deposit that couldn't be billed replaces the waiting badge with the retry row.
            // They swap with a short fade and no movement, so there is nothing to drop for reduced motion.
            val status = when {
                state.restatementFailed -> DepositStatus.Retry
                state.isWaiting -> DepositStatus.Waiting
                else -> DepositStatus.None
            }
            AnimatedContent(
                targetState = status,
                transitionSpec = {
                    (fadeIn(tween(STATUS_FADE_MILLIS)) togetherWith fadeOut(tween(STATUS_FADE_MILLIS)))
                        .using(SizeTransform(clip = false) { _, _ -> snap() })
                },
                label = "depositStatus",
            ) { target ->
                when (target) {
                    DepositStatus.Retry -> RestatementRetry(isRetrying = state.isRetrying, onRetry = onRetry)
                    DepositStatus.Waiting -> WaitingStatus()
                    DepositStatus.None -> Unit
                }
            }
        }
    }
}

private enum class DepositStatus { None, Waiting, Retry }

/** The existing "Not Delivered. Tap to retry" row: a tap restates the landed deposit again. */
@Composable
private fun RestatementRetry(isRetrying: Boolean, onRetry: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            // While a retry runs the row is dimmed and takes no taps; it comes back if it fails.
            .alpha(if (isRetrying) RETRYING_ALPHA else 1f)
            .clickable(enabled = !isRetrying, role = Role.Button, onClick = onRetry)
            // The row is a tap target: 48dp tall at least, and announced when it replaces the wait.
            .heightIn(min = RETRY_ROW_MIN_HEIGHT)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(vertical = CodeTheme.dimens.grid.x2),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = stringResource(R.string.label_chatReceipt_notSent),
            style = CodeTheme.typography.caption.copy(fontWeight = FontWeight.Bold),
            color = CodeTheme.colors.textError,
        )
    }
}

/** The one card recipe both cards use: the kit's row surface, `surfaceVariant` in a medium corner. */
@Composable
private fun Modifier.cardSurface(): Modifier =
    this
        .fillMaxWidth()
        .clip(CodeTheme.shapes.medium)
        .background(CodeTheme.colors.surfaceVariant)

@Composable
private fun AmountCard(card: UsdcDepositViewModel.Card) {
    Column(
        modifier = Modifier
            .cardSurface()
            .padding(CodeTheme.dimens.grid.x4),
        verticalArrangement = Arrangement.spacedBy(CARD_LINE_GAP),
    ) {
        Text(
            text = card.label,
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
        )
        Text(
            text = card.amount,
            style = CodeTheme.typography.displaySmall,
            color = CodeTheme.colors.textMain,
        )
        card.includes?.let { includes ->
            Text(
                text = includes,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
        }
    }
}

@Composable
private fun AddressCard(address: String, onCopy: () -> Unit) {
    Column(
        modifier = Modifier
            .cardSurface()
            .clickable(role = Role.Button, onClick = onCopy)
            .padding(CodeTheme.dimens.grid.x4),
        verticalArrangement = Arrangement.spacedBy(CARD_LINE_GAP),
    ) {
        Text(
            text = stringResource(R.string.label_depositUsdcAddress),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
        )
        Text(
            text = address,
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textMain,
        )
    }
}

@Composable
private fun WaitingStatus() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            PendingDot()
            Text(
                text = stringResource(R.string.label_depositUsdcWaitingBadge),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
        }
        Text(
            text = stringResource(R.string.label_depositUsdcWaitingCaption),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Start,
        )
    }
}

/**
 * The waiting row's yellow dot (`CodeTheme.colors.warning`), pulsing slowly while the deposit is
 * awaited. With animations off in system settings (animator duration scale 0) it stays a static dot.
 */
@Composable
private fun PendingDot() {
    val animationScale by rememberAnimationScale()
    val alpha = if (animationScale == 0f) {
        1f
    } else {
        val pulse = rememberInfiniteTransition(label = "pendingDotPulse")
        val animated by pulse.animateFloat(
            initialValue = 1f,
            targetValue = PENDING_DOT_MIN_ALPHA,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = PENDING_DOT_PULSE_MILLIS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "pendingDotAlpha",
        )
        animated
    }
    Box(
        Modifier
            .size(CodeTheme.dimens.grid.x2)
            .graphicsLayer { this.alpha = alpha }
            .clip(CircleShape)
            .background(CodeTheme.colors.warning),
    )
}

private const val PENDING_DOT_PULSE_MILLIS = 1400
private const val PENDING_DOT_MIN_ALPHA = 0.3f
private const val RETRYING_ALPHA = 0.5f
private const val STATUS_FADE_MILLIS = 100

// The kit's 4/8 spacing steps; the theme's 5-grid has no 12 or 4.
private val BUTTON_GAP = 12.dp
private val CARD_LINE_GAP = 4.dp
private val RETRY_ROW_MIN_HEIGHT = 48.dp

private const val SAMPLE_ADDRESS = "9xQeWvG816bUx9EPjHmaT23yvVM2ZWbrrpZb9PusVFin"

private fun previewState(
    card: UsdcDepositViewModel.Card? = null,
    isCopied: Boolean = false,
    isWaiting: Boolean = false,
    restatementFailed: Boolean = false,
    isMoney: Boolean = false,
) = UsdcDepositViewModel.State(
    address = SAMPLE_ADDRESS,
    card = card,
    isCopied = isCopied,
    isWaiting = isWaiting,
    restatementFailed = restatementFailed,
    isMoney = isMoney,
)

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_RestatementFailed() {
    UsdcDepositContent(
        state = previewState(
            card = UsdcDepositViewModel.Card("Needed to pay this request", "$10.00 USDC", null),
            isCopied = true,
            restatementFailed = true,
        ),
        onBack = {},
        onCopy = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Exact() {
    UsdcDepositContent(
        state = previewState(
            card = UsdcDepositViewModel.Card("Needed to pay this request", "$10.00 USDC", null),
        ),
        onBack = {},
        onCopy = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Buffered() {
    UsdcDepositContent(
        state = previewState(
            card = UsdcDepositViewModel.Card(
                label = "Suggested deposit",
                amount = "$7.26 USDC",
                includes = "Includes C$0.04 for conversion fees and C$0.10 for potential price changes",
            ),
            isCopied = true,
        ),
        onBack = {},
        onCopy = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_NoRate() {
    UsdcDepositContent(
        state = previewState(),
        onBack = {},
        onCopy = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Money() {
    UsdcDepositContent(
        state = previewState(isMoney = true),
        onBack = {},
        onCopy = {},
    )
}

// The app is dark only (MODE_NIGHT_YES) and the theme has no light scheme, so these render dark.
@Preview(fontScale = 2f)
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Buffered_LargestFont() {
    UsdcDepositContent(
        state = previewState(
            card = UsdcDepositViewModel.Card(
                label = "Suggested deposit",
                amount = "$7.26 USDC",
                includes = "Includes C$0.04 for conversion fees and C$0.10 for potential price changes",
            ),
            isCopied = true,
            isWaiting = true,
        ),
        onBack = {},
        onCopy = {},
    )
}

@Preview(fontScale = 2f)
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_RestatementFailed_LargestFont() {
    UsdcDepositContent(
        state = previewState(
            card = UsdcDepositViewModel.Card("Needed to pay this request", "$10.00 USDC", null),
            isCopied = true,
            restatementFailed = true,
        ),
        onBack = {},
        onCopy = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Waiting() {
    UsdcDepositContent(
        state = previewState(
            card = UsdcDepositViewModel.Card("Needed to pay this request", "$10.00 USDC", null),
            isCopied = true,
            isWaiting = true,
        ),
        onBack = {},
        onCopy = {},
    )
}
