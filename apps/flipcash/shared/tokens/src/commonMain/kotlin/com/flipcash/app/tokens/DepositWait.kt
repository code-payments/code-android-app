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
 * to billed. A deposit that landed but could not be restated as a bill clears [State.armed] and sets
 * [State.unrestated]; the deposit screen offers a retry at a fresh rate ([retryRestatement]).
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

    /**
     * A deposit that landed but could not be restated for the bill (the figures overflowed a 64-bit
     * amount). Kept until it is restated, across leaving the screen and copying the address again, so
     * the deposit screen can offer to try again at the rate the app holds; the next bill adds it in.
     */
    data class Unrestated(
        val owner: String,
        val currency: CurrencyCode,
        val usdcMicros: Long,
    )

    data class State(
        /** The wait in progress, or null when no deposit address was copied since the last bill. */
        val armed: Armed? = null,
        /** The bill to show, or null when none is due. */
        val receipt: Receipt? = null,
        /** The landed deposit that has no bill yet because it could not be restated, or null. */
        val unrestated: Unrestated? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private val _hosts = MutableStateFlow<List<String>>(emptyList())

    /** The screens able to present the bill, in the order they appeared; the last one presents it. */
    val hosts: StateFlow<List<String>> = _hosts.asStateFlow()

    init {
        // The sweep keeps watching for the credit for as long as this account's wait is open.
        sweep.isWaitLive = { owner -> _state.value.armed?.owner == owner }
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
            // A deposit that landed but couldn't be restated stays until it is restated (a retry, or
            // the next bill adding it in), across leaving the screen and copying again. Only another
            // account's does not carry over.
            current.copy(
                armed = Armed(owner, currency, usdRate, armedAt),
                unrestated = current.unrestated?.takeIf { it.owner == owner },
            )
        }
    }

    /**
     * Tries again to restate a landed deposit that [State.unrestated] holds, in [currency] at the
     * fresh [usdRate]. A bill shows when it fits; otherwise the state is left as it was.
     */
    fun retryRestatement(currency: CurrencyCode, usdRate: Rational) {
        _state.update { current ->
            val unrestated = current.unrestated ?: return@update current
            val amount = restate(unrestated.usdcMicros, currency, usdRate) ?: return@update current
            State(armed = current.armed, receipt = Receipt(UUID.randomUUID().toString(), amount))
        }
    }

    /** [usdcMicros] as a bill amount in [currency] at [usdRate], or null when it overflows on the way. */
    private fun restate(usdcMicros: Long, currency: CurrencyCode, usdRate: Rational): Fiat? {
        val digits = currency.fractionDigits
        val quarks = depositedMinor(usdcMicros, usdRate, digits)?.let { minor ->
            runCatching { Math.multiplyExact(minor, minorUnitMicros(digits)) }.getOrNull()
        } ?: return null
        return Fiat(quarks = quarks, currencyCode = currency)
    }

    /**
     * Drops the armed wait and any bill not yet put in the wallet, for a logout or an account switch:
     * neither belongs to whoever signs in next.
     */
    fun reset() {
        _state.value = State()
    }

    /**
     * Records [deposit]: shows one bill when a wait armed by the same owner is open, for the sweeps
     * in it that saw their USDC no earlier than the wait began (their sum), then ends that wait. A
     * sweep for another owner, or none that saw its USDC after the wait began, leaves the wait as it
     * is. A deposit that can't be restated ends the wait with no bill and is kept in
     * [State.unrestated] for a retry.
     */
    fun sweepLanded(deposit: SweptDeposit) {
        _state.update { current ->
            val armed = current.armed?.takeIf { it.owner == deposit.owner } ?: return@update current
            // Only the sweeps that saw their USDC at or after the wait began were waited for.
            val counted = deposit.parts.filter { it.observedAt >= armed.armedAt }
            if (counted.isEmpty()) return@update current
            val pending = counted.fold(0L) { sum, part -> saturatingAdd(sum, part.usdcMicros) }
            // A deposit an earlier bill couldn't restate is part of this one; when the two can't be
            // added in 64 bits, this bill is for the new deposit alone, as on iOS.
            val failedBefore = current.unrestated?.takeIf { it.owner == armed.owner }?.usdcMicros ?: 0L
            val usdcMicros = runCatching { Math.addExact(failedBefore, pending) }.getOrDefault(pending)
            // The bill's amount in micros; an overflow anywhere on the way means it can't be shown.
            val amount = restate(usdcMicros, armed.currency, armed.usdRate)
            if (amount == null) {
                trace(
                    tag = TAG,
                    message = "Deposit could not be restated for the bill: $usdcMicros in ${armed.currency}",
                    type = TraceType.Log,
                )
                return@update current.copy(
                    armed = null,
                    unrestated = Unrestated(armed.owner, armed.currency, usdcMicros),
                )
            }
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
