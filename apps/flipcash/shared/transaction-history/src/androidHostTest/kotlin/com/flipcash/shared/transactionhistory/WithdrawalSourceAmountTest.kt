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
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.FakeResourceHelper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

/**
 * A withdrawal that arrives with no `payment_amount` carries its swap source as the notification
 * amount (the services mapper's fallback, covered from the proto in `ActivityFeedMessageMapperTest`).
 * That mapper is internal to `:services:flipcash`, so this half starts at the notification the
 * fallback produces and follows it through persistence to the row and to Details, asserting the
 * amount, mint and currency survive each hop. An absent amount stays absent.
 */
class WithdrawalSourceAmountTest {

    private val resources = FakeResourceHelper()
    private val toEntity = SingleNotificationToEntityMapper(MetadataMapper())
    private val toMessage = MessageEntityToFeedMessageMapper()
    private val itemMapper = TransactionItemMapper(resources)
    private val detailsMapper = TransactionDetailsMapper(resources)

    private val sourceMint = Mint(List<Byte>(32) { 5 })
    private val destination = PublicKey.fromBase58("11111111111111111111111111111111")

    private val source = LocalFiat(
        Fiat(5.0, CurrencyCode.USD),
        Fiat(4.6, CurrencyCode.EUR),
        Rate(fx = 0.92, currency = CurrencyCode.EUR),
        sourceMint,
    )

    private fun notification(amount: LocalFiat?) = ActivityFeedNotification(
        id = listOf<Byte>(1, 2, 3),
        text = "Withdrew",
        amount = amount,
        timestamp = Instant.fromEpochSeconds(1700000000L),
        state = NotificationState.PENDING,
        metadata = NotificationMetadata.WithdrewCrypto(
            swapMetadata = SwappedCryptoMetadata(
                from = source,
                toMint = destination,
                toAmount = null,
                fee = Fiat(0.1, CurrencyCode.USD),
                swapState = SwapState.PENDING,
            ),
        ),
    )

    private fun read(amount: LocalFiat?): Pair<TransactionListItem, TransactionDetails> {
        val message = toMessage.map(toEntity.map(notification(amount)))
        val input = ActivityFeedMessageWithToken(message, token = null) to emptyMap<String, UserProfile>()
        return itemMapper.map(input) to detailsMapper.map(input)
    }

    @Test
    fun `a source-only withdrawal keeps its amount, mint and currency on the row and in Details`() {
        val (item, details) = read(source)

        for (shown in listOf(item.amount, details.amount)) {
            assertNotNull(shown)
            assertEquals(5_000_000L, shown.underlyingTokenAmount.quarks)
            assertEquals(CurrencyCode.EUR, shown.nativeAmount.currencyCode)
            assertEquals(4.6, shown.nativeAmount.decimalValue, 0.01)
            assertEquals(sourceMint.base58(), shown.mint.base58())
        }
        assertEquals(WithdrawalSettlement.Pending, item.settlement)
    }

    @Test
    fun `a withdrawal with no amount at all shows none and does not fail`() {
        val (item, details) = read(null)

        assertNull(item.amount)
        assertNull(details.amount)
        assertEquals(WithdrawalSettlement.Pending, item.settlement)
    }
}
