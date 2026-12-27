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
import com.flipcash.shared.transactionhistory.TransactionAvatar
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.flipcash.shared.transactionhistory.WithdrawalSettlement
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
 * A withdrawal's Money rows on a device, drawn by the real [MoneyActivitySection] from hand-built
 * [TransactionListItem] values.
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
    private val completedRow = item(4, WithdrawalSettlement.Completed)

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

    private fun count(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size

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
