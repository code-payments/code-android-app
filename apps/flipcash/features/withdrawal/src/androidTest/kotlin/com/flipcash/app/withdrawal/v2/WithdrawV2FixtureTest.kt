package com.flipcash.app.withdrawal.v2

import androidx.compose.ui.test.assertIsDisplayed
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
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
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyDescendant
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.financial.CurrencyCode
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
        rule.onNodeWithText(WithdrawV2Fixtures.TOKEN_ACCOUNT).assertIsDisplayed()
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
    fun theLocalCurrencyBreakdownNamesItsTokenAndJoinsItsRowsIntoOneCard() {
        open(WithdrawV2Fixture.ReviewLocalCurrency)
        awaitText(string(R.string.withdrawV2_review_estimatedReceive))

        rule.onNodeWithText(string(R.string.withdrawV2_review_amount)).performClick()

        awaitText(string(R.string.withdrawV2_breakdown_title))
        // CA$300 and its CA$0.20 of conversion fees: all CA$280.00 of Dollars, then CA$20.20 of the token.
        rule.onNodeWithText("Dollars").assertIsDisplayed()
        rule.onNodeWithText("CA\$280.00").assertIsDisplayed()
        rule.onNodeWithText("Jeffy").assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_breakdown_partial, "CA\$20.20", "CA\$76.51")).assertIsDisplayed()

        // One card: the two rows meet with nothing between them and are the same width.
        val slices = rule.onAllNodesWithTag(BREAKDOWN_ROW_TAG).fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals("the card's rows", 2, slices.size)
        assertEquals("the rows leave a gap", slices[0].bottom, slices[1].top, 0.5f)
        assertEquals(slices[0].left, slices[1].left, 0.5f)
        assertEquals(slices[0].right, slices[1].right, 0.5f)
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
    fun aLocalCurrencyAmountNamesCadInTheFieldAndTheHint() {
        open(WithdrawV2Fixture.AmountLocal)
        awaitText(string(R.string.withdrawV2_amount_title))

        // A6: the hint carries the display currency, not the bare "$" the exchange has for CAD.
        assertEquals("CA\$254.10", ReviewFixtures.localCeilingText())
        val hint = string(R.string.withdrawV2_amount_enterUpTo, "CA\$254.10")
        rule.onNodeWithText(hint).assertIsDisplayed()
        // The field draws its prefix as one text beside the digits. It is read on its own, since the hint
        // would satisfy any search for "CA$" in the whole screen.
        assertEquals("CA\$0", amountFieldText(hint))

        for (key in listOf("1", "2", ".")) keypadKey(key).performClick()
        rule.waitForIdle()
        val partial = amountFieldText(hint)
        assertTrue("a partial entry lost its point: $partial", partial.startsWith("CA\$12."))

        for (key in listOf("5", "0")) keypadKey(key).performClick()
        rule.waitForIdle()
        assertEquals("CA\$12.50", amountFieldText(hint))
        assertEquals(1, rule.onAllNodesWithText("CA\$", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertTrue(
            "a bare \$ is drawn as well as CA\$",
            rule.onAllNodesWithText("\$", useUnmergedTree = true).fetchSemanticsNodes().isEmpty(),
        )
        // The hint still names the ceiling, apart from the field above it.
        rule.onNodeWithText(hint).assertIsDisplayed()
        next.assertIsEnabled()
    }

    /**
     * The amount field as drawn: every text between the title and [hint], left to right. The prefix and
     * each digit are separate texts, and the field ends in a blank one that holds the suffix's place.
     */
    private fun amountFieldText(hint: String): String {
        val top = rule.onNodeWithText(string(R.string.withdrawV2_amount_title)).fetchSemanticsNode().boundsInRoot.bottom
        val bottom = rule.onNodeWithText(hint).fetchSemanticsNode().boundsInRoot.top
        val texts = SemanticsMatcher("draws text") { SemanticsProperties.Text in it.config }
        return rule.onAllNodes(texts, useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.width > 0f && it.boundsInRoot.center.y > top && it.boundsInRoot.center.y < bottom }
            .sortedBy { it.boundsInRoot.left }
            .joinToString("") { node -> node.config[SemanticsProperties.Text].joinToString("") { it.text } }
            .trim()
    }

    @Test
    fun aLocalCurrencyAmountUnderTheMinimumNamesCadAndOpensTheTooSmallTray() {
        open(WithdrawV2Fixture.AmountLocal)
        awaitText(string(R.string.withdrawV2_amount_title))

        for (key in listOf("0", ".", "5")) keypadKey(key).performClick()
        rule.waitForIdle()

        val minimum = ReviewFixtures.localMinimumText()
        assertTrue("the CAD minimum reads $minimum", minimum.startsWith("CA\$"))
        rule.onNodeWithText(string(R.string.withdrawV2_amount_minimum, minimum)).assertIsDisplayed()
        next.assertIsEnabled().performClick()

        awaitText(string(R.string.withdrawV2_amount_tooSmall_title))
    }

    @Test
    fun aLocalCurrencyFeeTrayNamesCadForTheFeeAndTheAmount() {
        open(WithdrawV2Fixture.AddressFeeCoversAmountLocal)
        awaitText(string(R.string.withdrawV2_address_valid))

        next.performClick()

        awaitText(string(R.string.withdrawV2_tray_larger_title))
        rule.onNodeWithText(string(R.string.withdrawV2_tray_larger_body, "CA\$0.70", "CA\$0.50"))
            .assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_tray_larger_change)).performClick()

        // Change amount returns to the CAD amount step, not the USD one.
        awaitText(string(R.string.withdrawV2_amount_enterUpTo, ReviewFixtures.localCeilingText()))
    }

    @Test
    fun theLastBreakdownRowClearsAGestureSizedBottomBar() =
        assertLastRowClearsTheBottomBar(WithdrawV2Fixture.BreakdownMany, ReviewFixtures.manyRows(), insetDp = 24)

    @Test
    fun theLastBreakdownRowClearsAThreeButtonSizedBottomBar() =
        assertLastRowClearsTheBottomBar(WithdrawV2Fixture.BreakdownMany, ReviewFixtures.manyRows(), insetDp = 48)

    @Test
    fun theLastBreakdownRowClearsTheDevicesOwnNavigationBar() =
        assertLastRowClearsTheBottomBar(WithdrawV2Fixture.BreakdownMany, ReviewFixtures.manyRows(), insetDp = null)

    @Test
    fun aLongNameAndAPartialBalanceLeaveTheAmountReadableAboveTheBar() {
        val rows = ReviewFixtures.longRows()
        assertTrue("the fixture's last row is partial", rows.last().partial)
        assertLastRowClearsTheBottomBar(WithdrawV2Fixture.BreakdownLong, rows, insetDp = 48)
    }

    /**
     * Scrolls [fixture]'s breakdown to its end and checks the last row's name and amount sit above the
     * bottom bar, [insetDp] tall or the device's own when null, with the amount whole beside the name.
     */
    private fun assertLastRowClearsTheBottomBar(fixture: WithdrawV2Fixture, rows: List<BreakdownRow>, insetDp: Int?) {
        WithdrawV2Fixtures.bottomInsetDp = insetDp
        try {
            open(fixture)
            awaitText(string(R.string.withdrawV2_breakdown_title))
            val last = rows.last()
            rule.onNode(hasScrollAction()).performScrollToNode(hasText(last.name))
            rule.waitForIdle()

            val money = WithdrawReviewCopy.money(last.usedMicros, CurrencyCode.USD)
            val value = if (last.partial) {
                string(
                    R.string.withdrawV2_breakdown_partial,
                    money,
                    WithdrawReviewCopy.money(last.balanceMicros, CurrencyCode.USD),
                )
            } else {
                money
            }
            rule.onNodeWithText(last.name).assertIsDisplayed()
            rule.onNodeWithText(value).assertIsDisplayed()

            val root = rule.onRoot().getBoundsInRoot()
            val name = rule.onNodeWithText(last.name).getBoundsInRoot()
            val amount = rule.onNodeWithText(value).getBoundsInRoot()
            // The slice that holds the last row's name closes the card, rounded corners and bottom edge
            // included. Found by its name, not its place among the tagged nodes: a lazy list keeps them in
            // the order it composed them, which is not top to bottom once rows are reused.
            val card = rule.onNode(
                hasTestTag(BREAKDOWN_ROW_TAG) and (hasText(last.name) or hasAnyDescendant(hasText(last.name))),
            ).getBoundsInRoot()
            val bar = insetDp?.toFloat() ?: deviceNavigationBarDp()
            val limit = root.bottom.value - bar
            assertTrue("the card closes at ${card.bottom.value}dp, under the $bar dp bar from $limit", card.bottom.value <= limit)
            assertTrue(
                "the amount ends at ${amount.bottom.value}dp, outside its row's slice ending at ${card.bottom.value}dp",
                amount.bottom.value <= card.bottom.value,
            )
            assertTrue("the name ends at ${name.bottom.value}dp, under the $bar dp bar from $limit", name.bottom.value <= limit)
            assertTrue("the amount ends at ${amount.bottom.value}dp, under the $bar dp bar from $limit", amount.bottom.value <= limit)
            // However long the name, the amount stays whole to its right and the name stops before it.
            assertTrue("the amount runs off the screen", amount.right.value <= root.right.value)
            assertTrue("the name runs under the amount", name.right.value <= amount.left.value)
        } finally {
            WithdrawV2Fixtures.bottomInsetDp = null
        }
    }

    private fun deviceNavigationBarDp(): Float {
        val insets = ViewCompat.getRootWindowInsets(rule.activity.window.decorView)
        val px = insets?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        return px / rule.activity.resources.displayMetrics.density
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
