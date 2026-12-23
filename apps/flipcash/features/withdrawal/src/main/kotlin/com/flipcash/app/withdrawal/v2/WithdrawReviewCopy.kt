package com.flipcash.app.withdrawal.v2

import android.content.res.Resources
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat

/** Amounts and rates as the review writes them. */
internal object WithdrawReviewCopy {
    /** [micros] in [currencyCode] with the app's amount formatting, e.g. "$9.73". */
    fun money(micros: Long, currencyCode: String): String =
        Fiat(micros, CurrencyCode.tryValueOf(currencyCode) ?: CurrencyCode.USD).formatted()

    /** 3.5c's difference, written with an ASCII hyphen as drawn: "-$0.23". */
    fun signedDifference(drop: QuoteDrop, currencyCode: String): String {
        val diff = drop.differenceMicros
        val sign = if (diff < 0) "-" else "+"
        return sign + money(kotlin.math.abs(diff), currencyCode)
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
