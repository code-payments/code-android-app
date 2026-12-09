package com.flipcash.app.balance.internal

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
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
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.LargeTitleTopAppBar
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Under Group Money, Groups and Money sit side by side in the nav bar, so switching tabs must leave
 * the title where it is. The Groups tab's bar is drawn over the Money tab, both filling the same
 * root, and the two titles and end controls are compared where they land.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class MoneyTitlePositionTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val mint = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")

    private fun usd(amount: Double) = Fiat(amount, CurrencyCode.USD).let {
        LocalFiat(underlyingTokenAmount = it, nativeAmount = it, rate = Rate.oneToOne, mint = mint)
    }

    /** The classic shell's wallet, with no Money bar handed to it: it titles itself. */
    private fun setWallet() {
        composeRule.setContent {
            FlipcashPreview {
                Box(Modifier.fillMaxSize()) {
                    LargeTitleTopAppBar(title = "Money", scrollBehavior = null)
                    WalletScreenContent(
                        balanceState = WalletViewModel.State(
                            receivedMoney = true,
                            holdsBalance = true,
                            feedSyncState = FeedSyncState.Synced,
                        ),
                        tokenState = tokenState(),
                        dispatchEvent = {},
                        money = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun tokenState() = SelectTokenViewModel.State(
        purpose = TokenPurpose.Balance,
        tokens = listOf(
            TokenWithLocalizedBalance(
                token = Token.usdf.copy(address = mint),
                balance = usd(10.0),
                appreciation = usd(1.0),
            )
        ),
    )

    private fun setTabs() {
        val balanceState = WalletViewModel.State(
            receivedMoney = true,
            holdsBalance = true,
            feedSyncState = FeedSyncState.Synced,
        )
        val tokenState = SelectTokenViewModel.State(
            purpose = TokenPurpose.Balance,
            tokens = listOf(
                TokenWithLocalizedBalance(
                    token = Token.usdf.copy(address = mint),
                    balance = usd(10.0),
                    appreciation = usd(1.0),
                )
            ),
        )
        composeRule.setContent {
            FlipcashPreview {
                Box(Modifier.fillMaxSize()) {
                    // The Groups tab's bar, as ChatsTitleBar draws it under Group Money.
                    Box(Modifier.fillMaxSize()) {
                        LargeTitleTopAppBar(
                            title = "Groups",
                            scrollBehavior = null,
                            actions = { AppBarDefaults.Add {} },
                        )
                    }
                    Box(Modifier.fillMaxSize()) {
                        WalletScreenContent(
                            balanceState = balanceState,
                            tokenState = tokenState,
                            dispatchEvent = {},
                            money = true,
                            topBar = { scroll -> MoneyTitleBar(profileAvatar = {}, dispatchEvent = {}, scrollBehavior = scroll) },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun SemanticsNodeInteraction.textStyle(): TextStyle {
        val layouts = mutableListOf<TextLayoutResult>()
        fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single().layoutInput.style
    }

    private val DpRect.centerY get() = (top + bottom) / 2

    @Test
    fun `the Money title lands where the Groups title does`() {
        setTabs()

        val groups = composeRule.onNodeWithText("Groups")
        val money = composeRule.onNodeWithText("Money")
        val groupsBounds = groups.getBoundsInRoot()
        val moneyBounds = money.getBoundsInRoot()
        val seen = "Groups $groupsBounds, Money $moneyBounds"

        assertEquals(groupsBounds.left, moneyBounds.left, "start, $seen")
        assertEquals(groupsBounds.top, moneyBounds.top, "top, $seen")
        assertEquals(groupsBounds.bottom, moneyBounds.bottom, "bottom, $seen")
        assertEquals(groups.textStyle().fontSize, money.textStyle().fontSize, "font size")
    }

    /** Every tab home has a large title (redesign plan §0): the classic wallet's sits where Money's does. */
    @Test
    fun `the classic wallet titles itself where Money's title sits`() {
        setWallet()

        val money = composeRule.onNodeWithText("Money").getBoundsInRoot()
        val wallet = composeRule.onNodeWithTag("wallet_title").getBoundsInRoot()
        val seen = "Money $money, Wallet $wallet"
        assertEquals(money.left, wallet.left, "start, $seen")
        assertEquals(money.bottom, wallet.bottom, "bottom, $seen")
    }

    /**
     * The avatar takes Add's slot in the bar's top row: the two centre on the same point, Add's
     * button around its glyph and the avatar's 48dp target around its 32dp photo. The large title
     * sits in its own row below.
     */
    @Test
    fun `the profile avatar lands where Add does`() {
        setTabs()

        val add = composeRule.onNodeWithTag("action_add").getBoundsInRoot()
        val avatar = composeRule.onNodeWithTag("money_profile").getBoundsInRoot()
        val seen = "Add $add, avatar $avatar"

        assertEquals((add.left + add.right) / 2, (avatar.left + avatar.right) / 2, "centre x, $seen")
        assertEquals(add.centerY, avatar.centerY, "centre y, $seen")
        // The whole 48dp target takes the tap, not only the photo inside it. (Add's node reports
        // its 40dp state layer; M3 grows its touch to 48dp around that.)
        assertTrue(avatar.right - avatar.left >= 48.dp, "width, $seen")
        assertTrue(avatar.bottom - avatar.top >= 48.dp, "height, $seen")
    }
}
