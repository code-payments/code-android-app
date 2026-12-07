package com.flipcash.app.tokens

import com.flipcash.shared.tokens.R
import com.getcode.util.resources.ResourceHelper

/** [UsdcDepositStrings] read from the app's string resources. */
class ResourceUsdcDepositStrings(
    private val resources: ResourceHelper,
) : UsdcDepositStrings {
    override val neededLabel: String
        get() = resources.getString(R.string.label_depositUsdcNeeded)

    override val suggestedLabel: String
        get() = resources.getString(R.string.label_depositUsdcSuggested)

    override fun cardAmount(amount: String): String =
        resources.getString(R.string.label_depositUsdcCardAmount, amount)

    override fun includesPriceChanges(buffer: String): String =
        resources.getString(R.string.label_depositUsdcIncludesPrice, buffer)

    override fun includesFeesAndPriceChanges(fees: String, buffer: String): String =
        resources.getString(R.string.label_depositUsdcIncludesFeesAndPrice, fees, buffer)

    override fun balanceAdd(have: String, add: String): String =
        resources.getString(R.string.label_depositUsdcBalanceAdd, have, add)

    override fun balanceFees(have: String, fees: String): String =
        resources.getString(R.string.label_depositUsdcBalanceFees, have, fees)

    override fun balanceAddAndFees(have: String, add: String, fees: String): String =
        resources.getString(R.string.label_depositUsdcBalanceAddFees, have, add, fees)
}
