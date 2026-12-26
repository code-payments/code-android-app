package com.flipcash.app.withdrawal.v2

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.flipcash.features.withdrawal.R as WithdrawalR
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.SlideToConfirm
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.theme.CodeScaffold

/**
 * 3.1 to 3.6, "Review Withdrawal", up to the swipe. Stateless: [state] in, taps out.
 *
 * The swipe is keyed on [ReviewState.generation], so a drag in flight when a quote refresh starts is
 * dropped with its composition and a fresh gesture from rest is needed. [onConfirm] carries that
 * generation back to the model, which refuses a stale or disarmed one.
 */
@Composable
internal fun WithdrawReviewContent(
    state: ReviewState,
    onConfirm: (generation: Int) -> Unit,
    onAccept: () -> Unit,
    onShowBreakdown: () -> Unit,
    onShowFeesInfo: () -> Unit,
    onBack: () -> Unit,
    submit: SubmitState = SubmitState(),
    onLeave: () -> Unit = onBack,
    backEnabled: Boolean = true,
) {
    // 4.1: the card dims in place and back does nothing until the swipe resolves or 4.2 opens (F2).
    val submitting = submit.showsSubmitting
    val swiping = submit.phase != SubmitPhase.Idle
    val swipeKey = remember { SwipeKey() }
    BackHandler(enabled = backEnabled && submit.backLocked) {}
    // Behind 4.2 the withdrawal may still land, so back ends the flow instead of opening another Review.
    BackHandler(enabled = backEnabled && submit.backLeaves, onBack = onLeave)
    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(WithdrawalR.string.withdrawV2_review_title),
                titleAlignment = Alignment.CenterHorizontally,
                onBackIconClicked = (if (submit.backLeaves) onLeave else onBack).takeUnless { submit.backLocked },
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .bottomEdgePadding()
                    .padding(horizontal = CodeTheme.dimens.inset),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (submitting) {
                    Text(
                        modifier = Modifier.testTag("withdraw-submitting"),
                        text = stringResource(WithdrawalR.string.withdrawV2_submit_submitting),
                        style = CodeTheme.typography.textSmall,
                        color = CodeTheme.colors.textSecondary,
                    )
                } else {
                    // "Swipe again" has nothing to point at while Accept New Amount is in the swipe's place.
                    val retry = submit.retryNotice && !state.showsAccept
                    if (retry || state.showsWarning) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (retry) {
                                Text(
                                    modifier = Modifier.testTag("withdraw-retry-notice"),
                                    text = stringResource(WithdrawalR.string.withdrawV2_submit_retry),
                                    style = CodeTheme.typography.textSmall,
                                    color = CodeTheme.colors.textError,
                                )
                            }
                            if (state.showsWarning) {
                                Text(
                                    text = stringResource(WithdrawalR.string.withdrawV2_review_warning),
                                    style = CodeTheme.typography.textSmall,
                                    color = CodeTheme.colors.textSecondary,
                                )
                            }
                        }
                    }
                }
                if (state.showsAccept) {
                    FlipcashButton(
                        modifier = Modifier.fillMaxWidth(),
                        text = stringResource(WithdrawalR.string.withdrawV2_review_accept),
                        enabled = !submit.holdsQuote,
                        onClick = onAccept,
                    )
                } else {
                    // A refresh that starts under a commit moves the generation, and a new key would replace the
                    // thumb mid-commit, taking the failure beat (red cross, shake) with it. The key holds until
                    // the swipe resolves; the hold that follows a refusal moves it on, to a thumb at rest.
                    key(swipeKey.keyFor(state.generation, locked = swiping)) {
                        SlideToConfirm(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = state.canSwipe && !submit.holdsQuote,
                            isLoading = submit.signal == SwipeSignal.Loading,
                            isSuccess = submit.signal == SwipeSignal.Success,
                            // Q35/Q37: the receipt's check is green here, white on every other swipe.
                            successTint = CodeTheme.colors.textSuccess,
                            isFailure = submit.signal == SwipeSignal.Failure,
                            label = stringResource(WithdrawalR.string.withdrawV2_review_swipe),
                            onConfirm = { onConfirm(state.generation) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .alpha(if (submitting) SUBMITTING_ALPHA else 1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(top = CodeTheme.dimens.grid.x3),
        ) {
            ReviewCardBody(state, enabled = !submit.holdsQuote, onShowBreakdown, onShowFeesInfo)

            QuoteStatus(state)
        }
    }
}

private const val SUBMITTING_ALPHA = 0.7f

@Composable
private fun ReviewCardBody(
    state: ReviewState,
    enabled: Boolean,
    onShowBreakdown: () -> Unit,
    onShowFeesInfo: () -> Unit,
) {
    val code = state.currency
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("withdraw-review-card")
            .background(CodeTheme.colors.backgroundRow, CodeTheme.shapes.medium)
            .border(CodeTheme.dimens.border, CodeTheme.colors.border, CodeTheme.shapes.medium)
            .padding(horizontal = CodeTheme.dimens.inset, vertical = 8.dp),
    ) {
        if (state.isMixed) {
            CardRow(
                label = stringResource(WithdrawalR.string.withdrawV2_review_amount),
                modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onShowBreakdown),
            ) {
                Text(
                    text = WithdrawReviewCopy.money(state.amountMicros, code),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                )
                Icon(
                    modifier = Modifier.padding(start = CodeTheme.dimens.grid.x2).size(12.dp),
                    painter = painterResource(WithdrawalR.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = CodeTheme.colors.textSecondary,
                )
            }
            CardRow(
                label = stringResource(WithdrawalR.string.withdrawV2_review_conversionFees),
                trailingLabel = {
                    Icon(
                        modifier = Modifier.padding(start = CodeTheme.dimens.grid.x1).size(16.dp),
                        painter = painterResource(WithdrawalR.drawable.ic_central_circle_info),
                        contentDescription = stringResource(WithdrawalR.string.withdrawV2_review_conversionFeesInfo),
                        tint = CodeTheme.colors.textSecondary,
                    )
                },
                modifier = Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onShowFeesInfo),
            ) {
                Text(
                    text = WithdrawReviewCopy.money(state.conversionFeeMicros, code),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                )
            }
        } else {
            CardRow(label = stringResource(WithdrawalR.string.withdrawV2_review_amount)) {
                Text(
                    text = WithdrawReviewCopy.money(state.amountMicros, code),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                )
            }
        }
        // The flat fee shows on every review and is not tappable.
        CardRow(label = stringResource(WithdrawalR.string.withdrawV2_review_fee)) {
            Text(
                text = WithdrawReviewCopy.money(state.flatFeeMicros, code),
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
        }
        // The receive is the card's total: its label reads in the main colour between two hairlines.
        CardDivider()
        CardRow(
            label = stringResource(
                if (state.isMixed) {
                    WithdrawalR.string.withdrawV2_review_estimatedReceive
                } else {
                    WithdrawalR.string.withdrawV2_review_receive
                },
            ),
            labelColor = CodeTheme.colors.textMain,
            labelStyle = CodeTheme.typography.textMedium,
        ) {
            // USDC, not the display currency: the planner's receive converted at the wallet's rate.
            RollingAmount(
                text = WithdrawReviewCopy.usdc(state.receiveUsdcCents),
                rollFrom = state.rollFromUsdcCents?.let(WithdrawReviewCopy::usdc),
                rollsUp = state.rollFromUsdcCents?.let { state.receiveUsdcCents >= it } ?: true,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
            Text(
                text = " USDC",
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
        }
        CardDivider()
        // The address is the card's last row, in full: a long one wraps rather than truncates.
        Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            Text(
                text = stringResource(WithdrawalR.string.withdrawV2_review_toAddress),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
            Text(
                modifier = Modifier.padding(top = 6.dp),
                text = state.address,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
        }
    }
}

@Composable
private fun CardRow(
    label: String,
    modifier: Modifier = Modifier,
    trailingLabel: @Composable () -> Unit = {},
    labelColor: Color = CodeTheme.colors.textSecondary,
    labelStyle: TextStyle = CodeTheme.typography.textSmall,
    value: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = labelStyle,
            color = labelColor,
        )
        trailingLabel()
        Spacer(Modifier.weight(1f).width(CodeTheme.dimens.grid.x2))
        value()
    }
}

/**
 * Under the card, 16dp below it: the "Updated" pill with a green check, or 3.5c's callout in its place.
 * The callout carries only the previous estimate; the card above already shows the new one.
 */
@Composable
private fun QuoteStatus(state: ReviewState) {
    val drop = state.drop
    val modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
    when {
        state.showsAccept && drop != null -> {
            Row(
                modifier = modifier
                    .testTag("withdraw-review-callout")
                    .semantics(mergeDescendants = true) {}
                    .border(CodeTheme.dimens.border, CodeTheme.colors.warning, CodeTheme.shapes.medium)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    modifier = Modifier.size(18.dp),
                    painter = painterResource(WithdrawalR.drawable.ic_central_exclamation_triangle),
                    contentDescription = null,
                    tint = CodeTheme.colors.warning,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(WithdrawalR.string.withdrawV2_review_changed_title),
                        style = CodeTheme.typography.textMedium,
                        color = CodeTheme.colors.textMain,
                    )
                    Text(
                        text = stringResource(
                            WithdrawalR.string.withdrawV2_review_changed_body,
                            WithdrawReviewCopy.usdc(drop.previousCents),
                            WithdrawReviewCopy.usdc(drop.newCents),
                            WithdrawReviewCopy.signedDifference(drop),
                        ),
                        style = CodeTheme.typography.textSmall,
                        color = CodeTheme.colors.textSecondary,
                    )
                }
            }
        }

        state.pill != QuotePill.None -> {
            Row(modifier = modifier, horizontalArrangement = Arrangement.Center) {
                Row(
                    modifier = Modifier
                        .testTag("withdraw-review-pill")
                        .background(CodeTheme.colors.backgroundRow, CircleShape)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (state.pill == QuotePill.Updated) {
                        // A solid disc with the tick knocked out of it, so the tick reads dark: the pill shows
                        // through. The outlined ring it replaces was a green tick on a dark centre.
                        Icon(
                            modifier = Modifier
                                .testTag("withdraw-review-pill-check")
                                .size(14.dp),
                            painter = painterResource(WithdrawalR.drawable.ic_check_circle),
                            contentDescription = null,
                            tint = CodeTheme.colors.textSuccess,
                        )
                    } else {
                        QuoteSpinner(
                            modifier = Modifier
                                .testTag("withdraw-review-pill-spinner")
                                .size(14.dp),
                        )
                    }
                    // The label stays secondary in both states: only the check carries the green.
                    Text(
                        text = stringResource(
                            if (state.pill == QuotePill.Updating) {
                                WithdrawalR.string.withdrawV2_review_updating
                            } else {
                                WithdrawalR.string.withdrawV2_review_updated
                            },
                        ),
                        style = CodeTheme.typography.textSmall,
                        color = CodeTheme.colors.textSecondary,
                    )
                }
            }
        }
    }
}

/**
 * The pill's spinner: three quarters of a ring, turning. Material's indeterminate indicator also shrinks
 * its arc to a point once a turn and starts there, so on a held frame, or with animations off, it is a dot.
 * This arc keeps its length and only rotates, so every frame of the turn shows it.
 */
@Composable
private fun QuoteSpinner(modifier: Modifier = Modifier) {
    val turn = rememberInfiniteTransition(label = "quote-spinner")
    val degrees by turn.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(durationMillis = SPINNER_TURN_MS, easing = LinearEasing)),
        label = "quote-spinner-turn",
    )
    val color = CodeTheme.colors.textSecondary
    Canvas(modifier = modifier.progressSemantics()) {
        val stroke = SPINNER_STROKE.toPx()
        drawArc(
            color = color,
            startAngle = degrees - 90f,
            sweepAngle = SPINNER_SWEEP,
            useCenter = false,
            topLeft = Offset(stroke / 2, stroke / 2),
            size = Size(size.width - stroke, size.height - stroke),
            style = Stroke(width = stroke, cap = StrokeCap.Round),
        )
    }
}

private const val SPINNER_TURN_MS = 900
private const val SPINNER_SWEEP = 270f
private val SPINNER_STROKE = 2.dp

/** A 1dp hairline across the card with 6dp above and below, as the native review draws its separators. */
@Composable
private fun CardDivider() {
    Box(
        modifier = Modifier
            .padding(vertical = 6.dp)
            .fillMaxWidth()
            .height(1.dp)
            .background(CodeTheme.colors.rowSeparator),
    )
}

/**
 * The composition key of the swipe. It follows the review's generation, so a drag in flight when a quote
 * refreshes is dropped, except while a commit is waiting on the model: then it holds the generation the
 * swipe was committed on, so a refresh cannot replace the thumb under its own beat.
 */
internal class SwipeKey {
    private var held = 0

    fun keyFor(generation: Int, locked: Boolean): Int {
        if (!locked) held = generation
        return held
    }
}
