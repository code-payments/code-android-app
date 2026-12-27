package com.flipcash.shared.transactionhistory

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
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
import kotlin.time.Duration.Companion.seconds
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
    fun `a completed swap reads Just now at the moment it lands and 59 seconds on`() {
        composeRule.mainClock.autoAdvance = false
        row(WithdrawalSettlement.Completed, leavesAsUsdc = true, age = 59.seconds)

        composeRule.onNodeWithText("USDC on Solana · Just now").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Today").assertDoesNotExist()
    }

    @Test
    fun `a completed swap reads the day from 60 seconds on, not Just now`() {
        composeRule.mainClock.autoAdvance = false
        row(WithdrawalSettlement.Completed, leavesAsUsdc = true, age = 60.seconds)

        composeRule.onNodeWithText("USDC on Solana · Today").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Just now").assertDoesNotExist()
    }

    @Test
    fun `a row that reads Just now flips to the day once its minute ends, with no new data`() {
        composeRule.mainClock.autoAdvance = false
        row(WithdrawalSettlement.Completed, leavesAsUsdc = true, age = 0.seconds)
        composeRule.onNodeWithText("USDC on Solana · Just now").assertExists()

        composeRule.mainClock.advanceTimeBy(59_000)
        composeRule.onNodeWithText("USDC on Solana · Just now").assertExists()

        composeRule.mainClock.advanceTimeBy(1_500)
        composeRule.onNodeWithText("USDC on Solana · Today").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Just now").assertDoesNotExist()
    }

    @Test
    fun `a pending swap never reads Just now`() {
        composeRule.mainClock.autoAdvance = false
        row(WithdrawalSettlement.Pending, leavesAsUsdc = true, age = 0.seconds)

        composeRule.onNodeWithText("Processing · Today").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Just now").assertDoesNotExist()
    }

    @Test
    fun `a failed swap never reads Just now`() {
        composeRule.mainClock.autoAdvance = false
        row(WithdrawalSettlement.Failed, leavesAsUsdc = true, age = 0.seconds)

        composeRule.onNodeWithText("Withdrawal failed").assertExists()
        composeRule.onNodeWithText("Today").assertExists()
        composeRule.onNodeWithText("USDC on Solana · Just now").assertDoesNotExist()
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
        composeRule.onNodeWithText("USDC on Solana · Today").assertExists()
        composeRule.onNodeWithText("Completed").assertDoesNotExist()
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
     * The window decides whether the placeholder shows (see [ProcessingWithdrawalListedTest]); this
     * draws what it returns, as the Money tab does, so a hidden placeholder is hidden on screen.
     */
    private fun showWindow(
        vararg entries: TransactionListItem,
        processing: ProcessingWithdrawal,
        limit: Int = 10,
    ) = composeRule.setContent {
        val window = moneyActivityWindow(entries.toList(), processing, limit)
        FlipcashPreview {
            MoneyActivitySection(
                transactions = window.rows,
                showEmpty = true,
                onItemClick = {},
                processing = window.processing,
            )
        }
    }

    @Test
    fun `an unresolved local withdrawal and an older settled withdrawal both show, with an unrelated entry kept`() {
        val started = Instant.fromEpochSeconds(1_700_000_000L)
        showWindow(
            item(WithdrawalSettlement.Completed, id = "0a0b", leavesAsUsdc = true).copy(timestamp = started - 1.hours),
            item(null, id = "0c0d", title = "Cash received"),
            processing = ProcessingWithdrawal(amount = null, startedAt = started),
        )

        composeRule.onNodeWithTag("money_processing_withdrawal").assertExists()
        // The placeholder and the older, settled one each read "Withdrawal".
        composeRule.onAllNodesWithText("Withdrawal").assertCountEquals(2)
        composeRule.onNodeWithText("Cash received").assertExists()
    }

    @Test
    fun `a pending feed withdrawal replaces the placeholder and the unrelated entry is kept`() {
        val started = Instant.fromEpochSeconds(1_700_000_000L)
        showWindow(
            item(WithdrawalSettlement.Pending, id = "0a0b", leavesAsUsdc = true).copy(timestamp = started + 3.seconds),
            item(null, id = "0c0d", title = "Cash received"),
            processing = ProcessingWithdrawal(amount = null, startedAt = started),
        )

        composeRule.onNodeWithTag("money_processing_withdrawal").assertDoesNotExist()
        composeRule.onAllNodesWithText("Withdrawal").assertCountEquals(1)
        composeRule.onNodeWithText("Cash received").assertExists()
    }

    @Test
    fun `with no readable start a pending feed withdrawal still replaces the placeholder`() {
        showWindow(
            item(WithdrawalSettlement.Pending, leavesAsUsdc = true),
            processing = ProcessingWithdrawal(amount = null, startedAt = null),
        )

        composeRule.onNodeWithTag("money_processing_withdrawal").assertDoesNotExist()
        composeRule.onAllNodesWithText("Withdrawal").assertCountEquals(1)
    }

    @Test
    fun `an unresolved local withdrawal with no readable time shows no date`() {
        show(processing = ProcessingWithdrawal(amount = null, startedAt = null))

        composeRule.onNodeWithText("Processing").assertExists()
        composeRule.onNodeWithText("No activity yet").assertDoesNotExist()
    }
}
