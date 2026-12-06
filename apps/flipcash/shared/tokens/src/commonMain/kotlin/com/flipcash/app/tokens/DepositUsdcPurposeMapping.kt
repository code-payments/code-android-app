package com.flipcash.app.tokens

import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate

/**
 * The route payload for [this] suggestion: the figures as numbers and [usdRate] as the exact fraction
 * it carries, so the card, the armed rate and the bill all read one snapshot. [requestMicros] and
 * [payingMint] are what the suggestion was made for, kept so it can be made again at a newer rate.
 */
fun UsdcDepositSuggestion.toPurpose(
    currency: CurrencyCode,
    usdRate: Rational,
    requestMicros: Long = 0L,
    payingMint: String = "",
): DepositUsdcPurpose.Request =
    DepositUsdcPurpose.Request(
        currencyCode = currency.name,
        rate = usdRate.toString(),
        requestMicros = requestMicros,
        payingMint = payingMint,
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

/**
 * The payload for a deposit that can't be priced: [currency] at [usdRate] when the app holds both,
 * else USD at exactly 1/1. The one fallback every unpriced screen shares.
 */
fun unpricedPurpose(currency: CurrencyCode?, usdRate: Rational?): DepositUsdcPurpose.Unpriced =
    if (currency != null && usdRate != null) {
        DepositUsdcPurpose.Unpriced(currencyCode = currency.name, rate = usdRate.toString())
    } else {
        DepositUsdcPurpose.Unpriced(currencyCode = CurrencyCode.USD.name, rate = "1/1")
    }

/** The Money tab's payload, in [currency] at [usdRate]. */
fun moneyPurpose(currency: CurrencyCode, usdRate: Rational): DepositUsdcPurpose.Money =
    DepositUsdcPurpose.Money(currencyCode = currency.name, rate = usdRate.toString())

/**
 * The Money tab's payload for the wallet's currency. USD is exactly 1/1; any other currency's rate
 * is its per-dollar rate as a fraction. A rate that isn't finite and above zero, or whose fraction is
 * past signed 128 bits ([Rational.fromRate]), keeps the currency at a 1/1 placeholder: a deposit is
 * USDC at 1:1 and needs no rate to open, and the screen reads the rate again at Copy, pricing the bill
 * in the wallet's currency when the app then holds a usable one and in USD at 1:1 when it doesn't
 * (iOS `MoneyDepositBill.rate`).
 */
fun Rate.toMoneyPurpose(): DepositUsdcPurpose.Money {
    val usdRate = (if (currency == CurrencyCode.USD) Rational.parse("1") else Rational.fromRate(fx))
        ?: return DepositUsdcPurpose.Money(currencyCode = currency.name, rate = "1/1")
    return moneyPurpose(currency, usdRate)
}

/** The payload's currency, or null when the code is unknown. */
fun DepositUsdcPurpose.currencyOrNull(): CurrencyCode? = CurrencyCode.tryValueOf(currencyCode)

/** The payload's rate, or null when it isn't a positive fraction. */
fun DepositUsdcPurpose.usdRateOrNull(): Rational? = Rational.parseFraction(rate)
