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

    private fun item(settlement: WithdrawalSettlement?) = TransactionListItem(
        id = "0a0b",
        messageId = listOf<Byte>(10, 11),
        title = "Withdrew USDF",
        timestamp = now,
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "-",
        amount = null,
        fee = null,
        canCancel = false,
        settlement = settlement,
    )

    private fun show(vararg entries: TransactionListItem) = composeRule.setContent {
        FlipcashPreview {
            MoneyActivitySection(
                transactions = entries.toList(),
                showEmpty = true,
                onItemClick = {},
                processing = null,
            )
        }
    }

    private fun row(settlement: WithdrawalSettlement?) = composeRule.setContent {
        FlipcashPreview { MoneyActivityRow(item(settlement), now = now, timeZone = TimeZone.UTC) }
    }

    @Test
    fun `a pending swap reads Processing under the day, though the outer entry completed`() {
        row(WithdrawalSettlement.Pending)

        composeRule.onNodeWithText("Processing · Today").assertExists()
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
    }

    @Test
    fun `a failed swap reads Withdrawal failed`() {
        row(WithdrawalSettlement.Failed)

        composeRule.onNodeWithText("Withdrawal failed").assertExists()
        composeRule.onNodeWithText("Withdrew USDF").assertDoesNotExist()
        composeRule.onNodeWithText("Processing · Today").assertDoesNotExist()
    }

    @Test
    fun `a completed swap keeps the entry's own title and the day alone`() {
        row(WithdrawalSettlement.Completed)

        composeRule.onNodeWithText("Withdrew USDF").assertExists()
        composeRule.onNodeWithText("Today").assertExists()
        composeRule.onNodeWithText("Processing · Today").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
    }

    @Test
    fun `an unknown swap is neither Processing nor failed`() {
        row(WithdrawalSettlement.Unknown)

        composeRule.onNodeWithText("Withdrew USDF").assertExists()
        composeRule.onNodeWithText("Today").assertExists()
        composeRule.onNodeWithText("Processing · Today").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
    }

    @Test
    fun `a legacy withdrawal with no swap keeps today's row`() {
        row(null)

        composeRule.onNodeWithText("Withdrew USDF").assertExists()
        composeRule.onNodeWithText("Today").assertExists()
        composeRule.onNodeWithText("Processing · Today").assertDoesNotExist()
        composeRule.onNodeWithText("Withdrawal failed").assertDoesNotExist()
    }

    @Test
    fun `a failed withdrawal in the feed is listed in Money's recent activity`() {
        show(item(WithdrawalSettlement.Failed))

        composeRule.onNodeWithText("Withdrawal failed").assertExists()
        composeRule.onNodeWithText("No activity yet").assertDoesNotExist()
    }
}
