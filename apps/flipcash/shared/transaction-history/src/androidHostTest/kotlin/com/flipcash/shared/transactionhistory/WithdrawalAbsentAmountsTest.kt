package com.flipcash.shared.transactionhistory

import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.persistence.sources.mapper.notifications.MessageEntityToFeedMessageMapper
import com.flipcash.app.persistence.sources.mapper.notifications.MetadataMapper
import com.flipcash.app.persistence.sources.mapper.notifications.SingleNotificationToEntityMapper
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.NotificationState
import com.flipcash.services.models.SwapState
import com.flipcash.services.models.SwappedCryptoMetadata
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.transactionhistory.internal.TransactionDetailsMapper
import com.flipcash.shared.transactionhistory.internal.TransactionItemMapper
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.FakeResourceHelper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * The Fee and Amount sent rows show only when the feed entry carries the value. The services mapper
 * is internal, so this half starts at the notification it produces (from the proto, in
 * `ActivityFeedMessageMapperTest`) and follows it through persistence and reload to the row and to
 * Details: an unset or unreadable fee and an unreadable executed payout stay absent at every hop,
 * and an explicit zero fee stays a zero fee.
 */
class WithdrawalAbsentAmountsTest {

    private val resources = FakeResourceHelper()
    private val toEntity = SingleNotificationToEntityMapper(MetadataMapper())
    private val toMessage = MessageEntityToFeedMessageMapper()
    private val itemMapper = TransactionItemMapper(resources)
    private val detailsMapper = TransactionDetailsMapper(resources)

    private val destination = PublicKey.fromBase58("11111111111111111111111111111111")

    private fun usd(v: Double) =
        LocalFiat(usdf = Fiat(v, CurrencyCode.USD), nativeAmount = Fiat(v, CurrencyCode.USD))

    private fun notification(
        swapState: SwapState,
        payout: LocalFiat?,
        fee: Fiat,
        feeCarried: Boolean,
        outer: NotificationState = NotificationState.COMPLETED,
    ) = ActivityFeedNotification(
        id = listOf<Byte>(1, 2, 3),
        text = "Withdrew",
        amount = usd(20.0),
        timestamp = Instant.fromEpochSeconds(1700000000L),
        state = outer,
        metadata = NotificationMetadata.WithdrewCrypto(
            swapMetadata = SwappedCryptoMetadata(
                from = usd(20.0),
                toMint = destination,
                toAmount = payout,
                fee = fee,
                swapState = swapState,
            ),
            feeCarried = feeCarried,
        ),
    )

    private fun read(n: ActivityFeedNotification): Pair<TransactionListItem, TransactionDetails> {
        val message = toMessage.map(toEntity.map(n))
        val input = ActivityFeedMessageWithToken(message, token = null) to emptyMap<String, UserProfile>()
        return itemMapper.map(input) to detailsMapper.map(input)
    }

    @Test
    fun `an uncarried fee stays out of Details beside a carried payout, and the rest survives`() {
        val (item, details) = read(
            notification(SwapState.SUCCEEDED, payout = usd(19.5), fee = Fiat(0.0, CurrencyCode.USD), feeCarried = false),
        )

        assertNull(details.fee)
        assertEquals(19.5, assertNotNull(details.received).decimalValue, 0.001)
        assertEquals(TransactionStatus.Completed, details.status)
        assertNotNull(details.amount)
        assertEquals(WithdrawalSettlement.Completed, item.settlement)
    }

    @Test
    fun `an explicit zero fee stays a zero fee in Details`() {
        val (_, details) = read(
            notification(SwapState.SUCCEEDED, payout = usd(19.5), fee = Fiat(0.0, CurrencyCode.USD), feeCarried = true),
        )

        assertEquals(0L, assertNotNull(details.fee).quarks)
    }

    @Test
    fun `a settled withdrawal with no executed amount shows no payout and keeps its status and amount`() {
        val (item, details) = read(
            notification(SwapState.SUCCEEDED, payout = null, fee = Fiat(0.5, CurrencyCode.USD), feeCarried = true),
        )

        assertNull(details.received)
        assertEquals(0.5, assertNotNull(details.fee).decimalValue, 0.001)
        assertEquals(TransactionStatus.Completed, details.status)
        assertNotNull(details.amount)
        assertEquals(WithdrawalSettlement.Completed, item.settlement)
    }

    @Test
    fun `a pending, failed or unknown withdrawal never shows a payout, even one the entry carries`() {
        for (state in listOf(SwapState.PENDING, SwapState.FAILED, SwapState.UNKNOWN)) {
            val (_, details) = read(notification(state, payout = usd(19.5), fee = Fiat(0.5, CurrencyCode.USD), feeCarried = true))

            assertNull(details.received, "$state")
        }
    }
}
