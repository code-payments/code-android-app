package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.PricingVectors.objects
import com.flipcash.shared.payments.withdrawal.PricingVectors.strings
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The `hold_cases` of the shared `withdraw-v2-balance-wait.json`, worked through [WithdrawalCreditLag]: which sales
 * are counted, the Dollars they should have brought in, whether the swipe is held, and which records go. A case whose
 * balances could not be read (`refused`) or whose swipe sells nothing (`not_evaluated`) never reaches the hold; the
 * authorizer's tests ([WithdrawalCreditLagWiringTest]) pin both. A sale of an installed build is built the way production reads it.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalCreditLagVectorsTest {

    private val fixture: JSONObject by lazy {
        JSONObject(
            javaClass.classLoader!!.getResourceAsStream("withdraw-v2-balance-wait.json")!!.bufferedReader().use { it.readText() },
        )
    }

    /** An integer in the case, or null when it is missing or not an integer (a fraction is not one). */
    private fun JSONObject.integer(key: String): Long? = when (val value = opt(key)) {
        is Int -> value.toLong()
        is Long -> value
        is java.math.BigInteger -> value.takeIf { it.bitLength() < 64 }?.toLong()
        else -> null
    }

    private fun sale(json: JSONObject, proven: Boolean = json.optBoolean("proven"), void: Boolean = json.optBoolean("void")) =
        WithdrawalLagSale(
            id = json.getString("id"),
            finalizedAtMs = json.integer("finalized_at_ms"),
            dollarsBefore = json.integer("dollars_before"),
            expectedDelivered = json.integer("expected_delivered"),
            proven = proven,
            void = void,
        )

    /** The sales of a case; the one an installed build stored (the void one with no figures) is built as production reads it. */
    private fun sales(case: JSONObject): List<WithdrawalLagSale> {
        val listed = case.getJSONArray("sales").objects()
        val stored = case.optJSONObject("stored_as") ?: return listed.map(::sale)
        val installed = listed.single { it.optBoolean("void") && !it.has("expected_delivered") }
        val id = installed.getString("id")
        val row = stored.optJSONObject("android_4c41cbe06e_held_row")?.let {
            WithdrawalCreditLag.fromHeldRow(id, it.getLong("releasedAtMillis"))
        } ?: checkNotNull(stored.optJSONObject("android_4c41cbe06e_kept_attempt")) { "unknown stored_as in ${case.getString("name")}" }
            .let { WithdrawalCreditLag.fromKeptAttempt(id, it.integer("startedAtMillis")) }
        return listed.map { if (it === installed) row else sale(it) }
    }

    @Test
    fun `every hold case is decided as the vectors say`() {
        val cases = fixture.getJSONArray("hold_cases").objects()
        assertEquals(98, cases.size, "hold_cases changed; refresh the count")
        val outcomes = mutableMapOf<String, Int>()
        var withSend = 0
        for (case in cases) {
            val name = case.getString("name")
            val expected = case.getJSONObject("expected")
            val outcome = expected.getString("outcome")
            outcomes.merge(outcome, 1, Int::plus)
            if (outcome == "refused" || outcome == "not_evaluated") continue

            val kept = sales(case)
            val now = case.getLong("now_ms")
            val reading = WithdrawalCreditLag.evaluate(now, case.getJSONObject("reading").integer("dollars") ?: 0L, kept)
            assertEquals(outcome == "hold", reading.hold, "$name hold")
            assertEquals(expected.getJSONArray("counted").strings(), reading.counted, "$name counted")
            assertEquals(expected.getJSONArray("window_open").strings(), reading.windowOpen, "$name window open")
            assertEquals(expected.getBoolean("marks_counted_sales_proven"), reading.provenNow, "$name proven now")
            assertEquals(expected.integer("expected_dollars"), reading.expectedDollars, "$name expected dollars")
            val ages = expected.getJSONObject("ages_ms")
            assertEquals(ages.keys().asSequence().toSet(), reading.ages.keys, "$name aged sales")
            for ((id, age) in reading.ages) assertEquals(ages.integer(id), age, "$name age of $id")
            assertEquals(expected.getJSONArray("deleted").strings().toSet(), reading.deleted.toSet(), "$name deleted")

            // What is kept is what was neither deleted nor proven.
            val gone = reading.deleted.toSet() + if (reading.provenNow) reading.counted else emptyList()
            assertEquals(
                kept.filter { it.id !in gone && !it.proven }.map { it.id },
                reading.next.map { it.id },
                "$name records kept",
            )

            case.optJSONObject("send")?.let { send ->
                withSend++
                // The listed sales are the records after the send; before it none of them was marked.
                val before = kept.map { it.copy(proven = false, void = false) }
                val sent = WithdrawalCreditLag.atSend(send.getLong("at_ms"), send.getLong("funded_dollars"), before)
                assertEquals(send.getJSONArray("counted").strings(), sent.counted, "$name counted at the send")
                assertEquals(send.integer("expected_dollars"), sent.expectedDollars, "$name expected dollars at the send")
                assertEquals(send.getString("marks_counted_sales") == "proven", sent.proven, "$name marks at the send")
                // A counted sale the send did not prove is kept, marked void; every other sale is dropped.
                assertEquals(
                    kept.filter { it.id in sent.counted && it.void }.map { it.copy(proven = false) },
                    sent.next,
                    "$name records after the send",
                )
            }
        }
        assertEquals(mapOf("hold" to 60, "release" to 36, "refused" to 1, "not_evaluated" to 1), outcomes)
        assertEquals(4, withSend)
    }

    @Test
    fun `a sale finalized exactly a window ago no longer holds, one a millisecond sooner does`() {
        val sale = WithdrawalLagSale("a", finalizedAtMs = 0, dollarsBefore = 4_000_000, expectedDelivered = 5_000_000)
        assertTrue(WithdrawalCreditLag.evaluate(59_999, 4_000_000, listOf(sale)).hold)
        assertEquals(false, WithdrawalCreditLag.evaluate(60_000, 4_000_000, listOf(sale)).hold)
        assertNotNull(WithdrawalCreditLag.evaluate(60_000, 4_000_000, listOf(sale)).expectedDollars)
    }
}
