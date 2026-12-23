package com.flipcash.app.withdrawal.v2

import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
) {
    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(WithdrawalR.string.withdrawV2_review_title),
                titleAlignment = Alignment.CenterHorizontally,
                onBackIconClicked = onBack,
            )
        },
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .bottomEdgePadding()
                    .padding(horizontal = CodeTheme.dimens.inset),
                verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (state.showsWarning) {
                    Text(
                        text = stringResource(WithdrawalR.string.withdrawV2_review_warning),
                        style = CodeTheme.typography.caption,
                        color = CodeTheme.colors.textSecondary,
                    )
                }
                if (state.showsAccept) {
                    FlipcashButton(
                        modifier = Modifier.fillMaxWidth(),
                        text = stringResource(WithdrawalR.string.withdrawV2_review_accept),
                        onClick = onAccept,
                    )
                } else {
                    key(state.generation) {
                        SlideToConfirm(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = state.canSwipe,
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CodeTheme.dimens.inset),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1)) {
                Text(
                    text = stringResource(WithdrawalR.string.withdrawV2_review_toAddress),
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textSecondary,
                )
                Text(
                    text = state.address,
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                )
            }

            ReviewCardBody(state, onShowBreakdown, onShowFeesInfo)

            QuoteStatus(state)
        }
    }
}

@Composable
private fun ReviewCardBody(state: ReviewState, onShowBreakdown: () -> Unit, onShowFeesInfo: () -> Unit) {
    val code = state.currencyCode
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CodeTheme.colors.backgroundRow, CodeTheme.shapes.medium)
            .padding(horizontal = CodeTheme.dimens.inset),
    ) {
        if (state.isMixed) {
            CardRow(
                label = stringResource(WithdrawalR.string.withdrawV2_review_amount),
                modifier = Modifier.clickable(role = Role.Button, onClick = onShowBreakdown),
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
                modifier = Modifier.clickable(role = Role.Button, onClick = onShowFeesInfo),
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
        CardRow(
            label = stringResource(
                if (state.isMixed) {
                    WithdrawalR.string.withdrawV2_review_estimatedReceive
                } else {
                    WithdrawalR.string.withdrawV2_review_receive
                },
            ),
        ) {
            val shown = WithdrawReviewCopy.money(state.receiveMicros, code)
            RollingAmount(
                text = shown,
                rollFrom = state.rollFromMicros?.let { WithdrawReviewCopy.money(it, code) },
                rollsUp = state.rollFromMicros?.let { state.receiveMicros >= it } ?: true,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
            Text(
                text = " USDC",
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
    value: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textSecondary,
        )
        trailingLabel()
        Spacer(Modifier.weight(1f).width(CodeTheme.dimens.grid.x2))
        value()
    }
}

/** The pill under the card, or 3.5c's callout in its place. */
@Composable
private fun QuoteStatus(state: ReviewState) {
    val drop = state.drop
    when {
        state.showsAccept && drop != null -> {
            val code = state.currencyCode
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CodeTheme.colors.backgroundRow, CodeTheme.shapes.medium)
                    .padding(CodeTheme.dimens.inset),
                verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
            ) {
                Text(
                    text = stringResource(WithdrawalR.string.withdrawV2_review_changed_title),
                    style = CodeTheme.typography.textLarge,
                    color = CodeTheme.colors.textMain,
                )
                Text(
                    text = stringResource(
                        WithdrawalR.string.withdrawV2_review_changed_body,
                        WithdrawReviewCopy.money(drop.previousMicros, code),
                        WithdrawReviewCopy.money(drop.newMicros, code),
                        WithdrawReviewCopy.signedDifference(drop, code),
                    ),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        }

        state.pill != QuotePill.None -> {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                Text(
                    modifier = Modifier
                        .background(CodeTheme.colors.backgroundRow, CircleShape)
                        .padding(horizontal = CodeTheme.dimens.grid.x3, vertical = CodeTheme.dimens.grid.x1),
                    text = stringResource(
                        if (state.pill == QuotePill.Updating) {
                            WithdrawalR.string.withdrawV2_review_updating
                        } else {
                            WithdrawalR.string.withdrawV2_review_updated
                        },
                    ),
                    style = CodeTheme.typography.caption,
                    color = if (state.pill == QuotePill.Updated) CodeTheme.colors.textSuccess else CodeTheme.colors.textSecondary,
                )
            }
        }
    }
}
