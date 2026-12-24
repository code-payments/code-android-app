package com.flipcash.app.withdrawal.v2

import android.content.ClipboardManager
import androidx.compose.foundation.text.input.TextFieldState
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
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
internal data class WithdrawAddressResult(
    val address: String,
    val amountMicros: Long,
    /** Where the USDC lands: the resolved token account of [owner], or the address itself. */
    val destination: PublicKey,
    /** The wallet the address names. */
    val owner: PublicKey,
)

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

    /** Starts the step for [result]. What was typed is kept; for a new amount it is checked again. */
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
                is AddressEffect.Proceed -> _proceed.tryEmit(
                    WithdrawAddressResult(
                        address = effect.address,
                        amountMicros = result.amountMicros,
                        destination = effect.availability.resolvedDestination,
                        owner = effect.availability.destination,
                    ),
                )
                AddressEffect.FeeCoversAmount -> showFeeTray(result)
            }
        }.launchIn(viewModelScope)
        // Change Amount comes back here with the address still in the field.
        val typed = textField.text.toString()
        if (typed.isNotBlank()) {
            created.onTextChanged(typed)
            created.onFocusChanged(false)
        }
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
        showFeeCoversAmountTray({ id, args -> resources.getString(id, *args) }, result) { _changeAmount.tryEmit(Unit) }
    }
}
