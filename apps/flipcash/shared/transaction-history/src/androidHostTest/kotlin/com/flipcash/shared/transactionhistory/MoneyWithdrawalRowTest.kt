package com.flipcash.shared.transactionhistory

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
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

    private fun show(
        vararg entries: TransactionListItem,
        processing: ProcessingWithdrawal? = null,
    ) = composeRule.setContent {
        FlipcashPreview {
            MoneyActivitySection(
                transactions = entries.toList(),
                showEmpty = true,
                onItemClick = {},
                processing = processing,
            )
        }
    }

    private fun row(settlement: WithdrawalSettlement?, leavesAsUsdc: Boolean = false) = composeRule.setContent {
        FlipcashPreview {
            MoneyActivityRow(item(settlement, leavesAsUsdc = leavesAsUsdc), now = now, timeZone = TimeZone.UTC)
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
    fun `a completed swap that left as another currency does not claim USDC`() {
        row(WithdrawalSettlement.Completed, leavesAsUsdc = false)

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onNodeWithText("Today").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Today").assertDoesNotExist()
    }

    @Test
    fun `an unknown swap is neither Processing nor failed`() {
        row(WithdrawalSettlement.Unknown, leavesAsUsdc = true)

        composeRule.onNodeWithText("Withdrawal").assertExists()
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

    @Test
    fun `a failed withdrawal in the feed is listed in Money's recent activity`() {
        show(item(WithdrawalSettlement.Failed))

        composeRule.onNodeWithText("Withdrawal failed").assertExists()
        composeRule.onNodeWithText("No activity yet").assertDoesNotExist()
    }

    /**
     * Pins today's behaviour, not the wanted one: a local unresolved withdrawal carries no id that
     * the feed shares (its `authorization.id` names the client-side review, the feed's id is the
     * server's notification id), so Money cannot tell that the two are one withdrawal. Matching on
     * amount or time is the only way to merge them, and that is how an unrelated withdrawal of the
     * same amount would get hidden. Both rows show, and an unrelated feed entry is never dropped.
     */
    @Test
    fun `an unresolved local withdrawal and a pending feed entry both show, with an unrelated entry kept`() {
        show(
            item(WithdrawalSettlement.Pending),
            item(null, id = "0c0d", title = "Cash received"),
            processing = ProcessingWithdrawal(amount = null, startedAt = null),
        )

        // The section reads the real clock, so the feed row's day is a date, not "Today".
        composeRule.onNodeWithText("Processing").assertExists()
        composeRule.onAllNodesWithText("Processing · ", substring = true).assertCountEquals(1)
        // The local record and the feed entry each read "Withdrawal".
        composeRule.onAllNodesWithText("Withdrawal").assertCountEquals(2)
        composeRule.onNodeWithText("Cash received").assertExists()
    }

    @Test
    fun `an unresolved local withdrawal with no readable time shows no date`() {
        show(processing = ProcessingWithdrawal(amount = null, startedAt = null))

        composeRule.onNodeWithText("Processing").assertExists()
        composeRule.onNodeWithText("No activity yet").assertDoesNotExist()
    }
}
