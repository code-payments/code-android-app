package com.flipcash.shared.transactionhistory

import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.core.feed.SwapState
import com.flipcash.app.core.feed.SwappedCryptoMetadata
import com.flipcash.services.user.UserManager
import com.flipcash.shared.transactionhistory.internal.TransactionItemMapper
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.every
import io.mockk.mockk
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A token's own history draws its own rows, but a withdrawal in it must read as it does in Money:
 * the same settlement, the same destination, the same Details entry. [ActivityFeedCoordinator.withdrawalRowOf]
 * is what that list asks, so it must answer from the one mapper the Money rows use and only for
 * withdrawals.
 */
class WithdrawalRowOfTest {

    private val coordinator = ActivityFeedCoordinator(
        activityFeedController = mockk(relaxed = true),
        dataSource = mockk(relaxed = true),
        mapper = mockk(relaxed = true),
        userManager = mockk { every { state } returns MutableStateFlow(UserManager.State()) },
        tokenProvider = mockk(relaxed = true),
        transactionItemMapper = TransactionItemMapper(FakeResourceHelper()),
        transactionDetailsMapper = mockk(relaxed = true),
        userProfiles = mockk(relaxed = true),
        profileController = mockk(relaxed = true),
        chats = mockk(relaxed = true),
    )

    private fun fiat(v: Double, mint: Mint = Mint.usdf) = LocalFiat(
        usdf = Fiat(v, CurrencyCode.USD),
        nativeAmount = Fiat(v, CurrencyCode.USD),
        mint = mint,
    )

    private fun swap(state: SwapState, to: Mint = Mint.usdc) = SwappedCryptoMetadata(
        from = fiat(20.0),
        toMint = PublicKey(to.bytes),
        toAmount = if (state == SwapState.SUCCEEDED) fiat(19.5, to) else null,
        fee = Fiat(0.5, CurrencyCode.USD),
        swapState = state,
    )

    private val id = listOf<Byte>(9, 8, 7)

    private fun entry(
        metadata: MessageMetadata?,
        state: MessageState = MessageState.COMPLETED,
        amount: LocalFiat? = fiat(20.0),
    ) = ActivityFeedMessageWithToken(
        message = ActivityFeedMessage(
            id = id,
            text = "Withdrew",
            amount = amount,
            timestamp = Instant.fromEpochSeconds(1_700_000_000L),
            state = state,
            metadata = metadata,
        ),
        token = null,
    )

    @Test
    fun `a withdrawal whose swap is still on its way is a pending row`() {
        val row = coordinator.withdrawalRowOf(entry(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING))))

        assertNotNull(row)
        assertEquals(WithdrawalSettlement.Pending, row!!.settlement)
    }

    @Test
    fun `a withdrawal whose swap failed is a failed row`() {
        val row = coordinator.withdrawalRowOf(entry(MessageMetadata.WithdrewCrypto(swap(SwapState.FAILED))))

        assertEquals(WithdrawalSettlement.Failed, row?.settlement)
    }

    @Test
    fun `a settled withdrawal that left as USDC says so`() {
        val row = coordinator.withdrawalRowOf(entry(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED))))

        assertEquals(WithdrawalSettlement.Completed, row?.settlement)
        assertTrue(row!!.leavesAsUsdc)
    }

    @Test
    fun `a withdrawal row opens the withdrawal's own Details`() {
        val row = coordinator.withdrawalRowOf(entry(MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED))))

        assertEquals(id, row?.messageId)
    }

    @Test
    fun `a withdrawal with no explicit amount still reads as a withdrawal`() {
        val row = coordinator.withdrawalRowOf(
            entry(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING)), amount = null)
        )

        assertEquals(WithdrawalSettlement.Pending, row?.settlement)
        assertNull(row?.amount)
    }

    @Test
    fun `an entry that is not a withdrawal has no withdrawal row`() {
        assertNull(coordinator.withdrawalRowOf(entry(MessageMetadata.DepositedCrypto)))
        assertNull(coordinator.withdrawalRowOf(entry(MessageMetadata.DirectlySentCrypto())))
        assertNull(coordinator.withdrawalRowOf(entry(null)))
    }

    @Test
    fun `a convert is not given a withdrawal row though it carries swap metadata`() {
        val row = coordinator.withdrawalRowOf(entry(MessageMetadata.SwappedCrypto(swap(SwapState.SUCCEEDED))))

        assertNull(row)
    }

    @Test
    fun `a withdrawal with no amount is not on a token's history, so the list never offers it`() {
        val message = entry(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING)), amount = null).message

        assertFalse(message.involves(Mint.usdf))
        assertFalse(message.involves(Mint.usdc))
    }

    @Test
    fun `a withdrawal with an amount is on the source token's history`() {
        val message = entry(MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING))).message

        assertTrue(message.involves(Mint.usdf))
    }
}
