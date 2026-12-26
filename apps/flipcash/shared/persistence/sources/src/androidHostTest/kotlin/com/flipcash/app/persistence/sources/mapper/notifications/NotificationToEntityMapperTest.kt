package com.flipcash.app.persistence.sources.mapper.notifications

import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageSubstitution
import com.flipcash.app.core.feed.SwapState as MessageSwapState
import com.flipcash.services.models.SwapState
import com.flipcash.services.models.SwappedCryptoMetadata
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.PublicKey
import com.flipcash.services.models.BoostedReaction
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.NotificationState
import com.flipcash.services.models.RequestedPayment
import com.flipcash.services.models.Substitution
import com.getcode.opencode.model.core.ID
import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class NotificationToEntityMapperTest {

    private val mapper = SingleNotificationToEntityMapper(MetadataMapper())

    private fun notification(
        text: String,
        substitutions: List<Substitution> = emptyList(),
    ) = ActivityFeedNotification(
        id = listOf<Byte>(0x01, 0x02, 0x03),
        text = text,
        amount = null,
        timestamp = Instant.fromEpochSeconds(1700000000L),
        state = NotificationState.COMPLETED,
        metadata = NotificationMetadata.Unknown,
        textSubstitutions = substitutions,
    )

    @Test
    fun `persists the raw title template and the serialized substitutions`() {
        val userId: ID = listOf<Byte>(0x0A, 0x0B)
        val entity = mapper.map(
            notification(
                text = "Tipped {0}",
                substitutions = listOf(Substitution.UserId(fallback = "Sally", userId = userId)),
            )
        )

        // The template is stored raw — resolution happens live at display.
        assertEquals("Tipped {0}", entity.text)
        // Substitutions round-trip through the persisted JSON into core MessageSubstitutions.
        assertEquals(
            listOf(MessageSubstitution.UserId(fallback = "Sally", userId = userId)),
            MessageSubstitution.listFrom(entity.textSubstitutions),
        )
    }

    @Test
    fun `maps a phone substitution`() {
        val entity = mapper.map(
            notification(
                text = "{0} paid you",
                substitutions = listOf(Substitution.Phone(fallback = "Bob", phoneNumber = "+15551234567")),
            )
        )
        assertEquals(
            listOf(MessageSubstitution.Phone(fallback = "Bob", phoneNumber = "+15551234567")),
            MessageSubstitution.listFrom(entity.textSubstitutions),
        )
    }

    @Test
    fun `no substitutions leaves the column null`() {
        val entity = mapper.map(notification(text = "Deposited \$30.00"))
        assertEquals("Deposited \$30.00", entity.text)
        assertNull(entity.textSubstitutions)
    }

    // --- Boosted reaction persistence: the field rides the `metadata` JSON column. ---

    private val boost = BoostedReaction(
        chatId = ChatId(ByteArray(32) { (it + 5).toByte() }),
        messageId = 42L,
        emoji = Emoji("\uD83D\uDD25"),
    )

    private fun notification(metadata: NotificationMetadata) = ActivityFeedNotification(
        id = listOf<Byte>(0x01, 0x02, 0x03),
        text = "Sent",
        amount = null,
        timestamp = Instant.fromEpochSeconds(1700000000L),
        state = NotificationState.COMPLETED,
        metadata = metadata,
        textSubstitutions = emptyList(),
    )

    private fun roundTrip(metadata: NotificationMetadata): MessageMetadata? =
        MessageEntityToFeedMessageMapper().map(mapper.map(notification(metadata))).metadata

    @Test
    fun `P1 a sent boost reads back with the same chat, message and emoji`() {
        val read = roundTrip(
            NotificationMetadata.DirectlySentCrypto(userId = listOf<Byte>(0x0A), boostedReaction = boost)
        ) as MessageMetadata.DirectlySentCrypto

        assertEquals(boost, read.boostedReaction)
        assertEquals(boost.chatId, read.boostedReaction?.chatId)
        assertEquals(42L, read.boostedReaction?.messageId)
        assertEquals(Emoji("\uD83D\uDD25"), read.boostedReaction?.emoji)
    }

    @Test
    fun `P1 a received boost reads back with the same chat, message and emoji`() {
        val read = roundTrip(
            NotificationMetadata.ReceivedCrypto(userId = listOf<Byte>(0x0A), boostedReaction = boost)
        ) as MessageMetadata.ReceivedCrypto

        assertEquals(boost, read.boostedReaction)
    }

    @Test
    fun `P1 a split boost keeps its boost without a counterparty`() {
        val read = roundTrip(NotificationMetadata.DirectlySentCrypto(boostedReaction = boost))
            as MessageMetadata.DirectlySentCrypto

        assertNull(read.userId)
        assertEquals(boost, read.boostedReaction)
    }

    @Test
    fun `P2 a payment without a boost reads back null`() {
        val sent = roundTrip(NotificationMetadata.DirectlySentCrypto(userId = listOf<Byte>(0x0A)))
            as MessageMetadata.DirectlySentCrypto
        val received = roundTrip(NotificationMetadata.ReceivedCrypto(userId = listOf<Byte>(0x0A)))
            as MessageMetadata.ReceivedCrypto

        assertNull(sent.boostedReaction)
        assertNull(received.boostedReaction)
    }

    @Test
    fun `boost rows keep the class names MessageDao filters on`() {
        val json = mapper.map(
            notification(NotificationMetadata.ReceivedCrypto(boostedReaction = boost))
        ).metadata
        assertNotNull(json)
        assertEquals(true, json!!.contains("com.flipcash.app.core.feed.MessageMetadata.ReceivedCrypto"))
    }

    @Test
    fun `P3 metadata JSON written before the field existed decodes with no boost`() {
        val sentBefore =
            """{"type":"com.flipcash.app.core.feed.MessageMetadata.DirectlySentCrypto","userId":[10,11,12]}"""
        val receivedBefore =
            """{"type":"com.flipcash.app.core.feed.MessageMetadata.ReceivedCrypto","phoneNumber":"+15551234567"}"""

        val sent = MessageMetadata.from(sentBefore) as MessageMetadata.DirectlySentCrypto
        val received = MessageMetadata.from(receivedBefore) as MessageMetadata.ReceivedCrypto

        assertEquals(listOf<Byte>(10, 11, 12), sent.userId)
        assertNull(sent.boostedReaction)
        assertEquals("+15551234567", received.phoneNumber)
        assertNull(received.boostedReaction)
    }

    // --- Requested payment persistence: rides the same `metadata` JSON column. ---

    private val requested = RequestedPayment(
        chatId = ChatId(ByteArray(32) { (it + 9).toByte() }),
        paymentRequestId = List(16) { it.toByte() },
    )

    @Test
    fun `a sent payment of a requested share reads back with its chat and request`() {
        val read = roundTrip(
            NotificationMetadata.DirectlySentCrypto(userId = listOf<Byte>(0x0A), requestedPayment = requested)
        ) as MessageMetadata.DirectlySentCrypto

        assertEquals(requested, read.requestedPayment)
        assertNull(read.boostedReaction)
    }

    @Test
    fun `a received payment of a requested share reads back with its chat and request`() {
        val read = roundTrip(
            NotificationMetadata.ReceivedCrypto(userId = listOf<Byte>(0x0A), requestedPayment = requested)
        ) as MessageMetadata.ReceivedCrypto

        assertEquals(requested, read.requestedPayment)
    }

    @Test
    fun `a payment without a request reads back null`() {
        val read = roundTrip(NotificationMetadata.DirectlySentCrypto(userId = listOf<Byte>(0x0A)))
            as MessageMetadata.DirectlySentCrypto
        assertNull(read.requestedPayment)
    }

    // --- Withdrawal swap evidence: the persisted copy keeps unknown, absent and deprecated apart. ---

    private fun withdrawalSwap(state: SwapState) = SwappedCryptoMetadata(
        from = LocalFiat(usdf = Fiat(20.0, CurrencyCode.USD), nativeAmount = Fiat(20.0, CurrencyCode.USD)),
        toMint = PublicKey(ByteArray(32) { it.toByte() }.toList()),
        toAmount = null,
        fee = Fiat(0.5, CurrencyCode.USD),
        swapState = state,
    )

    @Test
    fun `a withdrawal keeps each swap state through persistence`() {
        val states = mapOf(
            SwapState.PENDING to MessageSwapState.PENDING,
            SwapState.FAILED to MessageSwapState.FAILED,
            SwapState.UNKNOWN to MessageSwapState.UNKNOWN,
            SwapState.SUCCEEDED to MessageSwapState.SUCCEEDED,
            SwapState.NONE to MessageSwapState.NONE,
        )
        states.forEach { (service, persisted) ->
            val read = roundTrip(NotificationMetadata.WithdrewCrypto(withdrawalSwap(service)))
                as MessageMetadata.WithdrewCrypto
            assertEquals("$service", persisted, read.swapMetadata?.swapState)
            assertEquals("$service", persisted, read.effectiveSwapState)
        }
    }

    @Test
    fun `a legacy withdrawal stays absent and an unreadable one stays unknown`() {
        val legacy = roundTrip(NotificationMetadata.WithdrewCrypto()) as MessageMetadata.WithdrewCrypto
        val unknown = roundTrip(NotificationMetadata.WithdrewCrypto(withdrawalSwap(SwapState.UNKNOWN)))
            as MessageMetadata.WithdrewCrypto

        assertNull(legacy.effectiveSwapState)
        assertEquals(MessageSwapState.UNKNOWN, unknown.effectiveSwapState)
    }

    @Test
    fun `a withdrawal with only the deprecated state keeps it`() {
        val read = roundTrip(NotificationMetadata.WithdrewCrypto(swapState = SwapState.FAILED))
            as MessageMetadata.WithdrewCrypto

        assertNull(read.swapMetadata)
        assertEquals(MessageSwapState.FAILED, read.swapState)
        assertEquals(MessageSwapState.FAILED, read.effectiveSwapState)
    }

    // --- Q49: whether the fee was carried, and an absent payout, survive the stored copy. ---

    private fun settledWithdrawal(toAmount: LocalFiat?, fee: Fiat = Fiat(0.5, CurrencyCode.USD)) = SwappedCryptoMetadata(
        from = LocalFiat(usdf = Fiat(20.0, CurrencyCode.USD), nativeAmount = Fiat(20.0, CurrencyCode.USD)),
        toMint = PublicKey(ByteArray(32) { it.toByte() }.toList()),
        toAmount = toAmount,
        fee = fee,
        swapState = SwapState.SUCCEEDED,
    )

    private fun stored(metadata: NotificationMetadata) = mapper.map(notification(metadata)).metadata!!

    @Test
    fun `an uncarried fee reads back uncarried, with the rest of the swap intact`() {
        val read = roundTrip(
            NotificationMetadata.WithdrewCrypto(settledWithdrawal(toAmount = null), feeCarried = false)
        ) as MessageMetadata.WithdrewCrypto

        assertEquals(false, read.feeCarried)
        assertNull(read.swapMetadata?.toAmount)
        assertEquals(MessageSwapState.SUCCEEDED, read.swapMetadata?.swapState)
        assertEquals(PublicKey(ByteArray(32) { it.toByte() }.toList()), read.swapMetadata?.toMint)
    }

    @Test
    fun `an explicit zero fee reads back carried and zero`() {
        val read = roundTrip(
            NotificationMetadata.WithdrewCrypto(
                settledWithdrawal(toAmount = null, fee = Fiat(0.0, CurrencyCode.USD)),
                feeCarried = true,
            )
        ) as MessageMetadata.WithdrewCrypto

        assertEquals(true, read.feeCarried)
        assertEquals(0L, read.swapMetadata?.fee?.quarks)
    }

    @Test
    fun `a stored withdrawal from before the fee evidence reads as carried`() {
        val legacyShape = Regex(",?\"feeCarried\":(true|false)")
            .replace(stored(NotificationMetadata.WithdrewCrypto(settledWithdrawal(toAmount = null), feeCarried = false)), "")

        val read = MessageMetadata.from(legacyShape) as MessageMetadata.WithdrewCrypto

        assertEquals(true, read.feeCarried)
        assertEquals(MessageSwapState.SUCCEEDED, read.swapMetadata?.swapState)
    }

    @Test
    fun `an executed amount reads back, and an absent one stays absent`() {
        val paid = LocalFiat(usdf = Fiat(19.5, CurrencyCode.USD), nativeAmount = Fiat(19.5, CurrencyCode.USD))

        val withPayout = roundTrip(NotificationMetadata.WithdrewCrypto(settledWithdrawal(toAmount = paid)))
            as MessageMetadata.WithdrewCrypto
        val without = roundTrip(NotificationMetadata.WithdrewCrypto(settledWithdrawal(toAmount = null)))
            as MessageMetadata.WithdrewCrypto

        assertEquals(19_500_000L, withPayout.swapMetadata?.toAmount?.underlyingTokenAmount?.quarks)
        assertNull(without.swapMetadata?.toAmount)
    }
}
