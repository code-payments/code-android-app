package com.flipcash.shared.transactionhistory

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.flipcash.app.theme.FlipcashPreview
import kotlinx.datetime.TimeZone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * A withdrawal in the feed reads its swap's end in Money's Recent Activity, not the outer
 * notification's: the server worded that one when the debit landed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoneyWithdrawalRowTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.fromEpochSeconds(1_700_000_000L)

    private fun item(
        settlement: WithdrawalSettlement?,
        id: String = "0a0b",
        title: String = "Withdrew USDF",
        leavesAsUsdc: Boolean = false,
    ) = TransactionListItem(
        id = id,
        messageId = listOf<Byte>(10, 11),
        title = title,
        timestamp = now,
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "-",
        amount = null,
        fee = null,
        canCancel = false,
        settlement = settlement,
        leavesAsUsdc = leavesAsUsdc,
    )

    /** [age] is how long ago the entry was sent; an hour keeps it clear of the "Just now" minute. */
    private fun row(
        settlement: WithdrawalSettlement?,
        leavesAsUsdc: Boolean = false,
        age: Duration = 1.hours,
    ) = composeRule.setContent {
        FlipcashPreview {
            MoneyActivityRow(
                item(settlement, leavesAsUsdc = leavesAsUsdc),
                now = now + age,
                timeZone = TimeZone.UTC,
            )
        }
    }

    @Test
    fun `a pending swap reads Withdrawal over Processing, though the outer entry completed`() {
        row(WithdrawalSettlement.Pending, leavesAsUsdc = true)

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onNodeWithText("Processing · Today").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Today").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrew USDF").assertDoesNotExist()
    }

    @Test
    fun `a failed swap reads Withdrawal failed`() {
        row(WithdrawalSettlement.Failed, leavesAsUsdc = true)

        composeRule.onNodeWithText("Withdrawal failed").assertExists()
        composeRule.onNodeWithText("Withdrew USDF").assertDoesNotExist()
        composeRule.onNodeWithText("Processing · Today").assertDoesNotExist()
        composeRule.onNodeWithText("USDC on Solana · Today").assertDoesNotExist()
    }

    @Test
    fun `a completed swap that leaves as USDC reads Withdrawal over USDC on Solana`() {
        row(WithdrawalSettlement.Completed, leavesAsUsdc = true)

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Today").assertExists()
        composeRule.onNodeWithText("Withdrew USDF").assertDoesNotExist()
        composeRule.onNodeWithText("Processing · Today").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
    }

    @Test
    fun `an entry that is not a withdrawal keeps its own title and the day alone`() {
        row(null)

        composeRule.onNodeWithText("Withdrew USDF").assertExists()
        composeRule.onNodeWithText("Today").assertExists()
        composeRule.onNodeWithText("Withdrawal").assertDoesNotExist()
        composeRule.onNodeWithText("Processing · Today").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
    }

}
