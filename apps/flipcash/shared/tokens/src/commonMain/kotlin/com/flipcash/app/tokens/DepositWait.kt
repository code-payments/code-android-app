package com.flipcash.app.tokens

import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A USDC deposit the user is waiting on, from the first copy of the deposit address until the sweep
 * converts it, and the "You deposited" bill it then shows once.
 *
 * App-scoped, not a view model: the sweep lands while the deposit screen may be gone, and the bill
 * shows wherever the user is. It collects [UsdcDepositSweep.swept] for the whole session.
 *
 * [state] holds the armed deposit and the receipt together, so one update moves a wait from armed
 * to billed. A screen that reads "armed cleared and no receipt" knows the deposit landed but could
 * not be restated as a bill, and closes as Put in Wallet does.
 */
@Singleton
class DepositWait(
    sweep: UsdcDepositSweep,
    scope: CoroutineScope,
    private val clock: () -> Long = ::monotonicMillis,
) {
    @Inject constructor(
        sweep: UsdcDepositSweep,
        @ApplicationScope scope: CoroutineScope,
    ) : this(sweep, scope, ::monotonicMillis)

    /**
     * The currency the bill restates the deposit in, at the rate the deposit screen used. [owner] is
     * the account that copied the address; only that account's sweep ends this wait. [armedAt] is
     * when the wait began, on [monotonicMillis]: only a sweep that saw its USDC at or after it counts.
     * Copying again changes the currency and rate but keeps [armedAt].
     */
    data class Armed(
        val owner: String,
        val currency: CurrencyCode,
        val usdRate: Rational,
        val armedAt: Long,
    )

    /** A landed deposit for the "You deposited" bill. */
    data class Receipt(val id: String, val amount: Fiat)

    data class State(
        /** The wait in progress, or null when no deposit address was copied since the last bill. */
        val armed: Armed? = null,
        /** The bill to show, or null when none is due. */
        val receipt: Receipt? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _hosts = MutableStateFlow<List<String>>(emptyList())

    /** The screens able to present the bill, in the order they appeared; the last one presents it. */
    val hosts: StateFlow<List<String>> = _hosts.asStateFlow()

    init {
        scope.launch {
            sweep.swept.collect { deposit -> sweepLanded(deposit) }
        }
    }

    /** Starts [owner]'s wait for a deposit, restated in [currency] at [usdRate] once it lands. */
    fun arm(owner: String, currency: CurrencyCode, usdRate: Rational) {
        _state.update { current ->
            // Copying again during one wait updates what the bill shows; the wait's start stays the
            // first copy, so a sweep that saw its USDC between the two copies still counts.
            val armedAt = current.armed?.takeIf { it.owner == owner }?.armedAt ?: clock()
            current.copy(armed = Armed(owner, currency, usdRate, armedAt))
        }
    }

    /**
     * Drops the armed wait and any bill not yet put in the wallet, for a logout or an account switch:
     * neither belongs to whoever signs in next.
     */
    fun reset() {
        _state.value = State()
    }

    /**
     * Records [deposit]: shows the bill when a wait armed by the same owner is open and the sweep saw
     * its USDC no earlier than the wait began, then ends that wait. A sweep for another owner, or
     * one that saw its USDC before the wait began, leaves the wait as it is. A deposit that can't be
     * restated ends the wait with no bill.
     */
    fun sweepLanded(deposit: SweptDeposit) {
        val usdcMicros = deposit.usdcMicros
        _state.update { current ->
            val armed = current.armed
                ?.takeIf { it.owner == deposit.owner && deposit.observedAt >= it.armedAt }
                ?: return@update current
            val digits = armed.currency.fractionDigits
            // The bill's amount in micros; an overflow anywhere on the way means it can't be shown.
            val quarks = depositedMinor(usdcMicros, armed.usdRate, digits)?.let { minor ->
                runCatching { Math.multiplyExact(minor, minorUnitMicros(digits)) }.getOrNull()
            }
            if (quarks == null) {
                trace(
                    tag = TAG,
                    message = "Deposit could not be restated for the bill: $usdcMicros in ${armed.currency}",
                    type = TraceType.Log,
                )
                return@update current.copy(armed = null)
            }
            val amount = Fiat(quarks = quarks, currencyCode = armed.currency)
            State(armed = null, receipt = Receipt(UUID.randomUUID().toString(), amount))
        }
    }

    /** Clears the bill: Put in Wallet. */
    fun putInWallet() {
        _state.update { it.copy(receipt = null) }
    }

    /**
     * Adds a screen able to present the bill; the newest one presents it. A [global] host, the one at
     * the app's root that covers every screen, always sits behind the rest, so a screen that hosts the
     * bill itself keeps it whatever order they joined in.
     */
    fun addHost(id: String, global: Boolean = false) {
        _hosts.update { hosts ->
            val others = hosts.filterNot { it == id }
            if (global) listOf(id) + others else others + id
        }
    }

    /** Removes a screen that left the hierarchy. */
    fun removeHost(id: String) {
        _hosts.update { hosts -> hosts.filterNot { it == id } }
    }

    /** Whether [id] is the screen in front, the one that presents the bill. */
    fun isFrontHost(id: String): Boolean = _hosts.value.lastOrNull() == id

    private companion object {
        const val TAG = "DepositWait"
    }
}
