package com.flipcash.app.tokens

import com.flipcash.shared.tokens.R
import com.getcode.util.resources.ResourceHelper
import java.text.NumberFormat
import java.util.Locale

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

    override val noFee: String
        get() = resources.getString(R.string.label_collectionFundingNoFee)

    override fun fee(fee: String): String =
        resources.getString(R.string.label_collectionFundingFee, fee)

    override val noFees: String
        get() = resources.getString(R.string.label_collectionFundingNoFees)

    override fun inFees(fees: String): String =
        resources.getString(R.string.label_collectionFundingInFees, fees)

    override fun usesOf(amount: String, name: String, fee: String): String =
        resources.getString(R.string.label_collectionFundingUsesOf, amount, name, fee)

    override fun usesAll(name: String, fee: String): String =
        resources.getString(R.string.label_collectionFundingUsesAll, name, fee)

    override fun usesOtherBalances(count: Int, fees: String): String =
        resources.getQuantityString(R.plurals.label_collectionFundingUsesOtherBalances, count, grouped(count.toLong()), fees)

    override fun railAdds(rail: String, amount: String): String =
        resources.getString(R.string.label_collectionFundingRailAdds, rail, amount)

    override fun railAddsMinimum(rail: String, amount: String): String =
        resources.getString(R.string.label_collectionFundingRailAddsMinimum, rail, amount)

    // The words are English whatever the locale, so the count picks the form, not the locale's
    // plural rules: Russian calls 21 "one", which would read "21 dollar".
    override fun spokenDollars(count: Long): String = resources.getString(
        if (count == 1L) R.string.label_collectionSpokenOneDollar else R.string.label_collectionSpokenDollars,
        grouped(count),
    )

    override fun spokenCents(count: Long): String = resources.getString(
        if (count == 1L) R.string.label_collectionSpokenOneCent else R.string.label_collectionSpokenCents,
        grouped(count),
    )

    override fun spokenAbout(amount: String): String =
        resources.getString(R.string.label_collectionSpokenAbout, amount)

    override fun spokenLessThan(amount: String): String =
        resources.getString(R.string.label_collectionSpokenLessThan, amount)

    override val spokenNoFee: String
        get() = resources.getString(R.string.label_collectionSpokenNoFee)

    override fun spokenFee(fee: String): String =
        resources.getString(R.string.label_collectionSpokenFee, fee)

    override val spokenNoFees: String
        get() = resources.getString(R.string.label_collectionSpokenNoFees)

    override fun spokenInFees(fees: String): String =
        resources.getString(R.string.label_collectionSpokenInFees, fees)

    override fun spokenUsesOf(amount: String, name: String, fee: String): String =
        resources.getString(R.string.label_collectionSpokenUsesOf, amount, name, fee)

    override fun spokenUsesAll(name: String, fee: String): String =
        resources.getString(R.string.label_collectionSpokenUsesAll, name, fee)

    override fun spokenUsesOtherBalances(count: Int, fees: String): String =
        resources.getQuantityString(R.plurals.label_collectionSpokenUsesOtherBalances, count, grouped(count.toLong()), fees)

    override fun spokenRailAdds(rail: String, amount: String): String =
        resources.getString(R.string.label_collectionSpokenRailAdds, rail, amount)

    override fun spokenRailAddsMinimum(rail: String, amount: String): String =
        resources.getString(R.string.label_collectionSpokenRailAddsMinimum, rail, amount)

    override fun spokenShortBy(shortfall: String): String =
        resources.getString(R.string.label_collectionSpokenShortBy, shortfall)

    private companion object {
        /**
         * Counts reach the strings already formatted, grouped the way the vectors' English reads
         * them ("1,250 dollars"), so the device locale can't change the digits the screen reader
         * hears. iOS formats them with `en_US` too.
         */
        fun grouped(count: Long): String = NumberFormat.getIntegerInstance(Locale.US).format(count)
    }
}
