package com.flipcash.app.balance.internal

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tokens.ui.SelectTokenViewModel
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
import kotlin.time.Instant

/**
 * The Money tab's placeholder for a withdrawal in flight takes one of its ten rows, so the list never
 * runs past its cap with the placeholder on top of ten feed rows. The preview holds one row past the
 * cap (see WalletViewModel), so eleven feed rows mean history lies beyond what shows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h800dp")
class MoneyPlaceholderWindowTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")

    private fun usd(amount: Double, mint: Mint) = Fiat(amount, CurrencyCode.USD).let {
        LocalFiat(underlyingTokenAmount = it, nativeAmount = it, rate = Rate.oneToOne, mint = mint)
    }

    private fun activity(count: Int) = List(count) { index ->
        TransactionListItem(
            id = "row$index",
            messageId = listOf(index.toByte()),
            title = "Activity $index",
            timestamp = Instant.fromEpochSeconds(1700000000L - index * 60L),
            avatar = TransactionAvatar.Generic(),
            signedAmountPrefix = "+",
            amount = usd(1.0 + index, Mint.usdf),
            fee = null,
            canCancel = false,
        )
    }

    private fun setMoney(rows: Int, processing: ProcessingWithdrawal?) {
        val balanceState = WalletViewModel.State(
            receivedMoney = true,
            holdsBalance = true,
            transactions = activity(rows),
            processingWithdrawal = processing,
        )
        val tokenState = SelectTokenViewModel.State(
            purpose = TokenPurpose.Balance,
            tokens = listOf(
                TokenWithLocalizedBalance(
                    token = Token.usdf.copy(address = mint),
                    balance = usd(10.0, mint),
                    appreciation = usd(1.0, mint),
                )
            ),
        )
        composeRule.setContent {
            FlipcashPreview {
                WalletScreenContent(
                    balanceState = balanceState,
                    tokenState = tokenState,
                    dispatchEvent = {},
                    money = true,
                    topBar = { MoneyTitleBar(profileAvatar = {}, dispatchEvent = {}) },
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun scrollToEnd() =
        repeat(4) { composeRule.onNodeWithTag("wallet_content").performTouchInput { swipeUp() } }

    @Test
    fun `the placeholder takes a row of ten and See More stays offered`() {
        // The unrelated feed rows are generic activity, so none of them is the withdrawal.
        setMoney(rows = 11, processing = ProcessingWithdrawal(Fiat(10.0, CurrencyCode.USD), Instant.fromEpochSeconds(1700000000L)))

        scrollToEnd()
        composeRule.onNodeWithText("Processing", substring = true).assertExists()
        composeRule.onNodeWithText("Activity 8").assertExists()
        composeRule.onNodeWithText("Activity 9").assertDoesNotExist()
        composeRule.onNodeWithTag("money_see_more").assertExists()
    }

    @Test
    fun `without a placeholder all ten rows show`() {
        setMoney(rows = 11, processing = null)

        scrollToEnd()
        composeRule.onNodeWithText("Processing", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("Activity 9").assertExists()
        composeRule.onNodeWithText("Activity 10").assertDoesNotExist()
        composeRule.onNodeWithTag("money_see_more").assertExists()
    }
}
