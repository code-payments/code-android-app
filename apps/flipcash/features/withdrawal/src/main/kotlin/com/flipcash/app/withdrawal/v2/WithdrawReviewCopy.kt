package com.flipcash.app.withdrawal.v2

import android.content.res.Resources
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.financial.CurrencyCode
import com.flipcash.shared.payments.withdrawal.WithdrawalMoneyText
import com.flipcash.shared.payments.withdrawal.WithdrawalUsdc
import com.getcode.opencode.model.financial.Fiat

/** Amounts and rates as the review writes them. */
internal object WithdrawReviewCopy {
    /** [micros] of [currency] as the withdrawal screens write an amount. See [WithdrawalMoneyText.money]. */
    fun money(micros: Long, currency: CurrencyCode): String = WithdrawalMoneyText.money(micros, currency)

    /** [fiat] as [money] writes it. */
    fun money(fiat: Fiat): String = WithdrawalMoneyText.money(fiat)

    /** The sign a dollar-sign currency other than USD is written with. See [WithdrawalMoneyText.dollarPrefix]. */
    fun dollarPrefix(currency: CurrencyCode): String? = WithdrawalMoneyText.dollarPrefix(currency)

    /** [cents] of USDC as dollars, e.g. "$213.79". The caller adds " USDC" where the design does. */
    fun usdc(cents: Long): String = Fiat(WithdrawalUsdc.microsOf(cents), CurrencyCode.USD).formatted()

    /** 3.5c's difference of displayed USDC cents, written with an ASCII hyphen as drawn: "-$0.23". */
    fun signedDifference(drop: QuoteDrop): String {
        val diff = drop.differenceCents
        val sign = if (diff < 0) "-" else "+"
        return sign + usdc(kotlin.math.abs(diff))
    }

    /** `{rate}` in tray 3.8: basis points as a percentage, "1%" for 100. */
    fun rate(bps: Int): String {
        val whole = bps / 100
        val frac = bps % 100
        return when {
            frac == 0 -> "$whole%"
            frac % 10 == 0 -> "$whole.${frac / 10}%"
            else -> "$whole.${frac.toString().padStart(2, '0')}%"
        }
    }
}

/** Tray 3.8, opened from the "Conversion fees" row. Close is the tray's own; "OK" dismisses it. */
internal fun showConversionFeesTray(resources: Resources, rateBps: Int) {
    BottomBarManager.showInfo(
        title = resources.getString(R.string.withdrawV2_tray_fees_title),
        message = resources.getString(R.string.withdrawV2_tray_fees_body, WithdrawReviewCopy.rate(rateBps)),
        actions = listOf(BottomBarAction(text = resources.getString(R.string.withdrawV2_tray_ok))),
    )
}

/** Tray 2.10: the flat fee covers the whole [result] amount. Both figures name their currency. */
internal fun showFeeCoversAmountTray(
    string: (id: Int, args: Array<out Any>) -> String,
    result: WithdrawAmountResult,
    onChange: () -> Unit,
) {
    val currency = CurrencyCode.tryValueOf(result.currencyCode) ?: return
    val fee = WithdrawReviewCopy.money(result.flatFeeMicros, currency)
    val amount = WithdrawReviewCopy.money(result.amountMicros, currency)
    BottomBarManager.showInfo(
        title = string(R.string.withdrawV2_tray_larger_title, emptyArray()),
        message = string(R.string.withdrawV2_tray_larger_body, arrayOf(fee, amount)),
        actions = listOf(
            BottomBarAction(
                text = string(R.string.withdrawV2_tray_larger_change, emptyArray()),
                onClick = onChange,
            ),
        ),
        showCancel = true,
    )
}
