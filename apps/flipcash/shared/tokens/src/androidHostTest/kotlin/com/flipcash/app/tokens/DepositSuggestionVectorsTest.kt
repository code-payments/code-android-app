package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.util.resources.AndroidResources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * `deposit_suggestion.json`, a verbatim copy of the orchestrator's canonical
 * `test-vectors/deposit_suggestion.json`. A failure here is either a real regression or a
 * cross-platform decision that has to be made in the canonical fixture and re-synced, never a local
 * edit.
 *
 * Each case starts where the app does: the wire double's bits (`usd_rate_bits`) and the balances in
 * USD micros, which are converted to the rate's fraction and floored to the micro before the
 * planner runs. Request-currency values are integer micros and USDC values integer USDC micros; the
 * rule never touches a `Double`. The display strings are the en-US baseline and are written for USD
 * requests only. Every mismatch across a run is collected, so one failure lists every case that
 * disagrees.
 */
@RunWith(RobolectricTestRunner::class)
class DepositSuggestionVectorsTest {

    private val fixture: JsonObject = Json.parseToJsonElement(
        javaClass.getResourceAsStream("/deposit_suggestion.json")!!.bufferedReader().use { it.readText() },
    ).jsonObject

    private val resources = AndroidResources(RuntimeEnvironment.getApplication())

    @Test
    fun `the fixture loads its twenty-eight cases and the app's constants`() {
        val constants = fixture.obj("constants")
        assertEquals(UsdcDepositSuggestion.FX_BUFFER_BPS, constants.long("fx_buffer_bps"))
        assertEquals(UsdcDepositSuggestion.PRICE_BUFFER_BPS, constants.long("price_buffer_bps"))
        assertEquals(2, constants.int("usdc_minor_digits"))
        val cases = fixture.array("cases")
        assertEquals(28, cases.size, "deposit_suggestion.json case count")
        val names = cases.map { it.jsonObject.string("name") }
        val required = listOf(
            "fx-exact-cent", "usd-price-buffer-exact-cent", "usd-price-buffer-base-diverges",
            "wire-rate-shortest-decimal", "balance-floors-to-micro", "balance-floors-community",
            "unavailable-zero-rate", "unavailable-negative-rate", "unavailable-nan-rate", "unavailable-infinite-rate",
            "unavailable-negative-amount", "unavailable-usdc-over-64-bit", "unavailable-product-over-128-bit",
            "product-under-128-bit", "restatement-over-64-bit", "usd-already-covered",
        )
        assertTrue(names.containsAll(required), "missing ${required - names.toSet()}")
        val floats = cases.filter { it.jsonObject["expected"]?.jsonObject?.get("float_would_differ")?.jsonPrimitive?.contentOrNull == "true" }
        assertTrue(floats.size >= 2, "the fixture lost its float_would_differ cases")
    }

    @Test
    fun `every case suggests, lands and draws as the fixture says`() {
        val failures = mutableListOf<String>()
        var ran = 0
        for (element in fixture.array("cases")) {
            val case = element.jsonObject
            val name = case.string("name")
            val input = case.obj("input")
            val expected = case.obj("expected")

            val currency = CurrencyCode.tryValueOf(input.string("currency"))!!
            val minorDigits = input.int("minor_digits")
            val isUsd = currency == CurrencyCode.USD

            // The rate starts from the wire double's bits, as the app reads it.
            val bits = input.string("usd_rate_bits").toULong(16).toLong()
            val rate = Rational.fromBits(bits)
            failures.check(name, "usd_rate", input.stringOrNull("usd_rate")?.let { Rational.parse(it)?.toString() }, rate?.toString())

            // Balances start from USD micros and floor at the rate; a fiat_micros balance is taken as is.
            val balances = input.array("balances").map {
                val b = it.jsonObject
                val usd = b.longOrNull("usd_micros")
                val fiat = when {
                    usd != null && rate != null -> fiatMicrosFromUsd(usd, rate)
                    else -> b.longOrNull("fiat_micros")
                } ?: error("`$name`: balance ${b.string("id")} can't be valued")
                FundingBalance(b.string("id"), fiat, b.int("sell_fee_bps"))
            }
            expected["balances_fiat_micros"]?.jsonObject?.let { floored ->
                failures.check(name, "balances_fiat_micros", floored.mapValues { it.value.jsonPrimitive.long }, balances.associate { it.id to it.fiatMicros })
            }

            val quote = suggestUsdcDeposit(
                amountMicros = input.long("amount_micros"),
                minorDigits = minorDigits,
                isUsd = isUsd,
                usdRate = rate,
                selected = input.stringOrNull("selected"),
                lastPaid = input.stringOrNull("last_paid"),
                dollarsId = DOLLARS,
                balances = balances,
            )

            val available = expected.boolean("available")
            failures.check(name, "available", available, quote !is UsdcDepositQuote.Unavailable)
            if (!available) {
                failures.check(
                    name, "unavailable_reason",
                    expected.string("unavailable_reason"), (quote as? UsdcDepositQuote.Unavailable)?.reason?.wireName,
                )
                ran++
                continue
            }

            failures.check(name, "needed", expected.boolean("needed"), quote is UsdcDepositQuote.Suggested)
            val suggestion = (quote as? UsdcDepositQuote.Suggested)?.suggestion
            if (suggestion == null || rate == null) {
                ran++
                continue
            }

            failures.check(name, "have_minor", expected.long("have_minor"), suggestion.haveMinor)
            failures.check(name, "add_minor", expected.long("add_minor"), suggestion.addMinor)
            failures.check(name, "conversion_fees_minor", expected.long("conversion_fees_minor"), suggestion.conversionFeesMinor)
            failures.check(name, "price_buffer_micros", expected.long("price_buffer_micros"), suggestion.priceBufferMicros)
            failures.check(name, "usdc_micros", expected.long("usdc_micros"), suggestion.usdcMicros)
            failures.check(name, "has_community_legs", expected.boolean("has_community_legs"), suggestion.sellsCommunityCurrency)
            failures.check(name, "fx_buffer_applied", expected.boolean("fx_buffer_applied"), suggestion.fxBufferApplied)
            failures.check(
                name, "top_up_minor",
                expected.long("top_up_minor"), suggestion.addMinor + suggestion.conversionFeesMinor,
            )
            failures.check(
                name, "local_deposit_micros",
                expected.long("local_deposit_micros"),
                expected.long("top_up_minor") * minorUnitMicros(minorDigits) + suggestion.priceBufferMicros,
            )

            // A restatement past signed 64 bits leaves the suggestion standing and no bill: the three
            // restated figures are present and null.
            val landed = landedMicros(suggestion.usdcMicros, rate)
            val deposited = depositedMinor(suggestion.usdcMicros, rate, minorDigits)
            for (key in listOf("landed_micros", "deposited_minor", "after_deposit")) {
                failures.check(name, "$key is present", true, key in expected)
            }
            failures.check(name, "landed_micros", expected.longOrNull("landed_micros"), landed)
            failures.check(name, "deposited_minor", expected.longOrNull("deposited_minor"), deposited)
            val after = expected["after_deposit"]?.takeIf { it is JsonObject }?.jsonObject
            failures.check(name, "after_deposit is null exactly when the restatement is", landed == null, after == null)

            // After the deposit lands, the payment is payable with no top-up and loses what the fixture says.
            if (landed != null && after != null) {
                val dollarsHeld = balances.firstOrNull { it.id == DOLLARS }
                val landedBalances = if (dollarsHeld != null) {
                    balances.map { if (it.id == DOLLARS) it.copy(fiatMicros = it.fiatMicros + landed) else it }
                } else {
                    balances + FundingBalance(DOLLARS, landed, sellFeeBps = 0)
                }
                val plan = planCollectionFunding(
                    amountMicros = input.long("amount_micros"),
                    minorDigits = minorDigits,
                    minTopUpMicros = 0,
                    dollarsId = DOLLARS,
                    selected = input.stringOrNull("selected"),
                    lastPaid = input.stringOrNull("last_paid"),
                    balances = landedBalances,
                )
                failures.check(name, "after: payable without top-up", true, plan.payableWithoutTopUp)
                failures.check(name, "after: selected", after.string("selected"), plan.payingCurrency)
                failures.check(name, "after: total fee", after.long("total_fee_micros"), plan.totalFeeMicros)
                failures.check(name, "after: conversion", after.boolean("conversion"), plan.legs.any { it.conversion })
            }

            // Strings.
            val display = case["display"]?.jsonObject
            if (display == null) {
                if (landed != null) failures += "`$name`: a needed suggestion has no display"
            } else {
                val formatter = UsdcDepositSuggestionFormatter(currency, minorDigits, ResourceUsdcDepositStrings(resources))
                failures.check(name, "card_label", display.string("card_label"), formatter.cardLabel(suggestion))
                failures.check(name, "card_amount", display.string("card_amount"), formatter.cardAmount(suggestion))
                if (isUsd && deposited != null && after != null) {
                    failures.check(name, "sheet_balance_line", display.stringOrNull("sheet_balance_line"), formatter.balanceLine(suggestion))
                    failures.check(name, "includes", display.stringOrNull("includes"), formatter.includesLine(suggestion))
                    failures.check(name, "deposited", display.stringOrNull("deposited"), formatter.deposited(deposited))
                    val fundingFormatter = CollectionFundingFormatter(
                        currency = currency,
                        minorDigits = minorDigits,
                        topUpSourceName = "Google Pay",
                        strings = ResourceCollectionFundingStrings(resources),
                    )
                    val plan = planCollectionFunding(
                        amountMicros = input.long("amount_micros"),
                        minorDigits = minorDigits,
                        minTopUpMicros = 0,
                        dollarsId = DOLLARS,
                        selected = input.stringOrNull("selected"),
                        lastPaid = input.stringOrNull("last_paid"),
                        balances = balances.let { held ->
                            val dollars = held.firstOrNull { it.id == DOLLARS }
                            if (dollars != null) {
                                held.map { if (it.id == DOLLARS) it.copy(fiatMicros = it.fiatMicros + landed!!) else it }
                            } else {
                                held + FundingBalance(DOLLARS, landed!!, sellFeeBps = 0)
                            }
                        },
                    )
                    failures.check(
                        name, "swipe_fee",
                        display.stringOrNull("swipe_fee"),
                        fundingFormatter.modalFee(plan.totalFeeMicros, conversion = plan.legs.any { it.conversion }),
                    )
                }
            }
            ran++
        }

        println("deposit_suggestion: $ran of ${fixture.array("cases").size} cases ran")
        assertEquals(fixture.array("cases").size, ran)
        failures.assertNone()
    }

    private fun MutableList<String>.check(case: String, what: String, expected: Any?, actual: Any?) {
        if (expected != actual) add("`$case` $what:\n    expected $expected\n    actual   $actual")
    }

    private fun List<String>.assertNone() {
        if (isNotEmpty()) fail("$size mismatches:\n" + joinToString("\n"))
    }

    private companion object {
        const val DOLLARS = "dollars"

        fun JsonObject.obj(key: String): JsonObject = getValue(key).jsonObject
        fun JsonObject.array(key: String): JsonArray = getValue(key).jsonArray
        fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
        fun JsonObject.stringOrNull(key: String): String? = get(key)?.jsonPrimitive?.contentOrNull
        fun JsonObject.long(key: String): Long = getValue(key).jsonPrimitive.long
        fun JsonObject.longOrNull(key: String): Long? = get(key)?.jsonPrimitive?.longOrNull
        fun JsonObject.int(key: String): Int = getValue(key).jsonPrimitive.int
        fun JsonObject.boolean(key: String): Boolean = getValue(key).jsonPrimitive.boolean
    }
}
