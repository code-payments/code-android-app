package com.flipcash.shared.payments.withdrawal

import com.flipcash.shared.payments.withdrawal.PricingVectors.longOrNull
import com.flipcash.shared.payments.withdrawal.PricingVectors.objects
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.PublicKey
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The `attempt_cases` of the shared `withdraw_v2.json`, read as a kept attempt is: which rules the record was written
 * under, the send and net it keeps, and whether it reads at all.
 *
 * Four rows describe a record this app's format cannot hold, so they have no record to build: the net is never stored,
 * and an earlier build's record has no send field. [NOT_REPRESENTED] names them; the test fails if any other row is
 * left out, and `same_withdrawal` is not read, because a swipe is matched to a kept attempt by its review's id here,
 * not by comparing figures.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawalAttemptVectorsTest {

    @Test
    fun `every attempt is read as the vectors say`() {
        val cases = PricingVectors.fixture.getJSONArray("attempt_cases").objects()
        assertEquals(21, cases.size)
        val skipped = mutableListOf<String>()
        for (case in cases) {
            val name = case.getString("name")
            val kept = case.getJSONObject("input").getJSONObject("kept")
            val expected = case.getJSONObject("expected")
            if (name in NOT_REPRESENTED) {
                skipped += name
                continue
            }
            val read = runCatching { WithdrawalCodec.attempt(text(kept)) }
            if (expected.getBoolean("fail_closed")) {
                assertTrue(read.isFailure, "$name should fail closed")
                continue
            }
            val authorization = read.getOrElse { throw AssertionError("$name should read: $it", it) }.authorization
            val terms = when (expected.getString("terms_read")) {
                "amount_includes_fees" -> WithdrawalTerms.AmountIncludesFees
                "amount_is_the_send" -> WithdrawalTerms.Untagged
                else -> error("$name: unknown terms_read")
            }
            assertEquals(terms, authorization.terms, "$name terms")
            assertEquals(expected.getLong("kept_send_usdf_quarks"), authorization.grossUsdMicros, "$name send")
            assertEquals(expected.getLong("kept_signed_net_usdf_quarks"), authorization.netUsdMicros, "$name net")
        }
        assertEquals(NOT_REPRESENTED.toList(), skipped)
    }

    private fun text(kept: JSONObject): String {
        val tag = if (kept.isNull("terms")) null else kept.getString("terms")
        val amountQuarks = kept.getLong("amount_usdf_quarks")
        val amountMicros = kept.getLong("amount_micros")
        // An earlier build's record stores the amount as the send.
        val send = kept.longOrNull("send_usdf_quarks") ?: amountQuarks
        val known = WithdrawalTerms.entries.firstOrNull { it.tag == tag }
        val authorization = WithdrawalAuthorization(
            id = "review-1",
            account = "account",
            currency = CurrencyCode.valueOf(kept.getString("currency")),
            amountMicros = amountMicros,
            fx = amountMicros.toDouble() / amountQuarks,
            grossUsdMicros = send,
            feeUsdMicros = kept.getLong("withdrawal_fee_usdf_quarks"),
            dollarsUsdMicros = send,
            sells = emptyList(),
            destination = PublicKey(List(32) { 22 }),
            destinationOwner = PublicKey(List(32) { 21 }),
            terms = known ?: WithdrawalTerms.AmountIncludesFees,
            amountUsdMicros = amountQuarks,
        )
        val encoded = WithdrawalCodec.encode(WithdrawalAttempt(startedAtMillis = 1_700_000_000_000L, authorization = authorization))
        return if (known == null) encoded.replace(WithdrawalTerms.AmountIncludesFees.tag!!, tag!!) else encoded
    }

    private companion object {
        val NOT_REPRESENTED = setOf(
            "attempt-tagged-without-a-send",
            "attempt-tagged-net-is-not-send-less-fee",
            "attempt-untagged-net-is-not-amount-less-fee",
            "attempt-untagged-with-a-send-field",
        )
    }
}
