package com.flipcash.app.withdrawal.v2

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.flipcash.features.withdrawal.R as WithdrawalR
import com.getcode.theme.CodeTheme
import com.getcode.theme.inputColors
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.TextInput
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.utils.rememberKeyboardController
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map

/**
 * 2.1 to 2.8 and the "I Don't Have a Wallet" link. Stateless: [state] in, taps out, so a host can
 * show any state from fixture data. "Next" sits in the bottom bar, which [bottomEdgePadding] lifts
 * above the keyboard (F4).
 */
@Composable
internal fun WithdrawAddressContent(
    state: AddressState,
    textField: TextFieldState,
    onTextChanged: (String) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    onPaste: () -> Unit,
    onClear: () -> Unit,
    onRetry: () -> Unit,
    onNext: () -> Unit,
    onNoWallet: () -> Unit,
    onBack: () -> Unit,
) {
    val keyboard = rememberKeyboardController()

    // The field is the source of what is typed; the model owns what it means. A paste or a clear
    // rewrites the field from the model.
    LaunchedEffect(state.text) {
        if (textField.text.toString() != state.text) textField.setTextAndPlaceCursorAtEnd(state.text)
    }
    LaunchedEffect(textField) {
        snapshotFlow { textField.text.toString() }.drop(1).collect(onTextChanged)
    }

    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(WithdrawalR.string.withdrawV2_address_title),
                titleAlignment = Alignment.CenterHorizontally,
                onBackIconClicked = onBack,
            )
        },
        bottomBar = {
            FlipcashButton(
                modifier = Modifier
                    .fillMaxWidth()
                    .bottomEdgePadding()
                    .padding(horizontal = CodeTheme.dimens.inset),
                enabled = state.canProceed,
                text = stringResource(WithdrawalR.string.withdrawV2_address_next),
                onClick = { keyboard.hideIfVisible { onNext() } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = CodeTheme.dimens.inset),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            Text(
                text = stringResource(WithdrawalR.string.withdrawV2_address_heading),
                style = CodeTheme.typography.textLarge,
                color = CodeTheme.colors.textMain,
            )
            Text(
                text = stringResource(WithdrawalR.string.withdrawV2_address_body),
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textSecondary,
            )
            Text(
                modifier = Modifier.padding(top = CodeTheme.dimens.grid.x2),
                text = stringResource(WithdrawalR.string.withdrawV2_address_label),
                style = CodeTheme.typography.caption,
                color = CodeTheme.colors.textSecondary,
            )
            TextInput(
                modifier = Modifier
                    .fillMaxWidth()
                    .onFocusChanged { onFocusChanged(it.isFocused) },
                state = textField,
                placeholder = stringResource(WithdrawalR.string.withdrawV2_address_placeholder),
                placeholderStyle = CodeTheme.typography.textMedium,
                maxLines = 1,
                isError = state.status == AddressStatus.Invalid ||
                    state.status == AddressStatus.TokenAccount ||
                    state.status == AddressStatus.CheckFailed,
                leadingIcon = {
                    Image(
                        modifier = Modifier.padding(start = CodeTheme.dimens.grid.x3),
                        painter = painterResource(com.flipcash.core.R.drawable.ic_solana_logo),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(CodeTheme.colors.textSecondary),
                    )
                },
                trailingIcon = {
                    when {
                        state.showChecking -> CircularProgressIndicator(
                            modifier = Modifier.padding(end = CodeTheme.dimens.grid.x3).size(20.dp),
                            strokeWidth = 2.dp,
                            color = CodeTheme.colors.textSecondary,
                        )

                        state.isFilled -> FieldAction(stringResource(WithdrawalR.string.withdrawV2_address_clear), true, onClear)
                        else -> FieldAction(stringResource(WithdrawalR.string.withdrawV2_address_paste), state.canPaste, onPaste)
                    }
                },
                contentPadding = PaddingValues(
                    start = CodeTheme.dimens.grid.x1,
                    top = CodeTheme.dimens.grid.x2,
                    bottom = CodeTheme.dimens.grid.x2,
                    end = CodeTheme.dimens.grid.x3,
                ),
                colors = inputColors(placeholderColor = CodeTheme.colors.textSecondary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
            )

            AddressStatusLine(state = state, onRetry = onRetry)

            Box(
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clickable(onClick = onNoWallet),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = stringResource(WithdrawalR.string.withdrawV2_address_noWallet),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun FieldAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .padding(end = CodeTheme.dimens.grid.x3)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = CodeTheme.typography.textMedium,
            color = if (enabled) CodeTheme.colors.textMain else CodeTheme.colors.textSecondary,
        )
    }
}

@Composable
private fun AddressStatusLine(state: AddressState, onRetry: () -> Unit) {
    val line: Triple<Int, androidx.compose.ui.graphics.Color, Int?>? = when {
        state.showChecking -> Triple(WithdrawalR.string.withdrawV2_address_checking, CodeTheme.colors.textSecondary, null)
        state.status == AddressStatus.Valid -> Triple(WithdrawalR.string.withdrawV2_address_valid, CodeTheme.colors.textSuccess, null)
        state.status == AddressStatus.Invalid -> Triple(WithdrawalR.string.withdrawV2_address_invalid, CodeTheme.colors.textError, null)
        state.status == AddressStatus.TokenAccount -> Triple(WithdrawalR.string.withdrawV2_address_tokenAccount, CodeTheme.colors.textError, null)
        state.status == AddressStatus.CheckFailed -> Triple(
            WithdrawalR.string.withdrawV2_address_checkFailed,
            CodeTheme.colors.textError,
            WithdrawalR.string.withdrawV2_address_retry,
        )

        else -> null
    }
    if (line == null) return
    val (message, color, action) = line
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            modifier = Modifier.weight(1f, fill = false),
            text = stringResource(message),
            style = CodeTheme.typography.caption,
            color = color,
        )
        if (action != null) {
            Box(
                modifier = Modifier.heightIn(min = 44.dp).clickable(onClick = onRetry),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(action),
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textMain,
                )
            }
        }
    }
}
