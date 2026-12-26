package com.flipcash.shared.transactionhistory

import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.core.feed.SwapState
import com.flipcash.app.core.feed.SwappedCryptoMetadata
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.transactionhistory.internal.TransactionDetailsMapper
import com.flipcash.shared.transactionhistory.internal.TransactionItemMapper
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.FakeResourceHelper
import kotlin.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A withdrawal's outer notification completes as soon as the account is debited; the swap to the
 * destination mint settles afterwards. The row and the screen it opens must read the swap, not the
 * outer state, and must agree with each other.
 *
 * Each case feeds a *completed* outer notification through both mappers and asserts what the row
 * says, what Details says, and which optional values appear.
 */
class WithdrawalSettlementTest {

    private val resources = FakeResourceHelper()
    private val detailsMapper = TransactionDetailsMapper(resources)
    private val itemMapper = TransactionItemMapper(resources)
    private val profiles = emptyMap<String, UserProfile>()

    private val destination = PublicKey.fromBase58("11111111111111111111111111111111")
    private val sent = fiat(20.0)
    private val received = fiat(19.5)
    private val fee = Fiat(0.5, CurrencyCode.USD)

    private fun fiat(v: Double) =
        LocalFiat(usdf = Fiat(v, CurrencyCode.USD), nativeAmount = Fiat(v, CurrencyCode.USD))

    private fun swap(state: SwapState, toAmount: LocalFiat? = null) = SwappedCryptoMetadata(
        from = sent,
        toMint = destination,
        toAmount = toAmount,
        fee = fee,
        swapState = state,
    )

    private fun message(
        metadata: MessageMetadata.WithdrewCrypto,
        state: MessageState = MessageState.COMPLETED,
    ) = ActivityFeedMessageWithToken(
        ActivityFeedMessage(
            id = listOf<Byte>(1, 2, 3),
            text = "Withdrew",
            amount = sent,
            timestamp = Instant.fromEpochSeconds(1700000000L),
            state = state,
            metadata = metadata,
        ),
        token = null,
    ) to profiles

    private class Reading(
        val status: TransactionStatus,
        val received: Fiat?,
        val fee: Fiat?,
        val settlement: WithdrawalSettlement?,
        val rowFee: Fiat?,
    )

    private fun read(metadata: MessageMetadata.WithdrewCrypto, state: MessageState = MessageState.COMPLETED): Reading {
        val input = message(metadata, state)
        val details = detailsMapper.map(input)
        val item = itemMapper.map(input)
        return Reading(details.status, details.received, details.fee, item.settlement, item.fee)
    }

    @Test
    fun `pending swap behind a completed notification is pending, not completed`() {
        val r = read(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING)))

        assertEquals("details status", TransactionStatus.Pending, r.status)
        assertEquals("row settlement", WithdrawalSettlement.Pending, r.settlement)
        assertNull("no Amount sent before the swap settles", r.received)
        assertEquals("fee is shown whatever the status", fee, r.fee)
        assertNull("a row fee would draw the row as a convert", r.rowFee)
    }

    @Test
    fun `failed swap behind a completed notification is failed`() {
        val r = read(MessageMetadata.WithdrewCrypto(swap(SwapState.FAILED)))

        assertEquals(TransactionStatus.Failed, r.status)
        assertEquals(WithdrawalSettlement.Failed, r.settlement)
        assertNull(r.received)
        assertEquals(fee, r.fee)
        assertNull(r.rowFee)
    }

    @Test
    fun `unknown swap is never read as completed`() {
        val r = read(MessageMetadata.WithdrewCrypto(swap(SwapState.UNKNOWN)))

        assertEquals(TransactionStatus.Unknown, r.status)
        assertEquals(WithdrawalSettlement.Unknown, r.settlement)
        assertNull(r.received)
        assertEquals(fee, r.fee)
        assertNull(r.rowFee)
    }

    @Test
    fun `confirmed swap completes and shows what was sent`() {
        val r = read(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, toAmount = received)))

        assertEquals(TransactionStatus.Completed, r.status)
        assertEquals(WithdrawalSettlement.Completed, r.settlement)
        assertEquals(Fiat(19.5, CurrencyCode.USD), r.received)
        assertEquals(fee, r.fee)
        assertNull(r.rowFee)
    }

    @Test
    fun `confirmed swap without a destination amount completes without Amount sent`() {
        val r = read(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED, toAmount = null)))

        assertEquals(TransactionStatus.Completed, r.status)
        assertNull(r.received)
    }

    @Test
    fun `legacy withdrawal without swap metadata keeps the notification state`() {
        val completed = read(MessageMetadata.WithdrewCrypto())
        assertEquals(TransactionStatus.Completed, completed.status)
        assertEquals(WithdrawalSettlement.Completed, completed.settlement)
        assertNull(completed.received)
        assertNull(completed.fee)
        assertNull(completed.rowFee)

        val pending = read(MessageMetadata.WithdrewCrypto(), state = MessageState.PENDING)
        assertEquals(TransactionStatus.Pending, pending.status)
        assertEquals(WithdrawalSettlement.Pending, pending.settlement)
    }

    @Test
    fun `a pending outer notification stays pending even when the swap reads unknown`() {
        val r = read(MessageMetadata.WithdrewCrypto(swap(SwapState.UNKNOWN)), state = MessageState.PENDING)

        assertEquals(TransactionStatus.Pending, r.status)
        assertEquals(WithdrawalSettlement.Pending, r.settlement)
    }
}
