package com.flipcash.app.tokens

import com.flipcash.libs.coroutines.DispatcherProvider
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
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
class DepositWait @Inject constructor(
    sweep: UsdcDepositSweep,
    dispatchers: DispatcherProvider,
) {
    /** The currency the bill restates the deposit in, at the rate the deposit screen used. */
    data class Armed(val currency: CurrencyCode, val usdRate: Rational)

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
        CoroutineScope(dispatchers.Default + SupervisorJob()).launch {
            sweep.swept.collect { usdcMicros -> sweepLanded(usdcMicros) }
        }
    }

    /** Starts waiting for a deposit, restated in [currency] at [usdRate] once it lands. */
    fun arm(currency: CurrencyCode, usdRate: Rational) {
        _state.update { it.copy(armed = Armed(currency, usdRate)) }
    }

    /**
     * Records a sweep of [usdcMicros]: shows the bill when a wait is armed, then ends the wait. A
     * deposit that can't be restated ends the wait with no bill.
     */
    fun sweepLanded(usdcMicros: Long) {
        _state.update { current ->
            val armed = current.armed ?: return@update current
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
