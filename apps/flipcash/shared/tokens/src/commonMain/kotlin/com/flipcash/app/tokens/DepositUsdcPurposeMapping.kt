package com.flipcash.app.tokens

import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.getcode.opencode.model.financial.CurrencyCode

/**
 * The route payload for [this] suggestion: the figures as numbers and [usdRate] as the exact fraction
 * it carries, so the card, the armed rate and the bill all read one snapshot.
 */
fun UsdcDepositSuggestion.toPurpose(currency: CurrencyCode, usdRate: Rational): DepositUsdcPurpose.Request =
    DepositUsdcPurpose.Request(
        currencyCode = currency.name,
        rate = usdRate.toString(),
        haveMinor = haveMinor,
        addMinor = addMinor,
        conversionFeesMinor = conversionFeesMinor,
        priceBufferMicros = priceBufferMicros,
        usdcMicros = usdcMicros,
        sellsCommunityCurrency = sellsCommunityCurrency,
        fxBufferApplied = fxBufferApplied,
    )

/** The suggestion this payload was made from. */
fun DepositUsdcPurpose.Request.toSuggestion(): UsdcDepositSuggestion = UsdcDepositSuggestion(
    haveMinor = haveMinor,
    addMinor = addMinor,
    conversionFeesMinor = conversionFeesMinor,
    priceBufferMicros = priceBufferMicros,
    usdcMicros = usdcMicros,
    sellsCommunityCurrency = sellsCommunityCurrency,
    fxBufferApplied = fxBufferApplied,
)

/** The Money tab's payload, in [currency] at [usdRate]. */
fun moneyPurpose(currency: CurrencyCode, usdRate: Rational): DepositUsdcPurpose.Money =
    DepositUsdcPurpose.Money(currencyCode = currency.name, rate = usdRate.toString())

/** The payload's currency, or null when the code is unknown. */
fun DepositUsdcPurpose.currencyOrNull(): CurrencyCode? = CurrencyCode.tryValueOf(currencyCode)

/** The payload's rate, or null when it isn't a positive fraction. */
fun DepositUsdcPurpose.usdRateOrNull(): Rational? = Rational.parseFraction(rate)
