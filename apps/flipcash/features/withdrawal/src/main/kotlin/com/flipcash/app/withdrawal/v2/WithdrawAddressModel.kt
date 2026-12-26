package com.flipcash.app.withdrawal.v2

import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.vendor.Base58
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where the address stands (2.1 to 2.8). */
internal enum class AddressStatus {
    /** 2.1 */
    Empty,

    /** Typed and not checked yet; the check starts when the field loses focus (Q42). */
    Unchecked,

    /** A check is running. The screen shows it only once [AddressState.showChecking] is set (2.3). */
    Checking,

    /** 2.4, and 2.5 under Q47: a new USDC account reads the same, with no fee line. */
    Valid,

    /** 2.6 */
    Invalid,

    /** 2.7 */
    TokenAccount,

    /** 2.8: the check didn't complete, so the address says nothing about validity. */
    CheckFailed,
}

internal data class AddressState(
    val text: String = "",
    val status: AddressStatus = AddressStatus.Empty,
    /** True from [WithdrawAddressModel.CHECKING_DELAY_MS] into a check until it returns. */
    val showChecking: Boolean = false,
    val canPaste: Boolean = false,
    val availability: WithdrawalAvailability? = null,
) {
    val canProceed: Boolean get() = status == AddressStatus.Valid
    val isFilled: Boolean get() = text.isNotEmpty()
}

internal sealed interface AddressEffect {
    /** "Next" on a valid address: open review with [address] and the amount. */
    data class Proceed(val address: String, val availability: WithdrawalAvailability) : AddressEffect

    /** 2.10: the flat fee is at least the amount. */
    data object FeeCoversAmount : AddressEffect
}

/**
 * The address step of Withdraw to Wallet. Pasting checks at once; typing checks when the field loses
 * focus (Q42). "Checking address…" shows only after a check has run [CHECKING_DELAY_MS].
 *
 * [check] is the server's `CanWithdrawToAccount` for USDC; [isWellFormed] rules out text that can't
 * be a 32-byte Base58 key without a request, because the controller reports that and a network
 * error alike as a failure and only the second one deserves "Try again". No rule for the user's own
 * address or an exchange that needs a memo (Q9): the check decides.
 */
internal class WithdrawAddressModel(
    private val scope: CoroutineScope,
    private val clipboard: ClipboardGateway,
    private val check: suspend (address: String) -> Result<WithdrawalAvailability>,
    private val amountMicros: Long,
    private val flatFeeMicros: Long,
    private val isWellFormed: (String) -> Boolean = ::isSolanaAddress,
) {
    private val _state = MutableStateFlow(AddressState(canPaste = clipboard.hasText()))
    val state: StateFlow<AddressState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<AddressEffect>(extraBufferCapacity = 4)
    val effects: SharedFlow<AddressEffect> = _effects.asSharedFlow()

    private var checkJob: Job? = null
    private var indicatorJob: Job? = null

    /** Re-reads whether the clipboard holds text, from its description. Cheap and not an access. */
    fun refreshClipboard() {
        _state.update { it.copy(canPaste = clipboard.hasText()) }
    }

    fun onTextChanged(text: String) {
        if (text == _state.value.text) return
        cancelCheck()
        _state.update {
            it.copy(
                text = text,
                status = if (text.isBlank()) AddressStatus.Empty else AddressStatus.Unchecked,
                showChecking = false,
                availability = null,
            )
        }
    }

    fun onFocusChanged(focused: Boolean) {
        if (focused) return
        val current = _state.value
        if (current.status == AddressStatus.Unchecked) runCheck(current.text.trim())
    }

    /** The one clipboard read, on the Paste tap. */
    fun onPaste() {
        val pasted = clipboard.readText()?.trim().orEmpty()
        if (pasted.isEmpty()) {
            refreshClipboard()
            return
        }
        cancelCheck()
        _state.update {
            it.copy(text = pasted, status = AddressStatus.Unchecked, showChecking = false, availability = null)
        }
        runCheck(pasted)
    }

    fun onClear() {
        cancelCheck()
        _state.update {
            it.copy(text = "", status = AddressStatus.Empty, showChecking = false, availability = null)
        }
    }

    fun onRetry() {
        val current = _state.value
        if (current.status == AddressStatus.CheckFailed) runCheck(current.text.trim())
    }

    fun onNext() {
        val current = _state.value
        val availability = current.availability
        if (!current.canProceed || availability == null) return
        if (flatFeeMicros >= amountMicros) {
            _effects.tryEmit(AddressEffect.FeeCoversAmount)
        } else {
            _effects.tryEmit(AddressEffect.Proceed(current.text.trim(), availability))
        }
    }

    private fun runCheck(address: String) {
        cancelCheck()
        if (!isWellFormed(address)) {
            _state.update { it.copy(status = AddressStatus.Invalid, showChecking = false, availability = null) }
            return
        }
        _state.update { it.copy(status = AddressStatus.Checking, showChecking = false, availability = null) }
        indicatorJob = scope.launch {
            delay(CHECKING_DELAY_MS)
            _state.update { if (it.status == AddressStatus.Checking) it.copy(showChecking = true) else it }
        }
        checkJob = scope.launch {
            val result = check(address)
            indicatorJob?.cancel()
            val availability = result.getOrNull()
            _state.update {
                if (it.text.trim() != address) return@update it
                if (availability == null) {
                    it.copy(status = AddressStatus.CheckFailed, showChecking = false, availability = null)
                } else {
                    it.copy(status = classify(availability), showChecking = false, availability = availability)
                }
            }
        }
    }

    private fun cancelCheck() {
        checkJob?.cancel()
        indicatorJob?.cancel()
        checkJob = null
        indicatorJob = null
    }

    companion object {
        /** A check that returns inside this never shows "Checking address…". */
        const val CHECKING_DELAY_MS = 300L

        /** A token account asks for the wallet's main address, valid or not (2.7). */
        fun classify(availability: WithdrawalAvailability): AddressStatus = when {
            availability.kind == WithdrawalAvailability.Kind.TokenAccount -> AddressStatus.TokenAccount
            availability.isValid -> AddressStatus.Valid
            else -> AddressStatus.Invalid
        }

        fun isSolanaAddress(text: String): Boolean = runCatching { Base58.decode(text).size == 32 }.getOrDefault(false)
    }
}
