package com.flipcash.shared.payments.withdrawal

import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.PublicKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * B9: a kept attempt written under Option B carries the `amount_includes_fees` tag; one with no tag was written by an
 * earlier build and is read as it was; a record that reads as neither fails closed, which the store reports as
 * unreadable so nothing is sold or sent from it and nothing replaces it.
 */
class WithdrawalRecordTermsTest {

    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })

    private fun authorization(
        amountMicros: Long = 10_000_000,
        sendMicros: Long = 9_940_000,
        feeMicros: Long = 250_000,
        terms: WithdrawalTerms = WithdrawalTerms.AmountIncludesFees,
        amountUsdMicros: Long = amountMicros,
    ) = WithdrawalAuthorization(
        id = "review-1",
        account = "account",
        currency = CurrencyCode.USD,
        amountMicros = amountMicros,
        fx = 1.0,
        grossUsdMicros = sendMicros,
        feeUsdMicros = feeMicros,
        dollarsUsdMicros = sendMicros,
        sells = emptyList(),
        destination = destination,
        destinationOwner = destinationOwner,
        terms = terms,
        amountUsdMicros = amountUsdMicros,
    )

    private fun attempt(authorization: WithdrawalAuthorization) =
        WithdrawalAttempt(startedAtMillis = 1_700_000_000_000L, authorization = authorization)

    private fun authorizationRow(text: String) = text.lines().single { it.startsWith("authorization=") }

    @Test
    fun `an attempt written now carries the tag and reads back tagged`() {
        val text = WithdrawalCodec.encode(attempt(authorization()))
        assertEquals("amount_includes_fees", authorizationRow(text).substringAfter('=').split('|').last())
        assertEquals(WithdrawalTerms.AmountIncludesFees, WithdrawalCodec.attempt(text).authorization.terms)
    }

    @Test
    fun `an untagged attempt reads as untagged and is written back the same way`() {
        val kept = attempt(authorization(terms = WithdrawalTerms.Untagged))
        val text = WithdrawalCodec.encode(kept)
        assertEquals(10, authorizationRow(text).substringAfter('=').split('|').size)
        assertEquals(WithdrawalTerms.Untagged, WithdrawalCodec.attempt(text).authorization.terms)
    }

    @Test
    fun `any other tag fails closed`() {
        val text = WithdrawalCodec.encode(attempt(authorization()))
            .replace("amount_includes_fees", "amount_plus_fees")
        assertFailsWith<IllegalArgumentException> { WithdrawalCodec.attempt(text) }
    }

    @Test
    fun `a tagged send above its amount fails closed`() {
        val text = WithdrawalCodec.encode(attempt(authorization(sendMicros = 10_000_001)))
        assertFailsWith<IllegalArgumentException> { WithdrawalCodec.attempt(text) }
    }

    @Test
    fun `a send equal to the amount reads, and one micro over fails whatever the display rate`() {
        val equal = WithdrawalCodec.encode(attempt(authorization(sendMicros = 10_000_000)))
        assertEquals(10_000_000, WithdrawalCodec.attempt(equal).authorization.grossUsdMicros)
        // Amount entered 14 CAD at 1.4: 10 USD, and the send must not pass it by even one micro.
        val over = WithdrawalCodec.encode(attempt(authorization(amountMicros = 14_000_000, sendMicros = 10_000_001, amountUsdMicros = 10_000_000)))
        assertFailsWith<IllegalArgumentException> { WithdrawalCodec.attempt(over) }
    }

    @Test
    fun `a send at or under the flat fee fails closed whichever kind of record it is`() {
        for (terms in WithdrawalTerms.entries) {
            for (send in listOf(250_000L, 249_999L)) {
                val text = WithdrawalCodec.encode(attempt(authorization(sendMicros = send, terms = terms)))
                assertFailsWith<IllegalArgumentException>("$terms $send") { WithdrawalCodec.attempt(text) }
            }
        }
    }

    @Test
    fun `a send one micro over the flat fee still reads`() {
        val read = WithdrawalCodec.attempt(WithdrawalCodec.encode(attempt(authorization(sendMicros = 250_001))))
        assertEquals(250_001, read.authorization.grossUsdMicros)
        assertTrue(read.authorization.terms == WithdrawalTerms.AmountIncludesFees)
    }
}
