package com.flipcash.services.internal.network.extensions

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.NewDmCollectionRequest
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import org.junit.Test
import kotlin.test.assertEquals

class DmNativeAmountTest {

    private fun usd(cents: Long) = Fiat(quarks = cents * 10_000, currencyCode = CurrencyCode.USD)

    @Test
    fun `every cent amount from 0_01 to 1000_00 is sent as exactly the typed value`() {
        for (cents in 1L..100_000L) {
            val typed = "${cents / 100}.${(cents % 100).toString().padStart(2, '0')}".toDouble()
            assertEquals(typed, usd(cents).asWholeMinorUnitsNativeAmount(), "cents=$cents")
        }
    }

    @Test
    fun `2_01 is not sent as 2_009999`() {
        assertEquals(2.01, usd(201).asWholeMinorUnitsNativeAmount())
    }

    @Test
    fun `half a cent rounds up`() {
        val tenAndHalfACent = Fiat(quarks = 10_005_000, currencyCode = CurrencyCode.USD)
        assertEquals(10.01, tenAndHalfACent.asWholeMinorUnitsNativeAmount())
    }

    @Test
    fun `just under half a cent rounds down`() {
        val under = Fiat(quarks = 10_004_999, currencyCode = CurrencyCode.USD)
        assertEquals(10.0, under.asWholeMinorUnitsNativeAmount())
    }

    @Test
    fun `a zero-decimal currency is sent as whole units`() {
        assertEquals(1235.0, Fiat(quarks = 1_234_500_000, currencyCode = CurrencyCode.JPY).asWholeMinorUnitsNativeAmount())
        assertEquals(1234.0, Fiat(quarks = 1_234_000_000, currencyCode = CurrencyCode.JPY).asWholeMinorUnitsNativeAmount())
    }

    @Test
    fun `a three-decimal currency keeps its third decimal`() {
        for (mills in 1L..5_000L) {
            val typed = "${mills / 1000}.${(mills % 1000).toString().padStart(3, '0')}".toDouble()
            val amount = Fiat(quarks = mills * 1_000, currencyCode = CurrencyCode.KWD)
            assertEquals(typed, amount.asWholeMinorUnitsNativeAmount(), "mills=$mills")
        }
        assertEquals(1.235, Fiat(quarks = 1_234_500, currencyCode = CurrencyCode.KWD).asWholeMinorUnitsNativeAmount())
    }

    @Test
    fun `the dm create request carries the exact amount`() {
        val request = NewDmCollectionRequest(ChatId(ByteArray(32) { 3 }), usd(201)).asDmPaymentRequest()
        assertEquals(2.01, request.collection.fixed.nativeAmount)
        assertEquals("usd", request.collection.currency)
    }

    @Test
    fun `a currency whose fraction digits fall outside 0 to 6 still converts`() {
        // fractionDigits throws for a non-ISO code such as BTC, which a DM never asks in.
        CurrencyCode.entries.filter { runCatching { it.fractionDigits }.isSuccess }.forEach { code ->
            val sent = Fiat(quarks = 5_000_000, currencyCode = code).asWholeMinorUnitsNativeAmount()
            assertEquals(5.0, sent, "currency=$code")
        }
    }
}
