package com.flipcash.app.tokens.internal

import android.Manifest
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.tokens.FundingSource
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.app.core.ui.buildNotifyButtonLabel
import com.flipcash.app.core.ui.processing.FlowProcessingScreen
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tokens.LocalTransactionNotificationPrompt
import com.flipcash.app.tokens.pushAskOrigin
import com.flipcash.app.tokens.ui.SwapViewModel
import com.flipcash.core.R
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.theme.ButtonState
import com.getcode.ui.theme.CodeButton
import com.getcode.util.permissions.ProvideTestPermissions
import com.getcode.util.permissions.rememberNotificationPermission
import com.getcode.view.LoadingSuccessState

@Composable
internal fun TokenTxProcessingScreen(
    viewModel: SwapViewModel,
    processingProgressOverride: LoadingSuccessState? = null,
) {
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()
    val effectiveState = if (processingProgressOverride != null) {
        state.copy(processingProgress = processingProgressOverride)
    } else {
        state
    }
    // The notify button is hidden while the Access Key prompt is due or showing, and for Add Money
    // while a backup is owed (spec B2, B5).
    val prompt = LocalTransactionNotificationPrompt.current
    val origin = effectiveState.purpose.pushAskOrigin()
    val allowsNotifyAsk by remember(prompt, origin) { prompt.observeAllowsAsk(origin) }
        .collectAsStateWithLifecycle(initialValue = prompt.allowsAsk(origin))
    TokenTxProcessingScreen(
        state = effectiveState,
        allowsNotifyAsk = allowsNotifyAsk,
        dispatch = viewModel::dispatchEvent,
    )
}

@Composable
private fun TokenTxProcessingScreen(
    state: SwapViewModel.State,
    allowsNotifyAsk: Boolean = true,
    dispatch: (SwapViewModel.Event) -> Unit,
) {
    val notifications = rememberNotificationPermission()

    FlowProcessingScreen(
        processingState = state.processingProgress,
        topBar = {
            AppBarWithTitle(
                title = when (val purpose = state.purpose) {
                    is SwapPurpose.Buy if purpose.fundingSource != FundingSource.Flexible ->
                        stringResource(R.string.title_addingMoney)

                    is SwapPurpose.Convert -> stringResource(R.string.title_converting)

                    is SwapPurpose.BalanceIncrease -> stringResource(
                        R.string.title_purchasingToken,
                        state.tokenName
                    )

                    is SwapPurpose.BalanceDecrease -> stringResource(
                        R.string.title_sellingToken,
                        state.tokenName
                    )

                    else -> ""
                },
                titleAlignment = Alignment.CenterHorizontally,
            )
        },
        bottomBar = {
            when (state.processingProgress.state) {
                LoadingSuccessState.State.Idle -> Unit
                LoadingSuccessState.State.Loading -> if (allowsNotifyAsk) {
                    val notifyLabel = buildNotifyButtonLabel()
                    CodeButton(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CodeTheme.dimens.inset)
                            .padding(bottom = CodeTheme.dimens.grid.x2)
                            .navigationBarsPadding(),
                        text = if (notifications.isGranted) {
                            notifyLabel.first
                        } else {
                            AnnotatedString(stringResource(R.string.action_notifyMeWhenComplete))
                        },
                        inlineContent = if (notifications.isGranted) {
                            notifyLabel.second
                        } else {
                            emptyMap()
                        },
                        buttonState = ButtonState.Filled,
                        enabled = !notifications.isGranted,
                        onClick = {
                            notifications.launch()
                        }
                    )
                }
                LoadingSuccessState.State.Success,
                LoadingSuccessState.State.Error -> {
                    CodeButton(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = CodeTheme.dimens.inset)
                            .padding(bottom = CodeTheme.dimens.grid.x2)
                            .navigationBarsPadding(),
                        text = stringResource(R.string.action_ok),
                        buttonState = ButtonState.Filled,
                        onClick = {
                            dispatch(SwapViewModel.Event.OnTransactionSuccessful)
                        }
                    )
                }
            }
        },
        title = { processingStateValue ->
            Text(
                text = when (processingStateValue) {
                    LoadingSuccessState.State.Error -> stringResource(R.string.error_title_buySellFailed)
                    LoadingSuccessState.State.Idle -> ""
                    LoadingSuccessState.State.Loading -> stringResource(R.string.title_processingYourTransaction)
                    LoadingSuccessState.State.Success -> {
                        val name = when (val purpose = state.purpose) {
                            // Adding money always lands in the reserve, so naming it reads as
                            // "$1.00 of Dollars" — the amount alone already says it.
                            is SwapPurpose.Buy if purpose.fundingSource != FundingSource.Flexible -> null
                            // Converting into the reserve reads the same way, so it goes unnamed
                            // too; every other destination still names what the user received.
                            is SwapPurpose.Convert ->
                                state.destinationTokenName.takeUnless { state.isConvertingToDollars }
                            is SwapPurpose.BalanceIncrease -> state.tokenName
                            // Selling is unreachable now that the v1 token screen is gone, and a
                            // purpose is always set by the time a swap reaches this screen.
                            else -> null
                        }
                        state.netTransferAmount.formatted(
                            suffix = name?.let { stringResource(R.string.label_ofToken, it) },
                        )
                    }
                },
                style = CodeTheme.typography.textLarge,
                color = CodeTheme.colors.textMain,
            )
        },
        subtitle = { processingStateValue ->
            Text(
                modifier = Modifier.fillMaxWidth()
                    .padding(horizontal = CodeTheme.dimens.grid.x12),
                text = when (processingStateValue) {
                    LoadingSuccessState.State.Error -> stringResource(R.string.error_description_buySellFailed)
                    LoadingSuccessState.State.Idle -> ""
                    LoadingSuccessState.State.Loading -> stringResource(R.string.subtitle_processingYourTransaction)
                    LoadingSuccessState.State.Success -> stringResource(R.string.subtitle_wasAddedToYourWallet)
                },
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        },
    )
}

@Preview
@Composable
private fun TxProcessiongPreview() {
    FlipcashPreview {
        ProvideTestPermissions(granted = setOf(Manifest.permission.POST_NOTIFICATIONS)) {
            TokenTxProcessingScreen(
                state = SwapViewModel.State(
                    processingProgress = LoadingSuccessState(loading = true)
                )
            ) { }
        }
    }
}
