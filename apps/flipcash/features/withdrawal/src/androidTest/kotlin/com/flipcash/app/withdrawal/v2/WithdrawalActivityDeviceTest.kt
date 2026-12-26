package com.flipcash.app.withdrawal.v2

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.shared.transactionhistory.MoneyActivitySection
import com.flipcash.shared.transactionhistory.ProcessingWithdrawal
import com.flipcash.shared.transactionhistory.TransactionAvatar
import com.flipcash.shared.transactionhistory.TransactionDetails
import com.flipcash.shared.transactionhistory.TransactionDetailsContent
import com.flipcash.shared.transactionhistory.TransactionKind
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.flipcash.shared.transactionhistory.TransactionStatus
import com.flipcash.shared.transactionhistory.WithdrawalSettlement
import com.flipcash.shared.transactionhistory.moneyActivityWindow
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.TimeZone
import kotlin.math.abs
import kotlin.time.Instant

/**
 * A withdrawal's Money rows and Details on a device, drawn by the real [MoneyActivitySection] and
 * [TransactionDetailsContent] from hand-built [TransactionListItem] and [TransactionDetails] values.
 * The mappers are internal to transaction-history, so the fixtures restate what they output for a
 * withdrawal in each [WithdrawalSettlement], the cases `WithdrawalDetailsContentTest` feeds through them.
 *
 * This is fixture-driven rendering. It proves nothing about a real feed entry or a real RPC.
 *
 * The preview activity is the host only; each test replaces its content. Pass
 * `-Pandroid.testInstrumentationRunnerArguments.holdMs=<ms>` to keep each state on screen that long so a
 * capture can be taken; it defaults to no hold.
 */
@RunWith(AndroidJUnit4::class)
class WithdrawalActivityDeviceTest {

    @get:Rule
    val rule = createAndroidComposeRule<WithdrawV2PreviewActivity>()

    private lateinit var zone: TimeZone

    @Before
    fun pinZone() {
        zone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    }

    @After
    fun restoreZone() = TimeZone.setDefault(zone)

    private val at = Instant.fromEpochSeconds(1_700_000_000L) // Nov 14, 2023 10:13 PM UTC

    private fun fiat(v: Double) =
        LocalFiat(usdf = Fiat(v, CurrencyCode.USD), nativeAmount = Fiat(v, CurrencyCode.USD))

    private val minutesAgo get() = Instant.fromEpochMilliseconds(System.currentTimeMillis() - 5 * 60_000L)

    private fun item(id: Byte, settlement: WithdrawalSettlement?) = TransactionListItem(
        id = "0$id",
        messageId = listOf(id),
        title = "Withdrew",
        timestamp = minutesAgo,
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "-",
        amount = fiat(20.0),
        fee = null,
        canCancel = false,
        settlement = settlement,
        leavesAsUsdc = true,
    )

    private val pendingRow = item(1, WithdrawalSettlement.Pending)
    private val failedRow = item(2, WithdrawalSettlement.Failed)
    private val unknownRow = item(3, WithdrawalSettlement.Unknown)
    private val completedRow = item(4, WithdrawalSettlement.Completed)
    // A legacy withdrawal has no swap, so the mapper reads its settlement from the outer completed state.
    private val legacyRow = item(5, WithdrawalSettlement.Completed)

    private fun details(status: TransactionStatus, fee: Fiat? = null, received: Fiat? = null) = TransactionDetails(
        id = "Fixture1",
        kind = TransactionKind.Withdraw,
        avatar = TransactionAvatar.Generic(),
        subtitle = null,
        signedAmountPrefix = "-",
        amount = fiat(20.0),
        timestamp = at,
        token = null,
        status = status,
        // As the mapper sets it (`amount.rate.fx`), so "Exchange Rate never shown" is the layout's doing.
        exchangeRate = fiat(20.0).rate.fx,
        tokenAmount = null,
        fee = fee,
        received = received,
    )

    private val swapFee = Fiat(0.5, CurrencyCode.USD)
    private val pendingDetails = details(TransactionStatus.Pending, fee = swapFee)
    private val failedDetails = details(TransactionStatus.Failed, fee = swapFee)
    private val unknownDetails = details(TransactionStatus.Unknown, fee = swapFee)
    private val completedDetails =
        details(TransactionStatus.Completed, fee = swapFee, received = Fiat(19.5, CurrencyCode.USD))
    private val legacyDetails = details(TransactionStatus.Completed)

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        rule.runOnUiThread {
            rule.activity.setContent { FlipcashPreview(showBackground = true) { content() } }
        }
        rule.waitForIdle()
    }

    /** Keeps the state on screen for a Loupe capture; no wait unless `holdMs` was passed. */
    private fun hold() {
        rule.waitForIdle()
        val ms = InstrumentationRegistry.getArguments().getString("holdMs")?.toLongOrNull() ?: 0L
        if (ms > 0) Thread.sleep(ms)
    }

    private fun assertNeverShown() {
        for (text in listOf(
            "Exchange Rate",
            "ID",
            "Transaction ID",
            "To Solana address",
            "Conversion fees",
            "Conversion price change",
            "View Transaction",
        )) {
            rule.onNodeWithText(text).assertDoesNotExist()
        }
    }

    private fun count(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size

    @Test
    fun moneyRowsReadEachSettlement() {
        show {
            MoneyActivitySection(
                transactions = listOf(pendingRow, failedRow, unknownRow, completedRow, legacyRow),
                showEmpty = false,
            )
        }

        // Pending, unknown, completed and legacy all read "Withdrawal"; only the failed one is retitled.
        assertEquals(4, count("Withdrawal"))
        assertEquals(1, count("Withdrawal failed"))
        assertEquals(1, count("Processing · Today"))
        assertEquals(3, count("USDC on Solana · Today"))
        // Unknown is never Completed, and nothing says it is pending either.
        rule.onNodeWithText("Completed").assertDoesNotExist()
        hold()
    }

    private fun showWindow(processing: ProcessingWithdrawal?, feed: List<TransactionListItem>) {
        val window = moneyActivityWindow(transactions = feed, processing = processing, limit = 10)
        show {
            MoneyActivitySection(
                transactions = window.rows,
                showEmpty = false,
                processing = window.processing,
            )
        }
    }

    /** A pending withdrawal in the feed (5 minutes old) replaces this device's own placeholder. */
    @Test
    fun aListedWithdrawalReplacesThePlaceholder() {
        val startedAt = Instant.fromEpochMilliseconds(System.currentTimeMillis() - 6 * 60_000L)
        showWindow(ProcessingWithdrawal(fiat(20.0).nativeAmount, startedAt), listOf(pendingRow))

        assertEquals("the feed row stands alone", 1, count("Withdrawal"))
        assertEquals(1, count("Processing · Today"))
        hold()
    }

    /** An older settled withdrawal in the feed is not this one: the placeholder stays, above it. */
    @Test
    fun anOlderSettledWithdrawalLeavesThePlaceholder() {
        val startedAt = Instant.fromEpochMilliseconds(System.currentTimeMillis())
        showWindow(ProcessingWithdrawal(fiat(20.0).nativeAmount, startedAt), listOf(completedRow))

        assertEquals("placeholder and the settled row", 2, count("Withdrawal"))
        assertEquals(1, count("Processing · Today"))
        assertEquals(1, count("USDC on Solana · Today"))
        hold()
    }

    @Test
    fun pendingDetails() {
        show { TransactionDetailsContent(details = pendingDetails) }

        rule.onNodeWithText("Withdrawal Details").assertExists()
        rule.onNodeWithText("Processing").assertExists()
        rule.onNodeWithText("Completed").assertDoesNotExist()
        rule.onNodeWithText("Amount sent").assertDoesNotExist()
        assertNeverShown()
        hold()
    }

    @Test
    fun failedDetails() {
        show { TransactionDetailsContent(details = failedDetails) }

        rule.onNodeWithText("Withdrawal Details").assertExists()
        rule.onNodeWithText("Failed").assertExists()
        rule.onNodeWithText("Completed").assertDoesNotExist()
        rule.onNodeWithText("Amount sent").assertDoesNotExist()
        rule.onNodeWithText("Withdrawal amount").assertExists()
        assertNeverShown()
        hold()
    }

    @Test
    fun unknownDetails() {
        show { TransactionDetailsContent(details = unknownDetails) }

        rule.onNodeWithText("Withdrawal Details").assertExists()
        rule.onNodeWithText("Unknown").assertExists()
        rule.onNodeWithText("Completed").assertDoesNotExist()
        rule.onNodeWithText("Amount sent").assertDoesNotExist()
        assertNeverShown()
        hold()
    }

    @Test
    fun completedDetails() {
        show { TransactionDetailsContent(details = completedDetails) }

        rule.onNodeWithText("Withdrawal Details").assertExists()
        rule.onNodeWithText("Completed").assertExists()
        rule.onNodeWithText("Nov 14, 2023 · 10:13 PM").assertExists()
        rule.onNodeWithText("Withdrawal amount").assertExists()
        rule.onNodeWithText("Fee").assertExists()
        rule.onNodeWithText("Amount sent").assertExists()
        assertNeverShown()
        hold()
    }

    @Test
    fun legacyDetailsOpenWithTheSameRows() {
        show { TransactionDetailsContent(details = legacyDetails) }

        rule.onNodeWithText("Withdrawal Details").assertExists()
        rule.onNodeWithText("Completed").assertExists()
        rule.onNodeWithText("Withdrawal amount").assertExists()
        rule.onNodeWithText("Fee").assertDoesNotExist()
        rule.onNodeWithText("Amount sent").assertDoesNotExist()
        assertNeverShown()
        hold()
    }

    @Test
    fun theSameOpenDetailsSettlesInPlace() {
        val current = mutableStateOf(pendingDetails)
        show { TransactionDetailsContent(details = current.value) }

        rule.onNodeWithText("Processing").assertExists()
        rule.onNodeWithText("Amount sent").assertDoesNotExist()
        hold()

        rule.runOnUiThread { current.value = completedDetails }
        rule.waitForIdle()

        rule.onNodeWithText("Completed").assertExists()
        rule.onNodeWithText("Amount sent").assertExists()
        rule.onNodeWithText("Processing").assertDoesNotExist()
        assertNeverShown()
        hold()
    }

    /**
     * A row that arrives lands at the top in the first frame it exists in, with the rows under it already
     * moved: no slide and no fade. The first frame after the insert is compared with the settled screen,
     * pixel for pixel, so an entrance animation on either the new row or the old one shows as a difference.
     */
    @Test
    fun aNewRowIsAtTheTopInItsFirstFrame() {
        val rows = mutableStateOf(listOf(completedRow))
        show { MoneyActivitySection(transactions = rows.value, showEmpty = false) }
        assertEquals(1, count("Withdrawal"))

        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { rows.value = listOf(pendingRow, completedRow) }
        rule.mainClock.advanceTimeByFrame()
        val firstTops = tops("Withdrawal")
        val first = rule.onRoot().captureToImage().toPixelMap()

        rule.mainClock.advanceTimeBy(1_000)
        rule.mainClock.autoAdvance = true
        rule.waitForIdle()
        val settledTops = tops("Withdrawal")
        val settled = rule.onRoot().captureToImage().toPixelMap()

        assertEquals("both rows exist in the first frame", 2, firstTops.size)
        assertEquals("the rows sit where they settle in the first frame", settledTops, firstTops)

        var differing = 0
        for (y in 0 until settled.height) for (x in 0 until settled.width) {
            val a = first[x, y]
            val b = settled[x, y]
            if (abs(a.red - b.red) > TOLERANCE || abs(a.green - b.green) > TOLERANCE ||
                abs(a.blue - b.blue) > TOLERANCE || abs(a.alpha - b.alpha) > TOLERANCE
            ) differing++
        }
        assertTrue("$differing pixels differ between the first frame and the settled screen", differing == 0)
        hold()
    }

    private fun tops(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes()
        .map { it.boundsInRoot.top }
        .sorted()

    private companion object {
        // Colour channels are 0..1 floats; two steps of 255.
        const val TOLERANCE = 2f / 255f
    }
}
