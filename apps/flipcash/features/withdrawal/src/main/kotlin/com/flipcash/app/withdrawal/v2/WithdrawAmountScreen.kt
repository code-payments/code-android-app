package com.flipcash.app.withdrawal.v2

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.flipcash.features.withdrawal.R
import com.flipcash.shared.amountentry.AmountEntryController
import com.flipcash.shared.amountentry.AmountEntryScreen
import com.getcode.ui.components.AppBarWithTitle

/**
 * 1.2: "Amount to Withdraw", the header back button, no Token Bar. Stateless so a host can drive it
 * with a fixture [controller]; [WithdrawAmountModel] is the real one.
 */
@Composable
internal fun WithdrawAmountContent(
    controller: AmountEntryController,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        AmountEntryScreen(
            controller = controller,
            onConfirm = onNext,
            appBar = {
                AppBarWithTitle(
                    title = stringResource(R.string.withdrawV2_amount_title),
                    titleAlignment = Alignment.CenterHorizontally,
                    onBackIconClicked = onBack,
                )
            },
            // A7: typed digits appear at once.
            digitTransitions = false,
        )
    }
}
