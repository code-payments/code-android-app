package com.flipcash.app.transactions.internal.components

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.shared.transactionhistory.TransactionAvatar
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.flipcash.shared.transactionhistory.WithdrawalSettlement
import com.getcode.opencode.compose.ExchangeStub
import com.getcode.opencode.compose.LocalExchange
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.PublicKey
import kotlin.test.assertEquals
import kotlin.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A token's history draws its own rows. A withdrawal in it reads as it does in Money (the shared
 * title and status, not the server's "Withdrew") and opens its Details whether or not the
 * transaction-details flag is on; every other entry keeps its own text, the flag-gated expansion
 * and the cancel prompt.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedItemSummaryWithdrawalTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val twenty = LocalFiat(
        usdf = Fiat(20.0, CurrencyCode.USD),
        nativeAmount = Fiat(20.0, CurrencyCode.USD),
    )

    private fun message(text: String, metadata: MessageMetadata) = ActivityFeedMessage(
        id = listOf<Byte>(1, 2, 3),
        text = text,
        amount = twenty,
        timestamp = Instant.fromEpochSeconds(1_700_000_000L),
        state = MessageState.COMPLETED,
        metadata = metadata,
    )

    private fun withdrawalRow(
        settlement: WithdrawalSettlement,
        leavesAsUsdc: Boolean = true,
    ) = TransactionListItem(
        id = "010203",
        messageId = listOf<Byte>(1, 2, 3),
        title = "Withdrew USDF",
        timestamp = Instant.fromEpochSeconds(1_700_000_000L),
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "-",
        amount = twenty,
        fee = null,
        canCancel = false,
        settlement = settlement,
        leavesAsUsdc = leavesAsUsdc,
    )

    private class Taps {
        var details = 0
        var cancel = 0
        var withdrawal = 0
    }

    private fun show(
        message: ActivityFeedMessage,
        taps: Taps,
        canViewDetails: Boolean,
        withdrawal: TransactionListItem? = null,
    ) = composeRule.setContent {
        FlipcashPreview {
            CompositionLocalProvider(
                LocalExchange provides ExchangeStub(providedRates = rates, context = LocalContext.current)
            ) {
                FeedItemSummary(
                    message = message,
                    canViewDetails = canViewDetails,
                    onViewDetails = { taps.details++ },
                    onCancel = { taps.cancel++ },
                    withdrawal = withdrawal,
                    onOpenWithdrawal = { taps.withdrawal++ },
                )
            }
        }
    }

    private val withdrew = message("Withdrew USDF", MessageMetadata.WithdrewCrypto())

    @Test
    fun `a pending withdrawal reads Withdrawal over Processing, not the server's text`() {
        show(withdrew, Taps(), canViewDetails = false, withdrawal = withdrawalRow(WithdrawalSettlement.Pending))

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onAllNodesWithText("Processing · ", substring = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("Withdrew USDF").assertCountEquals(0)
    }

    @Test
    fun `a failed withdrawal reads Withdrawal failed with no status lead`() {
        show(withdrew, Taps(), canViewDetails = false, withdrawal = withdrawalRow(WithdrawalSettlement.Failed))

        composeRule.onNodeWithText("Withdrawal failed").assertExists()
        composeRule.onAllNodesWithText("Processing", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a completed withdrawal that left as USDC names where it went`() {
        show(withdrew, Taps(), canViewDetails = false, withdrawal = withdrawalRow(WithdrawalSettlement.Completed))

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onAllNodesWithText("USDC on Solana · ", substring = true).assertCountEquals(1)
    }

    @Test
    fun `tapping a withdrawal opens its Details with the details flag off`() {
        val taps = Taps()
        show(withdrew, taps, canViewDetails = false, withdrawal = withdrawalRow(WithdrawalSettlement.Pending))

        composeRule.onNodeWithText("Withdrawal").performClick()

        assertEquals(1, taps.withdrawal)
        assertEquals(0, taps.details)
        assertEquals(0, taps.cancel)
    }

    @Test
    fun `tapping a withdrawal opens its Details, not the expansion, with the details flag on`() {
        val taps = Taps()
        show(withdrew, taps, canViewDetails = true, withdrawal = withdrawalRow(WithdrawalSettlement.Completed))

        composeRule.onNodeWithText("Withdrawal").performClick()

        assertEquals(1, taps.withdrawal)
        assertEquals(0, taps.details)
    }

    @Test
    fun `an entry that is not a withdrawal keeps its own text`() {
        show(message("Gave", MessageMetadata.DirectlySentCrypto()), Taps(), canViewDetails = true)

        composeRule.onNodeWithText("Gave").assertExists()
        composeRule.onAllNodesWithText("Withdrawal", substring = true).assertCountEquals(0)
    }

    @Test
    fun `an entry that is not a withdrawal still expands with the details flag on`() {
        val taps = Taps()
        show(message("Gave", MessageMetadata.DirectlySentCrypto()), taps, canViewDetails = true)

        composeRule.onNodeWithText("Gave").performClick()

        assertEquals(1, taps.details)
        assertEquals(0, taps.withdrawal)
        assertEquals(0, taps.cancel)
    }

    @Test
    fun `an entry that is not a withdrawal does nothing on tap with the details flag off`() {
        val taps = Taps()
        show(message("Gave", MessageMetadata.DirectlySentCrypto()), taps, canViewDetails = false)

        composeRule.onNodeWithText("Gave").performClick()

        assertEquals(0, taps.details + taps.cancel + taps.withdrawal)
    }

    @Test
    fun `a cancellable send still asks to cancel with the details flag off`() {
        val taps = Taps()
        val creator = PublicKey.fromBase58("11111111111111111111111111111111")
        show(
            message("Sent", MessageMetadata.IndirectlySentCrypto(creator = creator, canCancel = true)),
            taps,
            canViewDetails = false,
        )

        composeRule.onNodeWithText("Sent").performClick()

        assertEquals(1, taps.cancel)
        assertEquals(0, taps.withdrawal)
        assertEquals(0, taps.details)
    }
}
