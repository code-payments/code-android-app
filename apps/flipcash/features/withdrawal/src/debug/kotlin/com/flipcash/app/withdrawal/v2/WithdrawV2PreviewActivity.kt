package com.flipcash.app.withdrawal.v2

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.flipcash.shared.amountentry.AmountEntryAction
import com.flipcash.shared.amountentry.AmountEntryConfig
import com.flipcash.shared.amountentry.AmountEntryController
import com.flipcash.shared.amountentry.AmountEntryDelegate
import com.flipcash.shared.amountentry.AmountEntryHint
import com.flipcash.shared.amountentry.AmountEntryLabel
import com.getcode.theme.DesignSystem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private const val SAMPLE = "4Nd1mBQtrMJVYVfKf2PJy9NZUZdTAsp7D4xWLs4gDB4T"

/** Fixture screens for a device check. No Hilt, no account, no Money: the state is typed in here. */
class WithdrawV2PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val which = intent.getStringExtra("state") ?: "amount"
        setContent { DesignSystem { Preview(which) } }
    }

    @Composable
    private fun Preview(which: String) {
        if (which.startsWith("amount")) {
            val over = which == "amount-over"
            val controller = remember { FixtureController(over) }
            WithdrawAmountContent(controller = controller, onBack = ::finish, onNext = {})
            return
        }
        val state = when (which) {
            "address-empty" -> AddressState(canPaste = true)
            "address-typed" -> AddressState(text = SAMPLE, status = AddressStatus.Unchecked)
            "address-checking" -> AddressState(text = SAMPLE, status = AddressStatus.Checking, showChecking = true)
            "address-invalid" -> AddressState(text = "4Nd1mBQtrM", status = AddressStatus.Invalid)
            "address-token" -> AddressState(text = SAMPLE, status = AddressStatus.TokenAccount)
            "address-failed" -> AddressState(text = SAMPLE, status = AddressStatus.CheckFailed)
            else -> AddressState(text = SAMPLE, status = AddressStatus.Valid)
        }
        val field = remember(which) { TextFieldState(state.text) }
        WithdrawAddressContent(
            state = state,
            textField = field,
            onTextChanged = {},
            onFocusChanged = {},
            onPaste = {},
            onClear = {},
            onRetry = {},
            onNext = {},
            onNoWallet = {},
            onBack = ::finish,
        )
    }
}

private class FixtureController(over: Boolean) : AmountEntryController {
    override val state: StateFlow<AmountEntryDelegate.State> = MutableStateFlow(AmountEntryDelegate.State())
    override val config: StateFlow<AmountEntryConfig> = MutableStateFlow(
        AmountEntryConfig(
            hint = if (over) AmountEntryHint.Error("Enter up to \$187.82") else AmountEntryHint.Info("Enter up to \$187.82"),
            canConfirm = false,
            action = AmountEntryAction(label = AmountEntryLabel.Plain("Next")),
        ),
    )

    override fun onNumber(number: Int) = Unit
    override fun onDecimal() = Unit
    override fun onBackspace() = Unit
}
