package com.flipcash.app.withdrawal.v2

import androidx.compose.ui.test.assertIsDisplayed
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarManager
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the Withdraw v2 amount and address steps through [WithdrawV2PreviewActivity] on a device.
 * The screens and [WithdrawAddressModel] are the production ones; the amount rule, the address
 * check and the tray calls are the fixture's.
 */
@RunWith(AndroidJUnit4::class)
class WithdrawV2FixtureTest {

    @get:Rule
    val rule = createAndroidComposeRule<WithdrawV2PreviewActivity>()

    @Before
    fun clearTrays() = BottomBarManager.clear()

    @After
    fun clearTraysAfter() = BottomBarManager.clear()

    @Test
    fun amountShowsTheCeilingAndKeepsNextOffUntilAnAmountIsTyped() {
        open(WithdrawV2Fixture.Amount)

        rule.onNodeWithText(string(R.string.withdrawV2_amount_title)).assertIsDisplayed()
        rule.onNodeWithText(enterUpTo).assertIsDisplayed()
        next.assertIsNotEnabled()

        rule.onNodeWithText("5").performClick()

        next.assertIsEnabled()
    }

    @Test
    fun amountOverTheCeilingKeepsTheHintAndTurnsNextOffWithNoTray() {
        open(WithdrawV2Fixture.AmountOver)

        rule.onNodeWithText(enterUpTo).assertIsDisplayed()
        next.assertIsNotEnabled()
        rule.onNodeWithText(string(R.string.withdrawV2_amount_tooSmall_title)).assertDoesNotExist()
    }

    @Test
    fun amountUnderTheMinimumRaisesTheTooSmallTray() {
        open(WithdrawV2Fixture.AmountTooSmall)

        // The hint says so in the error colour before anything is tapped, and "Next" stays on.
        rule.onNodeWithText(string(R.string.withdrawV2_amount_minimum, WithdrawV2Fixtures.MINIMUM_TEXT))
            .assertIsDisplayed()
        rule.onNodeWithText(enterUpTo).assertDoesNotExist()
        next.assertIsEnabled().performClick()

        awaitText(string(R.string.withdrawV2_amount_tooSmall_title))
        rule.onNodeWithText(string(R.string.withdrawV2_amount_tooSmall_body)).assertIsDisplayed()
    }

    @Test
    fun amountNextOpensTheAddressStep() {
        open(WithdrawV2Fixture.Amount)
        rule.onNodeWithText("5").performClick()

        next.performClick()

        awaitText(string(R.string.withdrawV2_address_title))
    }

    @Test
    fun addressShowsItsCopyWithNextOffAndPasteOnWhenTheClipboardHasText() {
        open(WithdrawV2Fixture.AddressEmpty)

        rule.onNodeWithText(string(R.string.withdrawV2_address_title)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_address_heading)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_address_body)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_address_placeholder)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_address_noWallet)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_address_paste)).assertIsEnabled()
        next.assertIsNotEnabled()
    }

    @Test
    fun pasteIsOffWhenTheClipboardIsEmpty() {
        open(WithdrawV2Fixture.AddressNoClipboard)

        rule.onNodeWithText(string(R.string.withdrawV2_address_paste)).assertIsNotEnabled()
    }

    @Test
    fun pastingAnOwnerAddressChecksItAndTurnsNextOn() {
        open(WithdrawV2Fixture.AddressEmpty)

        rule.onNodeWithText(string(R.string.withdrawV2_address_paste)).performClick()

        awaitText(string(R.string.withdrawV2_address_valid))
        rule.onNodeWithText(shortenAddress(WithdrawV2Fixtures.VALID)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_address_clear)).assertIsDisplayed()
        next.assertIsEnabled()
    }

    @Test
    fun aLongAddressReadsHeadAndTailUnfocusedAndInFullWhenFocused() {
        open(WithdrawV2Fixture.AddressValid)
        awaitText(string(R.string.withdrawV2_address_valid))
        val short = shortenAddress(WithdrawV2Fixtures.VALID)
        assertEquals(
            "${WithdrawV2Fixtures.VALID.take(ADDRESS_EDGE)}…${WithdrawV2Fixtures.VALID.takeLast(ADDRESS_EDGE)}",
            short,
        )
        // What is drawn is head…tail; what the field holds is the whole address.
        rule.onNode(hasSetTextAction()).assertIsNotFocused()
        assertEquals(short, shownText())
        assertEquals(WithdrawV2Fixtures.VALID, heldText())

        rule.onNode(hasSetTextAction()).performClick()
        rule.waitUntil(timeoutMillis = 5_000) { shownText() == WithdrawV2Fixtures.VALID }

        rule.onNode(hasSetTextAction()).assertIsFocused()
        assertEquals(WithdrawV2Fixtures.VALID, shownText())
        assertEquals(WithdrawV2Fixtures.VALID, heldText())
        // Focusing it did not touch what was entered, so the address is still valid and Next is on.
        rule.onNodeWithText(string(R.string.withdrawV2_address_valid)).assertIsDisplayed()
        next.assertIsEnabled()
    }

    @Test
    fun aShortAddressIsNeverShortened() {
        open(WithdrawV2Fixture.AddressInvalid)
        awaitText(string(R.string.withdrawV2_address_invalid))

        assertEquals(WithdrawV2Fixtures.MALFORMED, shownText())
    }

    @Test
    fun theWalletLinkIsCentredFullWidthAndSixteenBelowTheStatus() {
        open(WithdrawV2Fixture.AddressValid)
        awaitText(string(R.string.withdrawV2_address_valid))

        val field = rule.onNodeWithTag(ADDRESS_FIELD_TAG).getBoundsInRoot()
        val status = rule.onNodeWithText(string(R.string.withdrawV2_address_valid)).getBoundsInRoot()
        val link = rule.onNodeWithText(string(R.string.withdrawV2_address_noWallet)).getBoundsInRoot()
        val label = rule.onNodeWithText(string(R.string.withdrawV2_address_noWallet), useUnmergedTree = true)
            .getBoundsInRoot()

        assertEquals("link spans the field", field.left.value, link.left.value, 0.5f)
        assertEquals("link spans the field", field.width.value, link.width.value, 0.5f)
        assertTrue("link is at least 44dp tall, was ${link.height}", link.height.value >= 44f - 0.5f)
        assertEquals("link text is centred", field.centerX, label.centerX, 1f)
        assertEquals("16dp under the status line", 16f, (link.top - status.bottom).value, 0.5f)
    }

    @Test
    fun theWalletLinkFollowsTheFieldWhenThereIsNoStatus() {
        open(WithdrawV2Fixture.AddressEmpty)

        val field = rule.onNodeWithTag(ADDRESS_FIELD_TAG).getBoundsInRoot()
        val link = rule.onNodeWithText(string(R.string.withdrawV2_address_noWallet)).getBoundsInRoot()

        assertEquals("16dp under the field", 16f, (link.top - field.bottom).value, 0.5f)
    }

    @Test
    fun retrySitsFlushRightWithA75By44HitBoxAndTheMessageCanWrap() {
        open(WithdrawV2Fixture.AddressCheckFailed)
        awaitText(string(R.string.withdrawV2_address_checkFailed))

        val field = rule.onNodeWithTag(ADDRESS_FIELD_TAG).getBoundsInRoot()
        val retry = rule.onNodeWithText(string(R.string.withdrawV2_address_retry)).getBoundsInRoot()
        val message = rule.onNodeWithText(string(R.string.withdrawV2_address_checkFailed)).getBoundsInRoot()

        assertEquals("hit box is 75dp wide", 75f, retry.width.value, 0.5f)
        assertEquals("hit box is 44dp tall", 44f, retry.height.value, 0.5f)
        assertEquals("flush right with the field", field.right.value, retry.right.value, 0.5f)
        assertEquals("centred on the message", message.centerY, retry.centerY, 1f)
        assertTrue("message stops before Retry", message.right <= retry.left)
    }

    @Test
    fun theFieldKeepsItsHeightWhileACheckRuns() {
        open(WithdrawV2Fixture.AddressChecking)
        awaitText(string(R.string.withdrawV2_address_checking))
        val checking = rule.onNodeWithTag(ADDRESS_FIELD_TAG).getBoundsInRoot().height

        rule.onNodeWithText(string(R.string.withdrawV2_address_clear)).assertDoesNotExist()

        // Back to the picker, then the same field once the check has settled.
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        open(WithdrawV2Fixture.AddressValid)
        awaitText(string(R.string.withdrawV2_address_valid))
        val valid = rule.onNodeWithTag(ADDRESS_FIELD_TAG).getBoundsInRoot().height

        assertEquals(valid.value, checking.value, 0.5f)
    }

    @Test
    fun aCheckInFlightSaysSo() {
        open(WithdrawV2Fixture.AddressChecking)

        awaitText(string(R.string.withdrawV2_address_checking))
        next.assertIsNotEnabled()
    }

    @Test
    fun aMalformedAddressIsRejectedWithNextOff() {
        open(WithdrawV2Fixture.AddressInvalid)

        awaitText(string(R.string.withdrawV2_address_invalid))
        next.assertIsNotEnabled()
    }

    @Test
    fun aTokenAccountIsRejectedWithNextOff() {
        open(WithdrawV2Fixture.AddressTokenAccount)

        awaitText(string(R.string.withdrawV2_address_tokenAccount))
        next.assertIsNotEnabled()
    }

    @Test
    fun aFailedCheckOffersRetryAndRetryCanPass() {
        open(WithdrawV2Fixture.AddressCheckFailed)

        awaitText(string(R.string.withdrawV2_address_checkFailed))
        next.assertIsNotEnabled()

        rule.onNodeWithText(string(R.string.withdrawV2_address_retry)).performClick()

        awaitText(string(R.string.withdrawV2_address_valid))
        next.assertIsEnabled()
    }

    @Test
    fun clearEmptiesTheFieldAndTurnsNextOff() {
        open(WithdrawV2Fixture.AddressValid)
        awaitText(string(R.string.withdrawV2_address_valid))

        rule.onNodeWithText(string(R.string.withdrawV2_address_clear)).performClick()

        awaitText(string(R.string.withdrawV2_address_placeholder))
        next.assertIsNotEnabled()
    }

    @Test
    fun noWalletRaisesTheWalletTray() {
        open(WithdrawV2Fixture.AddressEmpty)

        rule.onNodeWithText(string(R.string.withdrawV2_address_noWallet)).performClick()

        awaitText(string(R.string.withdrawV2_tray_wallet_title))
        rule.onNodeWithText(string(R.string.withdrawV2_tray_wallet_body)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_tray_ok)).assertIsDisplayed()
    }

    @Test
    fun aFeeThatCoversTheAmountRaisesTheLargerAmountTrayAndChangeAmountGoesBack() {
        open(WithdrawV2Fixture.AddressFeeCoversAmount)
        awaitText(string(R.string.withdrawV2_address_valid))

        next.performClick()

        awaitText(string(R.string.withdrawV2_tray_larger_title))
        rule.onNodeWithText(
            string(R.string.withdrawV2_tray_larger_body, WithdrawV2Fixtures.FEE_TEXT, "\$0.20"),
        ).assertIsDisplayed()

        rule.onNodeWithText(string(R.string.withdrawV2_tray_larger_change)).performClick()

        awaitText(string(R.string.withdrawV2_amount_title))
    }

    @Test
    fun nextOnAValidAddressOpensTheReviewAndBackKeepsTheAddress() {
        open(WithdrawV2Fixture.AddressValid)
        awaitText(string(R.string.withdrawV2_address_valid))

        next.performClick()

        awaitText(string(R.string.withdrawV2_review_title))
        rule.onNodeWithText(WithdrawV2Fixtures.VALID).assertIsDisplayed()

        rule.onNodeWithTag("action_back").performClick()

        // Review reads the address in full; back on the unfocused field it is drawn head…tail
        // while the field still holds all of it.
        awaitText(string(R.string.withdrawV2_address_title))
        rule.onNode(hasSetTextAction()).assertIsNotFocused()
        assertEquals(shortenAddress(WithdrawV2Fixtures.VALID), shownText())
        assertEquals(WithdrawV2Fixtures.VALID, heldText())
        // Back rebuilds the step, which pastes and checks the address again before Next is on.
        awaitText(string(R.string.withdrawV2_address_valid))
        next.assertIsEnabled()
    }

    @Test
    fun aDollarsOnlyReviewHasNoChevronNoConversionFeesAndEveryLine() {
        open(WithdrawV2Fixture.ReviewDollars)

        awaitText(string(R.string.withdrawV2_review_title))
        rule.onNodeWithText(string(R.string.withdrawV2_review_toAddress)).assertIsDisplayed()
        rule.onNodeWithText(WithdrawV2Fixtures.VALID).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_review_amount)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_review_fee)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_review_receive)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_review_conversionFees)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.withdrawV2_review_estimatedReceive)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.withdrawV2_review_warning)).assertIsDisplayed()
        // Not tappable: it stays where it is.
        rule.onNodeWithText(string(R.string.withdrawV2_review_amount)).performClick()
        rule.onNodeWithText(string(R.string.withdrawV2_breakdown_title)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.withdrawV2_review_title)).assertIsDisplayed()
    }

    @Test
    fun aLocalCurrencyReviewNamesItsCurrencyAndConvertsTheReceiveToUsdc() {
        open(WithdrawV2Fixture.ReviewLocalCurrency)

        awaitText(string(R.string.withdrawV2_review_estimatedReceive))
        // CA$300 at 1.40 less the CA$0.70 flat fee: CA$299.30, which is $213.79 USDC, never CA$ labelled USDC.
        rule.onNodeWithText("CA\$300.00").assertIsDisplayed()
        rule.onNodeWithText("CA\$0.70").assertIsDisplayed()
        rule.onNodeWithText("\$213.79", substring = true).assertIsDisplayed()
        rule.onNodeWithText("CA\$299.30", substring = true).assertDoesNotExist()
        // The address is the card's last row, and it reads in full.
        rule.onNodeWithText(WithdrawV2Fixtures.VALID).assertIsDisplayed()
    }

    @Test
    fun aMixedReviewOpensTheBreakdownFromTheAmountRowAndBackReturnsToIt() {
        open(WithdrawV2Fixture.ReviewMixed)

        awaitText(string(R.string.withdrawV2_review_estimatedReceive))
        rule.onNodeWithText(string(R.string.withdrawV2_review_conversionFees)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_review_fee)).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_review_warning)).assertIsDisplayed()

        rule.onNodeWithText(string(R.string.withdrawV2_review_amount)).performClick()

        awaitText(string(R.string.withdrawV2_breakdown_title))
        rule.onNodeWithText(string(R.string.withdrawV2_breakdown_lead)).assertIsDisplayed()
        rule.onNodeWithText("Dollars").assertIsDisplayed()

        rule.onNodeWithTag("action_back").performClick()

        awaitText(string(R.string.withdrawV2_review_title))
    }

    @Test
    fun theConversionFeesRowRaisesTheTrayWithTheRateAndOk() {
        open(WithdrawV2Fixture.ReviewMixed)
        awaitText(string(R.string.withdrawV2_review_conversionFees))

        rule.onNodeWithText(string(R.string.withdrawV2_review_conversionFees)).performClick()

        awaitText(string(R.string.withdrawV2_tray_fees_title))
        rule.onNodeWithText(string(R.string.withdrawV2_tray_fees_body, "1%")).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_tray_ok)).assertIsDisplayed()
    }

    @Test
    fun aQuoteRefreshShowsTheUpdatingPillAndKeepsTheSwipeOutOfReach() {
        open(WithdrawV2Fixture.ReviewRefreshing)

        awaitText(string(R.string.withdrawV2_review_updating))
        rule.onNodeWithContentDescription(string(R.string.withdrawV2_review_swipe)).assertIsNotEnabled()
    }

    @Test
    fun aLandedQuoteShowsUpdatedAndReArmsTheSwipe() {
        open(WithdrawV2Fixture.ReviewUpdated)

        awaitText(string(R.string.withdrawV2_review_updated))
        rule.onNodeWithContentDescription(string(R.string.withdrawV2_review_swipe)).assertIsEnabled()
    }

    @Test
    fun aDropOverOnePercentAsksForAcceptanceAndAcceptingReArmsTheSwipe() {
        open(WithdrawV2Fixture.ReviewDropped)

        awaitText(string(R.string.withdrawV2_review_changed_title))
        rule.onNodeWithText("Updated from \$9.73 to \$9.50 USDC (-\$0.23). Accept the new amount to continue.")
            .assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_review_warning)).assertDoesNotExist()
        rule.onNodeWithContentDescription(string(R.string.withdrawV2_review_swipe)).assertDoesNotExist()

        rule.onNodeWithText(string(R.string.withdrawV2_review_accept)).performClick()

        rule.onNodeWithText(string(R.string.withdrawV2_review_changed_title)).assertDoesNotExist()
        rule.onNodeWithText(string(R.string.withdrawV2_review_warning)).assertIsDisplayed()
        rule.onNodeWithContentDescription(string(R.string.withdrawV2_review_swipe)).assertIsEnabled()
    }

    @Test
    fun theBreakdownOfFiftyFiveBalancesReachesItsLastRow() {
        open(WithdrawV2Fixture.BreakdownMany)

        awaitText(string(R.string.withdrawV2_breakdown_title))
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Fixture Coin 54"))
        rule.onNodeWithText("Fixture Coin 54").assertIsDisplayed()
    }

    @Test
    fun typedDigitsAppearAtOnce() {
        open(WithdrawV2Fixture.Amount)
        awaitText(string(R.string.withdrawV2_amount_title))
        // Hold the clock so each frame after a key can be read; any roll or size spring would show as a
        // picture that is neither the one before the key nor the one it settles to.
        rule.mainClock.autoAdvance = false
        settle()

        for (key in listOf("5", ".", "1", "0")) {
            val before = amountBandPicture()
            keypadKey(key).performClick()
            val frames = List(SAMPLED_FRAMES) {
                rule.mainClock.advanceTimeByFrame()
                amountBandPicture()
            }
            settle()
            val settled = amountBandPicture()

            assertTrue("key $key changed nothing in the amount band", before != settled)
            // One frame of lag is the hand-off from the typed state to the shown digits.
            frames.drop(LAG_FRAMES).forEachIndexed { i, frame ->
                assertEquals(
                    "key $key: the amount band was still moving at frame ${i + LAG_FRAMES + 1}",
                    settled, frame,
                )
            }
        }
    }

    private fun settle() = repeat(SETTLE_FRAMES) { rule.mainClock.advanceTimeByFrame() }

    /** The keypad key, not an amount digit of the same character: the key is the lowest match. */
    private fun keypadKey(key: String): SemanticsNodeInteraction {
        val nodes = rule.onAllNodesWithText(key).fetchSemanticsNodes()
        val lowest = nodes.indices.maxByOrNull { nodes[it].boundsInRoot.top }!!
        return rule.onAllNodesWithText(key)[lowest]
    }

    /** What is drawn between the app bar and the keypad: the amount and its hint. */
    private fun amountBandPicture(): Int {
        val top = rule.onNodeWithText(string(R.string.withdrawV2_amount_title)).fetchSemanticsNode().boundsInRoot.bottom
        val bottom = keypadKey("1").fetchSemanticsNode().boundsInRoot.top
        val full = rule.onRoot().captureToImage().asAndroidBitmap()
        val band = Bitmap.createBitmap(full, 0, top.toInt(), full.width, (bottom - top).toInt())
        val pixels = IntArray(band.width * band.height)
        band.getPixels(pixels, 0, band.width, 0, 0, band.width, band.height)
        return pixels.contentHashCode()
    }

    private fun shownText(): String = rule.onNode(hasSetTextAction()).fetchSemanticsNode()
        .config[SemanticsProperties.EditableText].text

    private fun heldText(): String = rule.onNode(hasSetTextAction()).fetchSemanticsNode()
        .config[SemanticsProperties.InputText].text

    private val DpRect.centerX: Float get() = (left.value + right.value) / 2f
    private val DpRect.centerY: Float get() = (top.value + bottom.value) / 2f

    private val next get() = rule.onNodeWithText(string(R.string.withdrawV2_amount_next))

    private val enterUpTo get() = string(R.string.withdrawV2_amount_enterUpTo, WithdrawV2Fixtures.CEILING_TEXT)

    // The picker is a scrolling column: on a 1080x2400 screen its last rows start below the fold,
    // where a click lands on nothing.
    private fun open(fixture: WithdrawV2Fixture) {
        // The picker scrolls, and the later rows sit under the system bar until scrolled to.
        rule.onNodeWithText(fixture.label).performScrollTo().performClick()
    }

    private fun string(id: Int, vararg args: Any): String = rule.activity.getString(id, *args)

    private fun awaitText(text: String) {
        rule.waitUntil(timeoutMillis = 10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(text).assertIsDisplayed()
    }

    private companion object {
        const val SAMPLED_FRAMES = 40
        const val SETTLE_FRAMES = 180
        const val LAG_FRAMES = 2
    }
}
