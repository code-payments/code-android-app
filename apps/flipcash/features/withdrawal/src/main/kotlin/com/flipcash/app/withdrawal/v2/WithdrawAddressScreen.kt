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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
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
    val focusManager = LocalFocusManager.current

    // Unfocused, a long address reads head…tail; focused, the whole address is there to edit. Only
    // the rendered text changes: the field state, validation, paste and the hand-off keep the full
    // address.
    var focused by remember { mutableStateOf(false) }
    val shortened = remember(focused) {
        if (focused) null
        else OutputTransformation {
            val full = asCharSequence().toString()
            if (shortenAddress(full) != full) replace(ADDRESS_EDGE, full.length - ADDRESS_EDGE, "…")
        }
    }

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
                // With the keyboard up there is little room left, so the link under the field stays reachable.
                .verticalScroll(rememberScrollState())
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
                    .testTag(ADDRESS_FIELD_TAG)
                    .onFocusChanged {
                        focused = it.hasFocus
                        onFocusChanged(it.isFocused)
                    },
                state = textField,
                outputTransformation = shortened,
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
                        // Same 44dp box as the Paste/Clear actions, so the field does not change
                        // height while it checks.
                        state.showChecking -> Box(
                            modifier = Modifier
                                .heightIn(min = 44.dp)
                                .padding(end = CodeTheme.dimens.grid.x3),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = CodeTheme.colors.textSecondary,
                            )
                        }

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
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text, imeAction = ImeAction.Done),
                // Done leaves the field, which starts the check (Q42) once, as tapping away does.
                onKeyboardAction = KeyboardActionHandler { focusManager.clearFocus() },
            )

            AddressStatusLine(state = state, onRetry = onRetry)

            // The column's own gap plus this padding makes 16dp under the field or status line, and
            // the link follows whichever of them is last.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp - CodeTheme.dimens.grid.x2)
                    .heightIn(min = 44.dp)
                    .clickable(role = Role.Button, onClick = onNoWallet),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(WithdrawalR.string.withdrawV2_address_noWallet),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textSecondary,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Test tag of the whole address field, decoration included. */
internal const val ADDRESS_FIELD_TAG = "withdraw_address_field"

/** Characters kept at each end of an unfocused long address. */
internal const val ADDRESS_EDGE = 10

/** [address] as head…tail, or unchanged when shortening it would not save anything. Display only. */
internal fun shortenAddress(address: String): String =
    if (address.length <= ADDRESS_EDGE * 2 + 1) address
    else "${address.take(ADDRESS_EDGE)}…${address.takeLast(ADDRESS_EDGE)}"

@Composable
private fun FieldAction(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 44.dp)
            .padding(end = CodeTheme.dimens.grid.x3)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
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
            modifier = Modifier.weight(1f),
            text = stringResource(message),
            style = CodeTheme.typography.caption,
            color = color,
        )
        if (action != null) {
            Box(
                modifier = Modifier.sizeIn(minWidth = 75.dp, minHeight = 44.dp).clickable(role = Role.Button, onClick = onRetry),
                contentAlignment = Alignment.CenterEnd,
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
