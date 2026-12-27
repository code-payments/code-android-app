package com.flipcash.app.balance.internal

import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.flipcash.app.tokens.WithdrawEntry
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tokens.ui.SelectTokenViewModel
import com.flipcash.shared.transactionhistory.FeedSyncState
import com.flipcash.shared.transactionhistory.ProcessingWithdrawal
import com.flipcash.shared.transactionhistory.TransactionAvatar
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithLocalizedBalance
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Spec for the Money tab (frame node 13729:744): today's Wallet laid out as Money when the
 * group money shell is on, and unchanged when it is off. The screen is tall so every list item
 * composes and an absent element is really absent, not just scrolled away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class GroupMoneyShellSpecTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val events = mutableListOf<WalletViewModel.Event>()

    private val mints = listOf(
        "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v",
        "Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB",
        "DezXAZ8z7PnrnRJjz3wXBoRgixCa6xjnB7YaB1pPB263",
    )

    private fun usd(amount: Double, mint: Mint) = Fiat(amount, CurrencyCode.USD).let {
        LocalFiat(underlyingTokenAmount = it, nativeAmount = it, rate = Rate.oneToOne, mint = mint)
    }

    private fun tokens(count: Int): List<TokenWithLocalizedBalance> = List(count) { index ->
        val mint = Mint(mints[index])
        TokenWithLocalizedBalance(
            token = Token.usdf.copy(address = mint, name = "Currency $index"),
            balance = usd(10.0, mint),
            appreciation = usd(1.0, mint),
        )
    }

    private val activity = TransactionListItem(
        id = "010203",
        messageId = listOf<Byte>(1, 2, 3),
        title = "Tipped Sally The Streamer",
        timestamp = Instant.fromEpochSeconds(1700000000L),
        avatar = TransactionAvatar.Generic(),
        signedAmountPrefix = "+",
        amount = usd(20.0, Mint.usdf),
        fee = null,
        canCancel = false,
    )

    private var visibleRow: Long? = null

    private fun setWallet(
        money: Boolean,
        tokenCount: Int = 3,
        activities: List<TransactionListItem> = listOf(activity),
        processing: ProcessingWithdrawal? = null,
        withdrawEntry: WithdrawEntry = WithdrawEntry.Open,
    ) {
        val balanceState = WalletViewModel.State(
            receivedMoney = true,
            holdsBalance = true,
            feedSyncState = FeedSyncState.Synced,
            transactions = activities,
            processingWithdrawal = processing,
            withdrawEntry = withdrawEntry,
        )
        val tokenState = SelectTokenViewModel.State(
            purpose = TokenPurpose.Balance,
            tokens = tokens(tokenCount),
        )
        composeRule.setContent {
            FlipcashPreview {
                WalletScreenContent(
                    balanceState = balanceState,
                    tokenState = tokenState,
                    dispatchEvent = { events += it },
                    money = money,
                    onProcessingVisible = { startedAt ->
                        visibleRow = startedAt
                        AutoCloseable { visibleRow = null }
                    },
                    // The bar WalletScreen hands the tab; the classic wallet must not draw it.
                    topBar = { MoneyTitleBar(profileAvatar = {}, dispatchEvent = { events += it }) },
                )
            }
        }
    }

    // region Money layout

    @Test
    fun `money shows the Money title and the balance`() {
        setWallet(money = true)
        composeRule.onNodeWithText("Money").assertExists()
        composeRule.onNodeWithTag("money_balance").assertExists()
    }

    @Test
    fun `money counts the currencies held`() {
        setWallet(money = true, tokenCount = 3)
        composeRule.onNodeWithText("3 currencies", substring = true).assertExists()
    }

    @Test
    fun `money says 1 currency for a single currency`() {
        setWallet(money = true, tokenCount = 1)
        composeRule.onNodeWithText("1 currency", substring = true).assertExists()
        composeRule.onNodeWithText("1 currencies", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the currency count opens the token list`() {
        setWallet(money = true)
        composeRule.onNodeWithText("3 currencies", substring = true).performClick()
        assertEquals(
            WalletViewModel.Event.OpenScreen(AppRoute.Sheets.TokenSelection(TokenPurpose.Balance)),
            events.last(),
        )
    }

    @Test
    fun `Add Money opens Deposit USDC directly`() {
        setWallet(money = true)
        composeRule.onNodeWithText("Add Money").performClick()
        assertEquals(WalletViewModel.Event.PresentMoneyDeposit(Rate.oneToOne), events.last())
    }

    @Test
    fun `Withdraw opens today's withdrawal flow`() {
        setWallet(money = true)
        composeRule.onNodeWithText("Withdraw").performClick()
        assertEquals(
            WalletViewModel.Event.OpenScreen(AppRoute.Transfers.Withdrawal(preselectedMint = null)),
            events.last(),
        )
    }

    @Test
    fun `with nothing to withdraw Withdraw is a disabled secondary and Add Money stays enabled`() {
        setWallet(money = true, withdrawEntry = WithdrawEntry.NothingToWithdraw)
        composeRule.onNodeWithText("Withdraw").assertIsNotEnabled().performClick()
        composeRule.onNodeWithText("Add Money").assertIsEnabled()
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.OpenScreen>())
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.PresentWithdrawBelowFee>())
    }

    @Test
    fun `Withdraw below the fee shows the tray event in place of the flow`() {
        setWallet(money = true, withdrawEntry = WithdrawEntry.BelowFee("$0.25"))
        composeRule.onNodeWithText("Withdraw").assertIsEnabled().performClick()
        assertEquals(
            WalletViewModel.Event.PresentWithdrawBelowFee("$0.25", Rate.oneToOne),
            events.last(),
        )
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.OpenScreen>())
    }

    @Test
    fun `the classic wallet's Withdraw tile gives the same answers as the Money button`() {
        setWallet(money = false, withdrawEntry = WithdrawEntry.BelowFee("$0.25"))
        composeRule.onNodeWithText("Withdraw Dollars").performScrollTo().assertIsEnabled().performClick()
        assertEquals(
            WalletViewModel.Event.PresentWithdrawBelowFee("$0.25", Rate.oneToOne),
            events.last(),
        )
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.OpenScreen>())
    }

    @Test
    fun `the classic wallet's Withdraw tile does nothing with nothing to withdraw`() {
        setWallet(money = false, withdrawEntry = WithdrawEntry.NothingToWithdraw)
        composeRule.onNodeWithText("Withdraw Dollars").performScrollTo().assertIsNotEnabled().performClick()
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.OpenScreen>())
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.PresentWithdrawBelowFee>())
    }

    @Test
    fun `a withdrawal in flight shows Processing and holds Withdraw`() {
        val started = Clock.System.now()
        setWallet(money = true, processing = ProcessingWithdrawal(Fiat(10.0, CurrencyCode.USD), started))
        composeRule.onNodeWithText("Processing · Today").assertExists()
        composeRule.runOnIdle { assertEquals(started.toEpochMilliseconds(), visibleRow) }
        composeRule.onNodeWithText("Withdraw").assertIsNotEnabled().performClick()
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.OpenScreen>())
        composeRule.onNodeWithText("Add Money").assertIsEnabled()
    }

    @Test
    fun `a withdrawal in flight holds the classic wallet's Withdraw tile`() {
        setWallet(money = false, processing = ProcessingWithdrawal(Fiat(10.0, CurrencyCode.USD), Clock.System.now()))
        composeRule.runOnIdle { assertEquals(null, visibleRow) }
        composeRule.onNodeWithText("Withdraw Dollars").performScrollTo().assertIsNotEnabled().performClick()
        assertEquals(emptyList(), events.filterIsInstance<WalletViewModel.Event.OpenScreen>())
    }

    @Test
    fun `the classic wallet's Withdraw tile opens Withdraw`() {
        setWallet(money = false)
        composeRule.onNodeWithText("Withdraw Dollars").performScrollTo().performClick()
        assertEquals(1, events.filterIsInstance<WalletViewModel.Event.OpenScreen>().size)
    }

    @Test
    fun `the profile avatar opens You`() {
        setWallet(money = true)
        composeRule.onNodeWithTag("money_profile").performClick()
        // Every screen the tap opens: You, once, and not the old You tab as well. The wallet also
        // reports its activity preview size on its own, so only OpenScreen events are compared.
        assertEquals(
            listOf(WalletViewModel.Event.OpenScreen(AppRoute.Menu.OwnProfile)),
            events.filterIsInstance<WalletViewModel.Event.OpenScreen>(),
        )
    }

    @Test
    fun `money lists Recent Activity`() {
        setWallet(money = true)
        composeRule.onNodeWithText("Recent Activity").assertExists()
        composeRule.onNodeWithText("Tipped Sally The Streamer").assertExists()
    }

    // The preview is read one row past what a layout lists, so n rows here is n rows from the feed.
    private fun rows(count: Int) = List(count) { activity.copy(id = "0$it", title = "Activity $it") }

    private fun listedRows() = composeRule.onAllNodesWithText("Activity ", substring = true).fetchSemanticsNodes().size

    @Test
    fun `money Recent Activity header is plain text with See More under the rows`() {
        setWallet(money = true, activities = rows(11))
        val header = composeRule.onNodeWithText("Recent Activity")
        header.assertExists()
        // A heading, not a control: no click action, nothing to tap.
        header.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        header.assertHasNoClickAction()
        composeRule.onNodeWithTag("money_see_more").assertExists().assertHasClickAction()
        val row = composeRule.onNodeWithText("Activity 9").getBoundsInRoot()
        val seeMore = composeRule.onNodeWithTag("money_see_more").getBoundsInRoot()
        assertTrue(seeMore.top >= row.bottom, "See More under the last row, $row vs $seeMore")
    }

    @Test
    fun `See More opens the full activity history`() {
        setWallet(money = true, activities = rows(11))
        composeRule.onNodeWithTag("money_see_more").performClick()
        assertEquals(WalletViewModel.Event.OpenScreen(AppRoute.Sheets.ActivityHistory), events.last())
    }

    @Test
    fun `money with no activity has no See More`() {
        setWallet(money = true, activities = emptyList())
        composeRule.onNodeWithText("No activity yet").assertExists()
        composeRule.onNodeWithTag("money_see_more").assertDoesNotExist()
    }

    @Test
    fun `money with exactly ten rows and nothing behind them has no See More`() {
        setWallet(money = true, activities = rows(10))
        assertEquals(10, listedRows())
        composeRule.onNodeWithTag("money_see_more").assertDoesNotExist()
    }

    @Test
    fun `money with a row past the ten listed shows See More that reads as seeing all activity`() {
        setWallet(money = true, activities = rows(11))
        assertEquals(10, listedRows())
        composeRule.onNodeWithText("Activity 10").assertDoesNotExist()
        composeRule.onNodeWithTag("money_see_more").assertExists()
        // The label stays "See More" on screen; a screen reader hears where it goes.
        composeRule.onNodeWithContentDescription("See all activity").assertHasClickAction()
    }

    @Test
    fun `money with a single row has no See More`() {
        setWallet(money = true, activities = rows(1))
        assertEquals(1, listedRows())
        composeRule.onNodeWithTag("money_see_more").assertDoesNotExist()
    }

    @Test
    fun `the classic wallet keeps its tappable header and has no See More`() {
        setWallet(money = false, activities = rows(11))
        assertEquals(3, listedRows())
        composeRule.onNodeWithTag("money_see_more").assertDoesNotExist()
        composeRule.onNodeWithText("Recent").assertHasClickAction()
    }

    @Test
    fun `money drops the card stack and the tiles`() {
        setWallet(money = true)
        composeRule.onNodeWithTag("wallet_token_card_stack").assertDoesNotExist()
        composeRule.onNodeWithTag("wallet_tiles").assertDoesNotExist()
    }

    @Test
    fun `money has no appreciation or depreciation line`() {
        setWallet(money = true)
        composeRule.onNodeWithText("from appreciation", substring = true, useUnmergedTree = true)
            .assertDoesNotExist()
        composeRule.onNodeWithText("from depreciation", substring = true, useUnmergedTree = true)
            .assertDoesNotExist()
    }

    // endregion

    // region flag off

    @Test
    fun `the classic wallet keeps the card stack, the appreciation line and the tiles`() {
        setWallet(money = false)
        composeRule.onNodeWithTag("wallet_token_card_stack").assertExists()
        composeRule.onNodeWithTag("wallet_tiles").assertExists()
        composeRule.onNodeWithText("from appreciation", substring = true).assertExists()
    }

    @Test
    fun `the classic wallet has none of the Money layout`() {
        setWallet(money = false)
        composeRule.onNodeWithText("Money").assertDoesNotExist()
        composeRule.onNodeWithText("3 currencies", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("money_profile").assertDoesNotExist()
        composeRule.onNodeWithText("Recent Activity").assertDoesNotExist()
    }

    // endregion
}
