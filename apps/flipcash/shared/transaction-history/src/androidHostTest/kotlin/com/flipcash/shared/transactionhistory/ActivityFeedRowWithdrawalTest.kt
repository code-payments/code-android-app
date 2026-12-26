package com.flipcash.shared.transactionhistory

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.transactionhistory.internal.TransactionItemMapper
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.util.resources.FakeResourceHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Instant

/**
 * The full history and the wallet's Recent list draw [ActivityFeedRow]. A withdrawal there reads as
 * it does in Money, from its swap's end; every other entry, converts included, keeps its own text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActivityFeedRowWithdrawalTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun item(
        settlement: WithdrawalSettlement?,
        leavesAsUsdc: Boolean = true,
        title: String = "Withdrew USDF",
        fee: Fiat? = null,
    ) = TransactionListItem(
        id = "0a0b",
        messageId = listOf<Byte>(10, 11),
        title = title,
        timestamp = Instant.fromEpochSeconds(1_700_000_000L),
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "-",
        amount = null,
        fee = fee,
        canCancel = false,
        settlement = settlement,
        leavesAsUsdc = leavesAsUsdc,
    )

    private fun show(entry: TransactionListItem) = composeRule.setContent {
        FlipcashPreview { ActivityFeedRow(item = entry) }
    }

    @Test
    fun `a pending withdrawal reads Withdrawal over Processing, not the server's text`() {
        show(item(WithdrawalSettlement.Pending))

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onAllNodesWithText("Processing · ", substring = true).assertCountEquals(1)
        composeRule.onNodeWithText("Withdrew USDF").assertDoesNotExist()
    }

    @Test
    fun `a failed withdrawal reads Withdrawal failed, with the time alone under it`() {
        show(item(WithdrawalSettlement.Failed))

        composeRule.onNodeWithText("Withdrawal failed").assertExists()
        composeRule.onAllNodesWithText("Processing", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("USDC on Solana", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a completed withdrawal that leaves as USDC names where it went`() {
        show(item(WithdrawalSettlement.Completed))
        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onAllNodesWithText("USDC on Solana · ", substring = true).assertCountEquals(1)
    }

    @Test
    fun `an unknown withdrawal is neither Processing nor failed`() {
        show(item(WithdrawalSettlement.Unknown))

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onAllNodesWithText("Processing", substring = true).assertCountEquals(0)
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
    }

    @Test
    fun `a withdrawal that left as another currency does not claim USDC`() {
        show(item(WithdrawalSettlement.Completed, leavesAsUsdc = false))

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onAllNodesWithText("USDC on Solana", substring = true).assertCountEquals(0)
    }

    @Test
    fun `an entry that is not a withdrawal keeps its own title`() {
        show(item(settlement = null, leavesAsUsdc = false, title = "Cash received"))

        composeRule.onNodeWithText("Cash received").assertExists()
        composeRule.onAllNodesWithText("Withdrawal", substring = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Processing", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a convert is not reclassified as a withdrawal`() {
        show(item(settlement = null, leavesAsUsdc = false, title = "Converted", fee = Fiat(0.25, CurrencyCode.USD)))

        composeRule.onNodeWithText("Converted").assertExists()
        composeRule.onAllNodesWithText("Withdrawal", substring = true).assertCountEquals(0)
    }

    @Test
    fun `a legacy entry with no settlement keeps the server's text`() {
        show(item(settlement = null, leavesAsUsdc = true, title = "Withdrew USDF"))

        composeRule.onNodeWithText("Withdrew USDF").assertExists()
        composeRule.onAllNodesWithText("USDC on Solana", substring = true).assertCountEquals(0)
    }

    /**
     * A withdrawal from before swap metadata existed has none, so the mapper reads its settlement from the
     * outer completed state. It is a withdrawal like any other, and reads as Money has always drawn it:
     * "Withdrawal" over "USDC on Solana", rather than the server's "Withdrew USDF".
     */
    @Test
    fun `a legacy withdrawal built by the mapper reads as a completed withdrawal`() {
        val usdf = LocalFiat(usdf = Fiat(20.0, CurrencyCode.USD), nativeAmount = Fiat(20.0, CurrencyCode.USD))
        val message = ActivityFeedMessageWithToken(
            ActivityFeedMessage(
                id = listOf<Byte>(1, 2, 3),
                text = "Withdrew USDF",
                amount = usdf,
                timestamp = Instant.fromEpochSeconds(1_700_000_000L),
                state = MessageState.COMPLETED,
                metadata = MessageMetadata.WithdrewCrypto(),
            ),
            token = null,
        ) to emptyMap<String, UserProfile>()
        val mapped = TransactionItemMapper(FakeResourceHelper()).map(message)

        assertEquals(WithdrawalSettlement.Completed, mapped.settlement)
        assertTrue(mapped.leavesAsUsdc)
        show(mapped)

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onAllNodesWithText("USDC on Solana · ", substring = true).assertCountEquals(1)
        composeRule.onNodeWithText("Withdrew USDF").assertDoesNotExist()
    }
}
