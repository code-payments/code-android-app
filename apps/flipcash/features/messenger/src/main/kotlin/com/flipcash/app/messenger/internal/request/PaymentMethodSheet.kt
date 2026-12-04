package com.flipcash.app.messenger.internal.request

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.core.R
import com.getcode.theme.CodeTheme
import com.getcode.ui.theme.ButtonState
import com.getcode.ui.theme.CodeButton

/**
 * Select Payment Method: how to pay a collection the balances can't cover, with no onramp to top
 * it up. Deposit USDC opens the deposit screen; Pay Another Way opens a DM with the requester.
 *
 * [balanceLine] sits above the rows and is null when the wallet holds nothing. [requesterName] is
 * the requester's full display name, in the second row's subtitle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaymentMethodSheet(
    balanceLine: String?,
    requesterName: String,
    onDepositUsdc: () -> Unit,
    onPayAnotherWay: () -> Unit,
    onDismiss: () -> Unit,
    showDeposit: Boolean = true,
    showPayAnotherWay: Boolean = true,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = CodeTheme.colors.backgroundMain,
    ) {
        PaymentMethodContent(
            balanceLine = balanceLine,
            requesterName = requesterName,
            onDepositUsdc = onDepositUsdc,
            onPayAnotherWay = onPayAnotherWay,
            onCancel = onDismiss,
            showDeposit = showDeposit,
            showPayAnotherWay = showPayAnotherWay,
        )
    }
}

@Composable
internal fun PaymentMethodContent(
    balanceLine: String?,
    requesterName: String,
    onDepositUsdc: () -> Unit,
    onPayAnotherWay: () -> Unit,
    onCancel: () -> Unit,
    showDeposit: Boolean = true,
    showPayAnotherWay: Boolean = true,
) {
    Column(
        modifier = Modifier
            .navigationBarsPadding()
            .padding(horizontal = CodeTheme.dimens.inset)
            .padding(bottom = CodeTheme.dimens.grid.x4),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.title_selectPaymentMethod),
            style = CodeTheme.typography.screenTitle,
            color = CodeTheme.colors.textMain,
        )
        balanceLine?.let {
            Text(
                modifier = Modifier.testTag("payment_method_balance"),
                text = it,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textSecondary,
            )
        }
        if (showDeposit) {
            MethodRow(
                modifier = Modifier.testTag("payment_method_deposit"),
                title = stringResource(R.string.action_depositUsdc),
                subtitle = stringResource(R.string.label_depositUsdcRowSubtitle),
                onClick = onDepositUsdc,
            )
        }
        if (showPayAnotherWay) {
            MethodRow(
                modifier = Modifier.testTag("payment_method_another_way"),
                title = stringResource(R.string.action_payAnotherWay),
                subtitle = stringResource(R.string.label_payAnotherWayRowSubtitle, requesterName),
                onClick = onPayAnotherWay,
            )
        }
        CodeButton(
            modifier = Modifier.fillMaxWidth(),
            text = stringResource(R.string.action_cancel),
            buttonState = ButtonState.Subtle,
            onClick = onCancel,
        )
    }
}

/** A tray row: the kit's row surface (`surfaceVariant` in a medium corner), title over a small subtitle. */
@Composable
private fun MethodRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(CodeTheme.shapes.medium)
            .background(CodeTheme.colors.surfaceVariant)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(CodeTheme.dimens.grid.x4),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textMain,
        )
        Text(
            text = subtitle,
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Start,
        )
    }
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_WithBalance() {
    PaymentMethodContent(
        balanceLine = "You have $3.00. Add $7.01 plus $0.02 of conversion fees to pay.",
        requesterName = "Maya",
        onDepositUsdc = {},
        onPayAnotherWay = {},
        onCancel = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_NoBalance() {
    PaymentMethodContent(
        balanceLine = null,
        requesterName = "Maya",
        onDepositUsdc = {},
        onPayAnotherWay = {},
        onCancel = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_NoDeposit() {
    PaymentMethodContent(
        balanceLine = null,
        requesterName = "Maya",
        onDepositUsdc = {},
        onPayAnotherWay = {},
        onCancel = {},
        showDeposit = false,
    )
}

private const val NINETY_CHAR_NAME =
    "Bartholomew-Alexander Montgomery-Featherstonehaugh the Third of Greater Westchester County"

// The app is dark only (MODE_NIGHT_YES) and the theme has no light scheme, so these render dark.
@Preview(fontScale = 2f)
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_LongName_LargestFont() {
    PaymentMethodContent(
        balanceLine = "You have $3.00. Add $7.01 plus $0.02 of conversion fees to pay.",
        requesterName = NINETY_CHAR_NAME,
        onDepositUsdc = {},
        onPayAnotherWay = {},
        onCancel = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_NinetyCharName() {
    PaymentMethodContent(
        balanceLine = null,
        requesterName = NINETY_CHAR_NAME,
        onDepositUsdc = {},
        onPayAnotherWay = {},
        onCancel = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_LongName() {
    PaymentMethodContent(
        balanceLine = "You have $3.00. Add $7.01 to pay.",
        requesterName = "Bartholomew-Alexander",
        onDepositUsdc = {},
        onPayAnotherWay = {},
        onCancel = {},
    )
}
