package com.flipcash.app.tokens

import com.flipcash.shared.tokens.R
import com.getcode.util.resources.ResourceHelper

/** [CollectionFundingStrings] read from the app's string resources. */
class ResourceCollectionFundingStrings(
    private val resources: ResourceHelper,
) : CollectionFundingStrings {
    override val noConversionFees: String
        get() = resources.getString(R.string.label_collectionNoConversionFees)

    override fun plusConversionFees(fee: String): String =
        resources.getString(R.string.label_collectionPlusConversionFees, fee)

    override fun conversionFee(fee: String): String =
        resources.getString(R.string.label_collectionConversionFee, fee)

    override fun feeUnderMinor(minorUnit: String): String =
        resources.getString(R.string.label_collectionFeeUnderMinor, minorUnit)

    override fun feeApprox(fee: String): String =
        resources.getString(R.string.label_collectionFeeApprox, fee)

    override fun shortBy(shortfall: String): String =
        resources.getString(R.string.title_collectionShortBy, shortfall)

    override fun addAndPay(topUp: String, amount: String): String =
        resources.getString(R.string.action_collectionAddAndPay, topUp, amount)

    override val total: String
        get() = resources.getString(R.string.label_paymentDetailsTotal)

    override fun fromBalance(amount: String): String =
        resources.getString(R.string.label_collectionFromBalance, amount)

    override fun fromTopUp(amount: String, source: String): String =
        resources.getString(R.string.label_collectionFromTopUp, amount, source)

    // Interface stubs: slice 4 adds the funding-line string resources and reads them here. Nothing
    // calls these until then.

    override val noFee: String get() = TODO(FUNDING_LINE_STUB)

    override fun fee(fee: String): String = TODO(FUNDING_LINE_STUB)

    override val noFees: String get() = TODO(FUNDING_LINE_STUB)

    override fun inFees(fees: String): String = TODO(FUNDING_LINE_STUB)

    override fun usesOf(amount: String, name: String, fee: String): String = TODO(FUNDING_LINE_STUB)

    override fun usesAll(name: String, fee: String): String = TODO(FUNDING_LINE_STUB)

    override fun usesOtherBalances(count: Int, fees: String): String = TODO(FUNDING_LINE_STUB)

    override fun railAdds(rail: String, amount: String): String = TODO(FUNDING_LINE_STUB)

    override fun railAddsMinimum(rail: String, amount: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenDollars(count: Long): String = TODO(FUNDING_LINE_STUB)

    override fun spokenCents(count: Long): String = TODO(FUNDING_LINE_STUB)

    override fun spokenAbout(amount: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenLessThan(amount: String): String = TODO(FUNDING_LINE_STUB)

    override val spokenNoFee: String get() = TODO(FUNDING_LINE_STUB)

    override fun spokenFee(fee: String): String = TODO(FUNDING_LINE_STUB)

    override val spokenNoFees: String get() = TODO(FUNDING_LINE_STUB)

    override fun spokenInFees(fees: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenUsesOf(amount: String, name: String, fee: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenUsesAll(name: String, fee: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenUsesOtherBalances(count: Int, fees: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenRailAdds(rail: String, amount: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenRailAddsMinimum(rail: String, amount: String): String = TODO(FUNDING_LINE_STUB)

    override fun spokenShortBy(shortfall: String): String = TODO(FUNDING_LINE_STUB)

    private companion object {
        const val FUNDING_LINE_STUB = "funding-line strings land in the funding display slice"
    }
}
