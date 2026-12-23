package com.flipcash.app.withdrawal.v2

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.flipcash.features.withdrawal.R
import com.getcode.manager.BottomBarManager
import org.junit.After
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
        rule.onNodeWithText(WithdrawV2Fixtures.VALID).assertIsDisplayed()
        rule.onNodeWithText(string(R.string.withdrawV2_address_clear)).assertIsDisplayed()
        next.assertIsEnabled()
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

        awaitText(string(R.string.withdrawV2_address_title))
        rule.onNodeWithText(WithdrawV2Fixtures.VALID).assertIsDisplayed()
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

    private val next get() = rule.onNodeWithText(string(R.string.withdrawV2_amount_next))

    private val enterUpTo get() = string(R.string.withdrawV2_amount_enterUpTo, WithdrawV2Fixtures.CEILING_TEXT)

    private fun open(fixture: WithdrawV2Fixture) {
        rule.onNodeWithText(fixture.label).performClick()
    }

    private fun string(id: Int, vararg args: Any): String = rule.activity.getString(id, *args)

    private fun awaitText(text: String) {
        rule.waitUntil(timeoutMillis = 10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(text).assertIsDisplayed()
    }
}
