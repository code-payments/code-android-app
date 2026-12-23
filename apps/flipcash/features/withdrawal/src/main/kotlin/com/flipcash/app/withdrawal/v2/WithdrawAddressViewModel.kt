package com.flipcash.app.withdrawal.v2

import android.content.ClipboardManager
import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.core.money.formatted
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject

/** The address step's result, the review callback's input: what to send, where, and from how much. */
internal data class WithdrawAddressResult(val address: String, val amountMicros: Long)

@HiltViewModel
internal class WithdrawAddressViewModel @Inject constructor(
    private val resources: ResourceHelper,
    private val transactions: TransactionOperations,
    clipboardManager: ClipboardManager,
) : ViewModel() {

    private val clipboard = AndroidClipboardGateway(clipboardManager)
    val textField = TextFieldState()

    private var model: WithdrawAddressModel? = null
    private var amount: WithdrawAmountResult? = null

    private val _proceed = MutableSharedFlow<WithdrawAddressResult>(extraBufferCapacity = 1)

    /** The review callback: collected by whatever hosts the step. Money isn't connected to it yet. */
    val proceed: SharedFlow<WithdrawAddressResult> = _proceed.asSharedFlow()

    private val _changeAmount = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changeAmount: SharedFlow<Unit> = _changeAmount.asSharedFlow()

    /** Starts the step for [result]; a second call with the same amount keeps what was typed. */
    fun begin(result: WithdrawAmountResult): StateFlow<AddressState> {
        model?.takeIf { amount == result }?.let { return it.state }
        amount = result
        // USDC is withdrawn from Dollars (USDF), the same mint the shipped Dollars path checks.
        val created = WithdrawAddressModel(
            scope = viewModelScope,
            clipboard = clipboard,
            check = { address -> transactions.checkWithdrawalAvailability(address, Mint.usdf) },
            amountMicros = result.amountMicros,
            flatFeeMicros = result.flatFeeMicros,
        )
        model = created
        created.effects.onEach { effect ->
            when (effect) {
                is AddressEffect.Proceed -> _proceed.tryEmit(WithdrawAddressResult(effect.address, result.amountMicros))
                AddressEffect.FeeCoversAmount -> showFeeTray(result)
            }
        }.launchIn(viewModelScope)
        return created.state
    }

    fun refreshClipboard() = model?.refreshClipboard()
    fun onTextChanged(text: String) = model?.onTextChanged(text)
    fun onFocusChanged(focused: Boolean) = model?.onFocusChanged(focused)
    fun onPaste() = model?.onPaste()
    fun onClear() = model?.onClear()
    fun onRetry() = model?.onRetry()
    fun onNext() = model?.onNext()

    fun showNoWalletTray() {
        BottomBarManager.showInfo(
            title = resources.getString(R.string.withdrawV2_tray_wallet_title),
            message = resources.getString(R.string.withdrawV2_tray_wallet_body),
            actions = listOf(BottomBarAction(text = resources.getString(R.string.withdrawV2_tray_ok))),
        )
    }

    private fun showFeeTray(result: WithdrawAmountResult) {
        val currency = CurrencyCode.tryValueOf(result.currencyCode) ?: return
        val fee = Fiat(result.flatFeeMicros, currency).formatted()
        val amount = Fiat(result.amountMicros, currency).formatted()
        BottomBarManager.showInfo(
            title = resources.getString(R.string.withdrawV2_tray_larger_title),
            message = resources.getString(R.string.withdrawV2_tray_larger_body, fee, amount),
            actions = listOf(
                BottomBarAction(
                    text = resources.getString(R.string.withdrawV2_tray_larger_change),
                    onClick = { _changeAmount.tryEmit(Unit) },
                ),
            ),
            showCancel = true,
        )
    }
}
