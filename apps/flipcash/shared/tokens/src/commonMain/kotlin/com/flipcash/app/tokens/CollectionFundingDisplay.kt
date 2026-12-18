package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat

/**
 * How a collection payment's conversion fee reads, from the fee in micros. Fees are added up on
 * micros and rounded half-up to the minor unit for display only, so a fee of exactly half a cent
 * shows as "~$0.01".
 */
enum class ConversionFeeKind {
    /** Nothing converts: no fee line at all. */
    None,

    /** Something converts, at no fee: "no conversion fees" in the modal, nothing in the details. */
    Zero,

    /** Above 0 and under half the minor unit: "<$0.01". */
    UnderMinor,

    /** A whole number of minor units: "$0.04". */
    Exact,

    /** Anything else, rounded half-up: "~$0.02". */
    Approx,
}

fun conversionFeeKind(feeMicros: Long, conversion: Boolean, minorDigits: Int): ConversionFeeKind {
    val unit = minorUnitMicros(minorDigits)
    return when {
        !conversion -> ConversionFeeKind.None
        feeMicros == 0L -> ConversionFeeKind.Zero
        2 * feeMicros < unit -> ConversionFeeKind.UnderMinor
        feeMicros % unit == 0L -> ConversionFeeKind.Exact
        else -> ConversionFeeKind.Approx
    }
}

/** [micros] in whole minor units, rounded half-up: 9_505_000 is 951 cents. */
fun roundedMinorUnits(micros: Long, minorDigits: Int): Long =
    divideHalfUp(micros, minorUnitMicros(minorDigits))

/**
 * The strings a collection payment draws from a [CollectionFundingPlan]: the payment modal's short
 * line, add button and fee line, and the Payment Details rows. One formatter for every fee and
 * amount so they round the same way; `CollectionFundingVectorsTest` holds it to the vectors'
 * `display`, `fee_display` and `amount_display`.
 *
 * Every amount is rounded half-up to the minor unit in [Long] before [Fiat.formatted] renders it,
 * since rounding the `Double` would turn $9.505 into $9.50. The short line is the one exception: it
 * rounds the shortfall up, so it never reads less than is missing.
 *
 * @param topUpSourceName how the top-up is paid, as its sublabel names it: "Google Pay".
 * @param strings the text around each amount, from the app's string resources.
 */
class CollectionFundingFormatter(
    private val currency: CurrencyCode,
    private val minorDigits: Int,
    private val topUpSourceName: String,
    private val strings: CollectionFundingStrings,
) {

    /** [micros] rounded half-up to the minor unit: "$9.51" for 9_505_000. */
    fun amount(micros: Long): String = minorUnits(roundedMinorUnits(micros, minorDigits))

    /** [micros] rounded up to the minor unit, so a shortfall never reads less than is missing. */
    fun amountRoundedUp(micros: Long): String =
        minorUnits(ceilDiv(micros.coerceAtLeast(0), minorUnitMicros(minorDigits)))

    /** The modal's fee line, without the info affordance after it, or null when there is none. */
    fun modalFee(feeMicros: Long, conversion: Boolean): String? =
        when (conversionFeeKind(feeMicros, conversion, minorDigits)) {
            ConversionFeeKind.None -> null
            ConversionFeeKind.Zero -> strings.noConversionFees
            else -> strings.plusConversionFees(feeText(feeMicros))
        }

    /** The fee line under a sold currency in Payment Details, or null when it carries none. */
    fun feeSublabel(feeMicros: Long, conversion: Boolean): String? =
        when (conversionFeeKind(feeMicros, conversion, minorDigits)) {
            ConversionFeeKind.None, ConversionFeeKind.Zero -> null
            else -> strings.conversionFee(feeText(feeMicros))
        }

    /**
     * Everything the payment draws for [plan].
     *
     * @param amountMicros the collection's fixed amount, the one [plan] was made for.
     * @param nameOf a currency's display name from its id, held or not.
     */
    fun display(
        plan: CollectionFundingPlan,
        amountMicros: Long,
        nameOf: (String) -> String,
    ): CollectionFundingDisplay {
        val amount = amount(amountMicros)
        val short = plan.topUpMicros > 0
        val unit = minorUnitMicros(minorDigits)
        return CollectionFundingDisplay(
            shortBy = if (short) strings.shortBy(minorUnits(ceilDiv(plan.shortfallMicros, unit))) else null,
            addButton = if (short) strings.addAndPay(topUp = amount(plan.topUpMicros), amount = amount) else null,
            topUp = if (short) amount(plan.topUpMicros) else null,
            modalFee = modalFee(plan.totalFeeMicros, conversion = plan.legs.any { it.conversion }),
            details = PaymentDetailsDisplay(
                pay = PaymentDetailsRow(nameOf(plan.payingCurrency), amount),
                use = plan.paymentDetailsOrder().map { leg -> PaymentDetailsRow(nameOf(leg.source), amount(leg.soldMicros), sublabels(leg)) },
                total = PaymentDetailsRow(strings.total, amount(plan.legs.sumOf { it.soldMicros })),
            ),
        )
    }

    /** Dollars name where a top-up comes in, the balance first; a sold community currency its fee. */
    private fun sublabels(leg: FundingLeg): List<String> {
        val split = leg.dollarsSplit
        if (split != null) {
            if (split.fromTopUpMicros == 0L) return emptyList()
            return buildList {
                if (split.fromBalanceMicros > 0) add(strings.fromBalance(amount(split.fromBalanceMicros)))
                add(strings.fromTopUp(amount(split.fromTopUpMicros), topUpSourceName))
            }
        }
        return listOfNotNull(feeSublabel(leg.feeMicros, leg.conversion))
    }

    private fun feeText(feeMicros: Long): String = when (conversionFeeKind(feeMicros, true, minorDigits)) {
        ConversionFeeKind.UnderMinor -> strings.feeUnderMinor(minorUnits(1))
        ConversionFeeKind.Approx -> strings.feeApprox(amount(feeMicros))
        else -> amount(feeMicros)
    }

    private fun minorUnits(units: Long): String =
        Fiat(quarks = units * minorUnitMicros(minorDigits), currencyCode = currency)
            .formatted(Fiat.FormattingRule.Length(minorDigits))

    /**
     * The Pay tray's funding line for [plan]: which other balances pay and at what fee, what the rail
     * adds, the slot under it, and the short note; each also as the screen reader says it. Mirrors
     * iOS `CollectionFundingLine.init(plan:balances:…)`; `collection_funding.json`'s
     * `display.funding_line`, `slot`, `short_by`, `funding_spoken` and `short_spoken` pin it.
     *
     * - One other balance: "Uses $7.90 of your Dollars (no fee)". With a top-up, a balance the
     *   payment uses up reads "Uses all your Jeffy (~$0.04 fee)": Dollars when the plan takes every
     *   held micro, any other balance when what stays of it displays as zero.
     * - Two or more: "Uses 2 other balances (~$0.03 in fees)", the fees summed before rounding.
     * - A top-up: "Google Pay adds $7.90", or "…, the minimum" when it is exactly
     *   [minimumTopUpMicros]. Left out when nothing is held and the rail adds exactly [amountMicros],
     *   since the pay button then says it all.
     * - The short note "You’re $7.90 short", the shortfall rounded up, when a top-up is needed and
     *   something is held.
     *
     * Only US dollars are spelled out for the screen reader ("7 dollars 90 cents"); any other
     * currency reads its amounts as shown, with "~" said as "about" and "<" as "less than".
     *
     * @param amountMicros the collection's fixed amount, the one [plan] was made for.
     * @param balances the balances the plan was made from, for what each held before it.
     * @param minimumTopUpMicros the least the rail adds, as the plan was made with.
     * @param nameOf a currency's display name from its id.
     */
    fun fundingLine(
        plan: CollectionFundingPlan,
        amountMicros: Long,
        balances: List<FundingBalance>,
        minimumTopUpMicros: Long,
        nameOf: (String) -> String,
    ): CollectionFundingLine {
        val toppedUp = plan.topUpMicros > 0
        val nothingHeld = plan.shortfallMicros == amountMicros
        val held = balances.groupBy { it.id }.mapValues { (_, same) -> same.first().fiatMicros }

        // The balances other than the paying one. The Dollars leg (the one with a split) shows only
        // what the balance gives, since the top-up's part is the rail's line, and is used up only
        // when it takes every held micro. Any other balance is used up when what stays of it
        // displays as zero.
        val used = plan.legs.mapNotNull { leg ->
            if (leg.source == plan.payingCurrency) return@mapNotNull null
            val split = leg.dollarsSplit
            val micros: Long
            val drained: Boolean
            if (split != null) {
                micros = split.fromBalanceMicros
                drained = micros == (held[leg.source] ?: 0L)
            } else {
                micros = leg.soldMicros
                val left = (held[leg.source] ?: 0L) - micros
                drained = left >= 0 && roundedMinorUnits(left, minorDigits) == 0L
            }
            if (micros <= 0) null else UsedBalance(nameOf(leg.source), micros, leg.feeMicros, drained)
        }

        val lines = mutableListOf<String>()
        val spoken = mutableListOf<String>()
        val only = used.singleOrNull()
        if (only != null) {
            val usesAll = toppedUp && only.drained
            if (usesAll) {
                lines += strings.usesAll(only.name, feeWords(only.feeMicros, plural = false))
                spoken += strings.spokenUsesAll(only.name, spokenFeeWords(only.feeMicros, plural = false))
            } else {
                lines += strings.usesOf(amount(only.micros), only.name, feeWords(only.feeMicros, plural = false))
                spoken += strings.spokenUsesOf(said(only.micros), only.name, spokenFeeWords(only.feeMicros, plural = false))
            }
        } else if (used.size > 1) {
            val feeMicros = used.sumOf { it.feeMicros }
            lines += strings.usesOtherBalances(used.size, feeWords(feeMicros, plural = true))
            spoken += strings.spokenUsesOtherBalances(used.size, spokenFeeWords(feeMicros, plural = true))
        }

        if (toppedUp && !(nothingHeld && plan.topUpMicros == amountMicros)) {
            if (plan.topUpMicros == minimumTopUpMicros) {
                lines += strings.railAddsMinimum(topUpSourceName, amount(plan.topUpMicros))
                spoken += strings.spokenRailAddsMinimum(topUpSourceName, said(plan.topUpMicros))
            } else {
                lines += strings.railAdds(topUpSourceName, amount(plan.topUpMicros))
                spoken += strings.spokenRailAdds(topUpSourceName, said(plan.topUpMicros))
            }
        }

        val shortUnits = ceilDiv(plan.shortfallMicros, minorUnitMicros(minorDigits))
        val shows = toppedUp && !nothingHeld
        return CollectionFundingLine(
            lines = lines,
            slot = if (toppedUp) CollectionFundingSlot.PayButton else CollectionFundingSlot.SwipeToPay,
            shortBy = if (shows) strings.shortBy(minorUnits(shortUnits)) else null,
            spoken = spoken.joinToString(" "),
            shortSpoken = if (shows) strings.spokenShortBy(saidMinorUnits(shortUnits)) else null,
        )
    }

    /**
     * What paying in a currency costs, for its row in the Pay tray's currency menu: "no fee",
     * "~$0.51 fee", or "Google Pay adds $7.90" when [plan], made with that currency selected, needs a
     * top-up. Mirrors iOS `CollectionFundingLine.menuCost(plan:currency:)`.
     */
    fun menuCost(plan: CollectionFundingPlan): String =
        if (plan.topUpMicros > 0) {
            strings.railAdds(topUpSourceName, amount(plan.topUpMicros))
        } else {
            feeWords(plan.totalFeeMicros, plural = false)
        }

    /**
     * Each of [currencies]' [menuCost], by id, from a plan made with that currency selected and no
     * last-paid currency. The other parameters are [planCollectionFunding]'s.
     */
    fun menuCosts(
        currencies: List<String>,
        amountMicros: Long,
        minimumTopUpMicros: Long,
        dollarsId: String,
        balances: List<FundingBalance>,
    ): Map<String, String> = currencies.associateWith { id ->
        menuCost(
            planCollectionFunding(
                amountMicros = amountMicros,
                minorDigits = minorDigits,
                minTopUpMicros = minimumTopUpMicros,
                dollarsId = dollarsId,
                selected = id,
                lastPaid = null,
                balances = balances,
            ),
        )
    }

    private data class UsedBalance(val name: String, val micros: Long, val feeMicros: Long, val drained: Boolean)

    /**
     * [micros] as the screen reader says it, rounded half-up as [amount] shows it: "7 dollars 90
     * cents" in US dollars, else the shown text ("€7.90"). For the Pay tray's own spoken labels.
     */
    fun spoken(micros: Long): String = said(micros)

    /**
     * A conversion fee as the Pay tray's swipe label says it after "plus": "about 51 cents",
     * "3 cents" or "less than 1 cent"; null when it costs nothing. Mirrors iOS
     * `PaymentRequestPaySpoken.swipe`'s fee clause.
     */
    fun spokenConversionFee(feeMicros: Long): String? =
        when (conversionFeeKind(feeMicros, conversion = true, minorDigits)) {
            ConversionFeeKind.None, ConversionFeeKind.Zero -> null
            ConversionFeeKind.UnderMinor -> strings.spokenLessThan(saidMinorUnits(1))
            ConversionFeeKind.Approx -> strings.spokenAbout(said(feeMicros))
            ConversionFeeKind.Exact -> said(feeMicros)
        }

    /** Whether the screen reader hears amounts spelled out: US dollars in cents only. */
    private val spellsOut: Boolean get() = currency == CurrencyCode.USD && minorDigits == 2

    /** [micros] as the screen reader says it: spelled out in US dollars, else as shown. */
    private fun said(micros: Long): String = saidMinorUnits(roundedMinorUnits(micros, minorDigits))

    private fun saidMinorUnits(units: Long): String = if (spellsOut) spokenMoney(units) else minorUnits(units)

    /** US cents spelled out: "7 dollars 90 cents", "1 dollar", "51 cents"; "0 cents" only for zero. */
    internal fun spokenMoney(cents: Long): String {
        val parts = listOfNotNull(
            (cents / 100).takeIf { it != 0L }?.let(strings::spokenDollars),
            (cents % 100).takeIf { it != 0L }?.let(strings::spokenCents),
        )
        return if (parts.isEmpty()) strings.spokenCents(0) else parts.joinToString(" ")
    }

    /**
     * The fee inside a funding line's parentheses: "no fee", "<$0.01 fee", "$0.04 fee" or
     * "~$0.51 fee"; with [plural], "no fees" or "~$0.10 in fees". Funding-line legs all convert.
     */
    private fun feeWords(feeMicros: Long, plural: Boolean): String =
        when (conversionFeeKind(feeMicros, conversion = true, minorDigits)) {
            ConversionFeeKind.None, ConversionFeeKind.Zero -> if (plural) strings.noFees else strings.noFee
            else -> feeText(feeMicros).let { if (plural) strings.inFees(it) else strings.fee(it) }
        }

    /**
     * [feeWords] for the screen reader. In US dollars: "fee of about 2 cents", "no fee", "about 3
     * cents in fees". Otherwise the shown words with the symbol said: "about €0.03 fee".
     */
    private fun spokenFeeWords(feeMicros: Long, plural: Boolean): String {
        val kind = conversionFeeKind(feeMicros, conversion = true, minorDigits)
        if (kind == ConversionFeeKind.None || kind == ConversionFeeKind.Zero) {
            return if (plural) strings.spokenNoFees else strings.spokenNoFee
        }
        val saidFee = when (kind) {
            ConversionFeeKind.UnderMinor -> strings.spokenLessThan(saidMinorUnits(1))
            ConversionFeeKind.Approx -> strings.spokenAbout(said(feeMicros))
            else -> said(feeMicros)
        }
        return when {
            spellsOut && plural -> strings.spokenInFees(saidFee)
            spellsOut -> strings.spokenFee(saidFee)
            plural -> strings.inFees(saidFee)
            else -> strings.fee(saidFee)
        }
    }
}

/**
 * The text a [CollectionFundingFormatter] puts around its amounts. Android reads each from a string
 * resource, its format arguments in the order the vectors' English text has them.
 */
interface CollectionFundingStrings {
    /** "no conversion fees". */
    val noConversionFees: String

    /** "plus ~$0.02 of conversion fees", from the fee text. */
    fun plusConversionFees(fee: String): String

    /** "~$0.02 conversion fee", from the fee text. */
    fun conversionFee(fee: String): String

    /** "<$0.01", from one minor unit. */
    fun feeUnderMinor(minorUnit: String): String

    /** "~$0.02", from the fee rounded half-up. */
    fun feeApprox(fee: String): String

    /** "You’re $2.04 short", from the shortfall rounded up: the Pay tray's short note and the old pay sheet's short line. */
    fun shortBy(shortfall: String): String

    /** "Add $5.00 and Pay $11.00". */
    fun addAndPay(topUp: String, amount: String): String

    /** "Total". */
    val total: String

    /** "$6.00 from balance". */
    fun fromBalance(amount: String): String

    /** "$5.00 from Google Pay". */
    fun fromTopUp(amount: String, source: String): String

    // The Pay tray's funding line (vectors' `display.funding_line`). A fee reaches these as
    // [feeUnderMinor] / [feeApprox] / plain amount text, as the details' fee lines take it.

    /** "no fee", after one balance. */
    val noFee: String

    /** "~$0.51 fee", from the fee text. */
    fun fee(fee: String): String

    /** "no fees", after several balances. */
    val noFees: String

    /** "~$0.03 in fees", from the summed fee text. */
    fun inFees(fees: String): String

    /** "Uses $7.90 of your Jeffy (~$0.08 fee)", from the amount sold, the name and the fee part. */
    fun usesOf(amount: String, name: String, fee: String): String

    /** "Uses all your Jeffy (~$0.04 fee)", from the name and the fee part. */
    fun usesAll(name: String, fee: String): String

    /** "Uses 2 other balances (~$0.03 in fees)", from the count and the fees part. */
    fun usesOtherBalances(count: Int, fees: String): String

    /** "Google Pay adds $7.90", from the rail's name and the top-up. */
    fun railAdds(rail: String, amount: String): String

    /** "Google Pay adds $5.00, the minimum", from the rail's name and the top-up. */
    fun railAddsMinimum(rail: String, amount: String): String

    // The same line for the screen reader (`display.funding_spoken`), and the short note
    // (`display.short_spoken`). US dollar amounts reach these spelled out by [spokenDollars] and
    // [spokenCents]; any other currency as shown.

    /** "7 dollars", "1 dollar". */
    fun spokenDollars(count: Long): String

    /** "90 cents", "1 cent". */
    fun spokenCents(count: Long): String

    /** "about 2 cents", for a rounded fee. */
    fun spokenAbout(amount: String): String

    /** "less than 1 cent", for a fee under half the minor unit. */
    fun spokenLessThan(amount: String): String

    /** "no fee", after one balance. */
    val spokenNoFee: String

    /** "fee of about 2 cents", from the spoken fee. */
    fun spokenFee(fee: String): String

    /** "no fees", after several balances. */
    val spokenNoFees: String

    /** "about 3 cents in fees", from the spoken summed fee. */
    fun spokenInFees(fees: String): String

    /** "Uses 2 dollars 53 cents of your Jeffy, fee of about 3 cents." */
    fun spokenUsesOf(amount: String, name: String, fee: String): String

    /** "Uses all your Jeffy, fee of 2 cents." */
    fun spokenUsesAll(name: String, fee: String): String

    /** "Uses 2 other balances, about 3 cents in fees." */
    fun spokenUsesOtherBalances(count: Int, fees: String): String

    /** "Google Pay adds 7 dollars 90 cents." */
    fun spokenRailAdds(rail: String, amount: String): String

    /** "Google Pay adds 5 dollars, the minimum." */
    fun spokenRailAddsMinimum(rail: String, amount: String): String

    /** "You’re 7 dollars 90 cents short.", from the spoken shortfall rounded up. */
    fun spokenShortBy(shortfall: String): String
}

/**
 * The legs in Payment Details' "You’ll Use" order: the paying currency, then Dollars, then the
 * rest by amount sold, largest first. [CollectionFundingFormatter.display] lists its rows in this
 * order, so a caller can pair each row with its currency.
 */
fun CollectionFundingPlan.paymentDetailsOrder(): List<FundingLeg> {
    val (paying, others) = legs.partition { it.source == payingCurrency }
    val (dollars, rest) = others.partition { it.dollarsSplit != null }
    return paying + dollars + rest.sortedWith(compareByDescending<FundingLeg> { it.soldMicros }.thenBy { it.source })
}

data class CollectionFundingDisplay(
    /** "You’re $2.04 short", when the payment needs a top-up. */
    val shortBy: String?,
    /** "Add $5.00 and Pay $11.00", when the payment needs a top-up. */
    val addButton: String?,
    /** The top-up the Google Pay sheet charges, when there is one. */
    val topUp: String?,
    val modalFee: String?,
    val details: PaymentDetailsDisplay,
)

/** The Payment Details sheet: "You’ll Pay", "You’ll Use", then the total under a divider. */
data class PaymentDetailsDisplay(
    val pay: PaymentDetailsRow,
    val use: List<PaymentDetailsRow>,
    val total: PaymentDetailsRow,
)

data class PaymentDetailsRow(
    val name: String,
    val amount: String,
    val sublabels: List<String> = emptyList(),
)
