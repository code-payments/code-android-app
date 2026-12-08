package com.flipcash.app.balance.internal

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tokens.ui.SelectTokenViewModel
import com.flipcash.shared.transactionhistory.FeedSyncState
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

/**
 * The aggregate appreciation pill belongs to the classic wallet. The Money tab puts the currency
 * count (shown from two currencies) directly under the balance for a gain, a loss and no change, with no pill and no room left
 * for one, while the classic wallet reads its signed amount and label as before.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h2400dp")
class MoneyAppreciationTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")

    private fun usd(amount: Double) = Fiat(amount, CurrencyCode.USD).let {
        LocalFiat(underlyingTokenAmount = it, nativeAmount = it, rate = Rate.oneToOne, mint = mint)
    }

    private var money by mutableStateOf(false)

    private val otherMints = listOf(
        Mint("Es9vMFrzaCERmJfrF4H2FYD4KCoNkY11McCe8BenwNYB"),
        Mint("DezXAZ8z7PnrnRJjz3wXBoRgixCa6xjnB7YaB1pPB263"),
    )

    /**
     * One currency holding $27 that has moved by [appreciation], plus [extraCurrencies] empty ones
     * that add to the count and nothing to the balance. The 7 appears nowhere else on the Money tab,
     * so it finds the balance.
     */
    private fun setWallet(appreciation: Double, money: Boolean, extraCurrencies: Int = 0) {
        this.money = money
        val balanceState = WalletViewModel.State(
            receivedMoney = true,
            holdsBalance = true,
            feedSyncState = FeedSyncState.Synced,
        )
        val tokenState = SelectTokenViewModel.State(
            purpose = TokenPurpose.Balance,
            tokens = listOf(
                TokenWithLocalizedBalance(
                    token = Token.usdf.copy(address = mint, name = "Currency"),
                    balance = usd(27.0),
                    appreciation = usd(appreciation),
                )
            ) + otherMints.take(extraCurrencies).map { other ->
                TokenWithLocalizedBalance(
                    token = Token.usdf.copy(address = other, name = "Other"),
                    balance = usd(0.0),
                    appreciation = usd(0.0),
                )
            },
        )
        composeRule.setContent {
            FlipcashPreview {
                WalletScreenContent(
                    balanceState = balanceState,
                    tokenState = tokenState,
                    dispatchEvent = {},
                    money = this.money,
                    topBar = { MoneyTitleBar(profileAvatar = {}, dispatchEvent = {}) },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private val pillLabel = hasText("from appreciation") or hasText("from depreciation")

    /**
     * The pill as it reads: its signed amount, a space, then its label. The amount is drawn a Text
     * per character, so it is read off the text nodes on the label's line, left of the label.
     */
    private fun pillText(): String {
        val label = composeRule.onNode(pillLabel, useUnmergedTree = true).fetchSemanticsNode()
        val line = label.boundsInRoot
        val amount = composeRule.onRoot(useUnmergedTree = true).fetchSemanticsNode()
            .descendants()
            .filter { it.text().isNotEmpty() }
            .filter { it.boundsInRoot.right <= line.left && it.boundsInRoot.center.y in line.top..line.bottom }
            .sortedBy { it.boundsInRoot.left }
            .joinToString("") { it.text() }
        return "$amount ${label.text()}"
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> =
        children.flatMap { listOf(it) + it.descendants() }

    private fun SemanticsNode.text(): String =
        config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }

    /** Money with no pill: the count sits under the balance and Add Money under the count. */
    private fun assertMoneyHasNoPill(appreciation: Double) {
        setWallet(appreciation = appreciation, money = true, extraCurrencies = 1)

        composeRule.onNode(pillLabel, useUnmergedTree = true).assertDoesNotExist()

        val balance = composeRule.onNodeWithText("7", useUnmergedTree = true).getBoundsInRoot()
        val currencies = composeRule.onNodeWithText("2 currencies", substring = true).getBoundsInRoot()
        val addMoney = composeRule.onNodeWithText("Add Money").getBoundsInRoot()

        assertTrue(currencies.top >= balance.bottom, "count under the balance, $balance vs $currencies")
        assertTrue(addMoney.top >= currencies.bottom, "Add Money under the count, $currencies vs $addMoney")
        assertBalanceToCountGap()
    }

    /**
     * The count's text starts 10 dp under the balance's digits. The gap leaves nothing for a pill,
     * and it is the same whatever the wallet gained or lost.
     */
    private fun assertBalanceToCountGap() {
        val balance = composeRule.onNodeWithText("7", useUnmergedTree = true).getBoundsInRoot()
        val currencies = composeRule.onNodeWithText("2 currencies", useUnmergedTree = true).getBoundsInRoot()

        assertEquals(EXPECTED_GAP_DP, (currencies.top - balance.bottom).value, 0.5f, "balance to count text")
    }

    @Test
    fun `money has no pill and the count follows the balance for a gain`() =
        assertMoneyHasNoPill(appreciation = 3.0)

    @Test
    fun `money has no pill and the count follows the balance for a loss`() =
        assertMoneyHasNoPill(appreciation = -2.0)

    @Test
    fun `money has no pill and the count follows the balance for no change`() =
        assertMoneyHasNoPill(appreciation = 0.0)

    /**
     * A compact width halves the grid's x1. The gap under the balance stays the same. At xhdpi the
     * half-dp paddings land on whole pixels; at mdpi each would round up.
     */
    @Test
    @Config(qualifiers = "w320dp-h2400dp-xhdpi")
    fun `money's count sits the same distance under the balance at a compact width`() {
        setWallet(appreciation = 3.0, money = true, extraCurrencies = 1)

        composeRule.onNode(pillLabel, useUnmergedTree = true).assertDoesNotExist()
        assertBalanceToCountGap()
    }

    /** One currency has nothing to count: Add Money follows the balance directly, with no count row. */
    @Test
    fun `money with a single currency has no count and Add Money follows the balance`() {
        setWallet(appreciation = 3.0, money = true)

        composeRule.onNode(pillLabel, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithTag("money_currencies").assertDoesNotExist()
        composeRule.onNodeWithText("1 currency", substring = true).assertDoesNotExist()

        val balance = composeRule.onNodeWithText("7", useUnmergedTree = true).getBoundsInRoot()
        val addMoney = composeRule.onNodeWithText("Add Money").getBoundsInRoot()
        assertTrue(addMoney.top >= balance.bottom, "Add Money under the balance, $balance vs $addMoney")
    }

    @Test
    fun `the classic wallet reads a gain with its appreciation label`() {
        setWallet(appreciation = 3.0, money = false)

        assertEquals("+$3.00 from appreciation", pillText())
    }

    @Test
    fun `the classic wallet reads a loss with its depreciation label`() {
        setWallet(appreciation = -2.0, money = false)

        assertEquals("-$2.00 from depreciation", pillText())
        composeRule.onNodeWithText("from appreciation").assertDoesNotExist()
    }

    /** Turning the Money layout on over the same state takes the classic wallet's pill away. */
    @Test
    fun `turning money on removes the pill the classic wallet drew`() {
        setWallet(appreciation = 3.0, money = false)
        assertEquals("+$3.00 from appreciation", pillText())

        money = true
        composeRule.waitForIdle()

        composeRule.onNode(pillLabel, useUnmergedTree = true).assertDoesNotExist()
    }

    private companion object {
        /** The gap the Money header keeps under the balance, in dp, as on iOS. */
        const val EXPECTED_GAP_DP = 10f
    }
}
