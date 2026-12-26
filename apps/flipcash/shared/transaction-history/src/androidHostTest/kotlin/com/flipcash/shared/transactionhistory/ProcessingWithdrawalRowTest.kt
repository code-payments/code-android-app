package com.flipcash.shared.transactionhistory

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.flipcash.app.core.ui.DOLLARS_FALLBACK_ICON_TAG
import com.flipcash.app.theme.FlipcashPreview
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/** A withdrawal in flight heads Money's Recent Activity (4.5) until it has an end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProcessingWithdrawalRowTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val entry = TransactionListItem(
        id = "010203",
        messageId = listOf<Byte>(1, 2, 3),
        title = "Tipped Sally",
        timestamp = Instant.fromEpochSeconds(1_700_000_000L),
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "-",
        amount = null,
        fee = null,
        canCancel = false,
    )

    private fun setSection(processing: ProcessingWithdrawal?, entries: List<TransactionListItem>) =
        composeRule.setContent {
            FlipcashPreview {
                MoneyActivitySection(transactions = entries, showEmpty = true, onItemClick = {}, processing = processing)
            }
        }

    @Test
    fun `a withdrawal in flight reads Processing above the feed's entries`() {
        setSection(ProcessingWithdrawal(Fiat(10.0, CurrencyCode.USD), Clock.System.now()), listOf(entry))

        composeRule.onNodeWithText("Withdrawal").assertExists()
        composeRule.onNodeWithText("Processing · Today").assertExists()
        composeRule.onNodeWithText("-$10.00").assertExists()
        val row = composeRule.onNodeWithTag("money_processing_withdrawal").assertHasNoClickAction()
        assertTrue(row.getBoundsInRoot().bottom <= composeRule.onNodeWithText("Tipped Sally").getBoundsInRoot().top)
    }

    @Test
    fun `a record with no readable time reads Processing alone, with no date`() {
        setSection(ProcessingWithdrawal(Fiat(10.0, CurrencyCode.USD), startedAt = null), emptyList())

        composeRule.onNodeWithTag("money_processing_withdrawal").assertExists()
        composeRule.onNodeWithText("Processing").assertExists()
        composeRule.onNodeWithText("Processing · Today", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("1970", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("1969", substring = true).assertDoesNotExist()
    }

    @Test
    fun `it stands in for the empty line`() {
        setSection(ProcessingWithdrawal(amount = null, Clock.System.now()), emptyList())

        composeRule.onNodeWithText("Processing · Today").assertExists()
        composeRule.onNodeWithText("No activity yet").assertDoesNotExist()
    }

    @Test
    fun `with none in flight there is no such row`() {
        setSection(processing = null, emptyList())

        composeRule.onNodeWithTag("money_processing_withdrawal").assertDoesNotExist()
        composeRule.onNodeWithText("No activity yet").assertExists()
    }

    private fun fallbackCoins() =
        composeRule.onAllNodesWithTag(DOLLARS_FALLBACK_ICON_TAG, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `with no cached Dollars image the row draws the bundled Dollars coin`() {
        setSection(ProcessingWithdrawal(Fiat(10.0, CurrencyCode.USD), Clock.System.now(), dollarsImage = null), emptyList())

        assertEquals(1, fallbackCoins())
    }

    @Test
    fun `with a cached Dollars image the row draws that image, not the bundled coin`() {
        setSection(
            ProcessingWithdrawal(Fiat(10.0, CurrencyCode.USD), Clock.System.now(), dollarsImage = "https://img/dollars.png"),
            emptyList(),
        )

        assertEquals(0, fallbackCoins())
    }
}
