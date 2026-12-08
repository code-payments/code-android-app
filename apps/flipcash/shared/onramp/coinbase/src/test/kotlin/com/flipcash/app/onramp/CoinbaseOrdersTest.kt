package com.flipcash.app.onramp

import com.coinbase.onramp.data.OnRampPaymentMethod
import com.coinbase.onramp.data.OnRampPurchaseResponse
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

class CoinbaseOrdersTest {

    private fun order(status: String, txHash: String? = null) = OnRampPurchaseResponse.Order(
        orderId = "order",
        paymentTotal = "5.00",
        paymentSubtotal = "5.00",
        paymentCurrency = "USD",
        paymentMethod = OnRampPaymentMethod.GUEST_CHECKOUT_GOOGLE_PAY,
        purchaseAmount = "5.00",
        purchaseCurrency = "USDC",
        fees = emptyList(),
        exchangeRate = "1",
        destinationAddress = "address",
        status = status,
        txHash = txHash,
        partnerUserRef = "ref",
        createdAt = Instant.fromEpochSeconds(0),
        updatedAt = Instant.fromEpochSeconds(0),
    )

    @Test
    fun `an order that failed, was cancelled, expired or declined without a hash ended without delivery`() {
        listOf("ONRAMP_ORDER_STATUS_FAILED", "ONRAMP_ORDER_STATUS_CANCELLED", "EXPIRED", "DECLINED").forEach {
            assertTrue(order(it).endedWithoutDelivery(), it)
        }
    }

    @Test
    fun `an order with a hash was delivered whatever its status says`() {
        assertFalse(order("ONRAMP_ORDER_STATUS_FAILED", txHash = "sig").endedWithoutDelivery())
    }

    @Test
    fun `an order still moving or completed has not ended without delivery`() {
        listOf("ONRAMP_ORDER_STATUS_PENDING_PAYMENT", "ONRAMP_ORDER_STATUS_PROCESSING", "ONRAMP_ORDER_STATUS_COMPLETED").forEach {
            assertFalse(order(it).endedWithoutDelivery(), it)
        }
    }
}
