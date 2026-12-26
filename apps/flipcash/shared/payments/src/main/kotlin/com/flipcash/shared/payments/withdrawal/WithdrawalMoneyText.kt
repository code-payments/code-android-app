package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat

/**
 * Amounts as the withdrawal screens write them. The review and Money's below-the-fee tray share this, so the
 * fee reads the same in both.
 */
object WithdrawalMoneyText {
    /**
     * [micros] of [currency] with the app's amount formatting, e.g. "$9.73" or "CA$300.00". A dollar
     * sign that more than one currency uses is written with its country ("CA$", "AU$"), and a currency
     * with no sign of its own gets its code after the figure, so a local amount is never mistaken for
     * USD. There is no fallback currency: the caller names one.
     *
     * [micros] is rounded half up to the currency's minor unit here, in whole numbers. [Fiat.formatted] rounds
     * a Double, which can land on either side of a half: the JVM writes 0.285 as 0.28 and ICU as 0.29.
     */
    fun money(micros: Long, currency: CurrencyCode): String {
        val unit = WithdrawalPlanner.minorUnitMicros(currency.fractionDigits)
        return money(Fiat(Math.floorDiv(micros + unit / 2, unit) * unit, currency))
    }

    /** [fiat] as [money] writes it. */
    fun money(fiat: Fiat): String {
        val currency = fiat.currencyCode
        val sign = currency.singleCharacterCurrencySymbol
        val prefix = dollarPrefix(currency)
        return when {
            currency == CurrencyCode.USD -> fiat.formatted()
            sign == null -> fiat.formatted(showPrefix = false, suffix = currency.name)
            prefix != null -> fiat.formatted(showPrefix = false, extraPrefix = prefix)
            else -> fiat.formatted()
        }
    }

    /**
     * The sign a dollar-sign currency other than USD is written with, "CA$" for CAD, or null when
     * the currency's own symbol already says which currency it is (USD's "$", "€", "£").
     */
    fun dollarPrefix(currency: CurrencyCode): String? =
        if (currency != CurrencyCode.USD && currency.singleCharacterCurrencySymbol == "$") {
            currency.name.take(2) + "$"
        } else {
            null
        }
}

/**
 * What Money's Withdraw sees at these balances: [WithdrawalMoneyState.Zero] with nothing to withdraw,
 * [WithdrawalMoneyState.AtOrBelowFee] when the most that can be sent does not clear the flat fee, else
 * [WithdrawalMoneyState.Spendable]. Only the balances [availability] lets a new withdrawal draw on count, so
 * while mixed withdrawals are paused a balance held in another currency does not make Withdraw look usable.
 * The state does not depend on the amount, so the planner is asked about none.
 */
fun WithdrawalFundingInputs.moneyState(availability: WithdrawalAvailability): WithdrawalMoneyState =
    spendable(availability).plan(0L).moneyState
