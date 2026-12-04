package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat

/**
 * What the Select Payment Method sheet and the Deposit USDC card say about a [UsdcDepositSuggestion].
 * Amounts round half-up to the minor unit in [Long] before [Fiat.formatted] renders them, as
 * [CollectionFundingFormatter] does, so a figure reads the same on every screen.
 *
 * @param currency the request's currency, which the balance line and the includes line are written in.
 * @param minorDigits [currency]'s minor digits.
 */
class UsdcDepositSuggestionFormatter(
    private val currency: CurrencyCode,
    private val minorDigits: Int,
    private val strings: UsdcDepositStrings,
) {

    /** "Needed to pay this request" when no buffer applies, "Suggested deposit" otherwise. */
    fun cardLabel(suggestion: UsdcDepositSuggestion): String =
        if (suggestion.isExact) strings.neededLabel else strings.suggestedLabel

    /** The card's amount, as "$4.08 USDC": USDC is dollar-denominated whatever the request's currency. */
    fun cardAmount(suggestion: UsdcDepositSuggestion): String =
        strings.cardAmount(format(CurrencyCode.USD, USDC_MINOR_DIGITS, suggestion.usdcMicros))

    /** The card's breakdown of fees and buffer in the request currency, or null when no community currency is sold. */
    fun includesLine(suggestion: UsdcDepositSuggestion): String? {
        if (!suggestion.sellsCommunityCurrency) return null
        val buffer = format(currency, minorDigits, suggestion.priceBufferMicros)
        if (suggestion.conversionFeesMinor <= 0) return strings.includesPriceChanges(buffer)
        return strings.includesFeesAndPriceChanges(minorText(suggestion.conversionFeesMinor), buffer)
    }

    /** The sheet's line above its rows, or null when the payer holds nothing. */
    fun balanceLine(suggestion: UsdcDepositSuggestion): String? {
        if (suggestion.haveMinor <= 0) return null
        val have = minorText(suggestion.haveMinor)
        val add = minorText(suggestion.addMinor)
        val fees = minorText(suggestion.conversionFeesMinor)
        return when {
            suggestion.conversionFeesMinor == 0L -> strings.balanceAdd(have, add)
            suggestion.addMinor == 0L -> strings.balanceFees(have, fees)
            else -> strings.balanceAddAndFees(have, add, fees)
        }
    }

    /** The amount a landed deposit adds, in the request currency, as the bill draws it: "$4.08". */
    fun deposited(minor: Long): String = minorText(minor)

    private fun minorText(minor: Long): String =
        Fiat(quarks = minor * minorUnitMicros(minorDigits), currencyCode = currency)
            .formatted(Fiat.FormattingRule.Length(minorDigits))

    private fun format(currency: CurrencyCode, digits: Int, micros: Long): String =
        Fiat(quarks = roundedMinorUnits(micros, digits) * minorUnitMicros(digits), currencyCode = currency)
            .formatted(Fiat.FormattingRule.Length(digits))

    private companion object {
        const val USDC_MINOR_DIGITS = 2
    }
}

/** The text a [UsdcDepositSuggestionFormatter] puts around its amounts, in the vectors' English. */
interface UsdcDepositStrings {
    /** "Needed to pay this request". */
    val neededLabel: String

    /** "Suggested deposit". */
    val suggestedLabel: String

    /** "$4.08 USDC", from "$4.08". */
    fun cardAmount(amount: String): String

    /** "Includes $0.04 for potential price changes". */
    fun includesPriceChanges(buffer: String): String

    /** "Includes $0.04 for conversion fees and $0.04 for potential price changes". */
    fun includesFeesAndPriceChanges(fees: String, buffer: String): String

    /** "You have $6.00. Add $4.00 to pay.". */
    fun balanceAdd(have: String, add: String): String

    /** "You have $10.05. Add $0.06 of conversion fees to pay.". */
    fun balanceFees(have: String, fees: String): String

    /** "You have $6.00. Add $4.00 plus $0.04 of conversion fees to pay.". */
    fun balanceAddAndFees(have: String, add: String, fees: String): String
}
