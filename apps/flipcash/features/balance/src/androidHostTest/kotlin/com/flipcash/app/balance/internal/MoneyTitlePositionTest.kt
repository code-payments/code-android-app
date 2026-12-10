package com.flipcash.app.balance.internal

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.performTouchInput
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
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.padding
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tokens.ui.SelectTokenViewModel
import com.flipcash.shared.transactionhistory.FeedSyncState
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
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.TabLargeTitle
import com.getcode.ui.components.TabTitleDefaults
import com.getcode.ui.components.TabTopAppBar
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * Under Group Money, Groups and Money sit side by side in the nav bar, so switching tabs must leave
 * the title where it is. The Groups tab's bar and title row (the title as the first row of a list
 * padded by the bar's height) are drawn over the Money tab, both filling the same root,
 * and the two titles and end controls are compared where they land.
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
                    GroupsTitleRow(title = "Money")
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

    /** Where the chat list rests its title row: under the status bar and the bar's row. */
    @androidx.compose.runtime.Composable
    private fun GroupsTitleRow(title: String) {
        Box(Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(top = TabTitleDefaults.BarRowHeight)) {
            TabLargeTitle(title = title)
        }
    }

    private fun activity(count: Int) = List(count) { index ->
        TransactionListItem(
            id = "row$index",
            messageId = listOf(index.toByte()),
            title = "Activity $index",
            timestamp = Instant.fromEpochSeconds(1700000000L - index * 60L),
            avatar = TransactionAvatar.Generic(),
            signedAmountPrefix = "+",
            amount = usd(1.0 + index),
            fee = null,
            canCancel = false,
        )
    }

    private fun setTabs(rows: Int = 0) {
        val balanceState = WalletViewModel.State(
            receivedMoney = true,
            holdsBalance = true,
            feedSyncState = FeedSyncState.Synced,
            transactions = activity(rows),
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
                    // The Groups tab's bar and resting title, as ChatsTitleBar and the chat list draw
                    // them under Group Money.
                    Box(Modifier.fillMaxSize()) {
                        TabTopAppBar(actions = { AppBarDefaults.Add {} })
                        GroupsTitleRow(title = "Groups")
                    }
                    Box(Modifier.fillMaxSize()) {
                        WalletScreenContent(
                            balanceState = balanceState,
                            tokenState = tokenState,
                            dispatchEvent = {},
                            money = true,
                            topBar = { MoneyTitleBar(profileAvatar = {}, dispatchEvent = {}) },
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

    /** The bar's bottom: its row is centred on the [avatar]. */
    private fun barBottom(avatar: DpRect) = avatar.centerY + TabTitleDefaults.BarRowHeight / 2

    @Test
    fun `at rest the Money title is on the keyline, under the avatar's row, at M3's open size`() {
        setTabs()

        val node = composeRule.onNodeWithTag("money_title")
        val title = node.getBoundsInRoot()
        val avatar = composeRule.onNodeWithTag("money_profile").getBoundsInRoot()
        val seen = "title $title, avatar $avatar"
        // The list is padded by the theme's inset; the title row reaches through it to M3's keyline.
        assertEquals(16f, title.left.value, 0.5f, "start, $seen")
        assertEquals(barBottom(avatar).value, title.top.value, 0.5f, "top at the bar's bottom, $seen")
        // M3's large flexible bar's open title, as code/cash's LargeTitleTopAppBar draws it.
        assertEquals(36.sp, node.textStyle().fontSize, "font size")
        assertEquals(44.sp, node.textStyle().lineHeight, "line height")
    }

    @Test
    fun `the Money title scrolls away with the tab while the avatar stays, and is back at the top`() {
        setTabs(rows = WalletViewModel.MONEY_PREVIEW_COUNT)
        val titleAtRest = composeRule.onNodeWithTag("money_title").getBoundsInRoot()
        val avatarAtRest = composeRule.onNodeWithTag("money_profile").getBoundsInRoot()

        // A finger drags the tab up, held still before lifting so no fling follows.
        val dy = 300f * composeRule.density.density
        fun drag(by: Float) = composeRule.onNodeWithTag("wallet_content").performTouchInput {
            down(center)
            repeat(40) { moveBy(Offset(0f, by / 40), delayMillis = 16) }
            repeat(10) { moveBy(Offset.Zero, delayMillis = 16) }
            up()
        }
        drag(-dy)
        composeRule.waitForIdle()
        val scrolled = composeRule.onNodeWithTag("money_title").getBoundsInRoot()
        assertTrue(scrolled.bottom <= titleAtRest.top, "title scrolled off the top: at rest $titleAtRest, now $scrolled")
        assertEquals(avatarAtRest, composeRule.onNodeWithTag("money_profile").getBoundsInRoot(), "avatar, scrolled")

        drag(dy * 1.5f)
        composeRule.waitForIdle()
        assertEquals(titleAtRest, composeRule.onNodeWithTag("money_title").getBoundsInRoot(), "title, back at the top")
        assertEquals(avatarAtRest, composeRule.onNodeWithTag("money_profile").getBoundsInRoot(), "avatar, back at the top")
    }

    // Robolectric draws no status bar, so the list's top padding (the bar's height) is otherwise
    // just the bar's row. A bar 24dp taller stands in for one, so the loading title's padding and
    // the loaded list's are both exercised.
    @Test
    fun `under a status bar the loading title sits where the loaded one does`() {
        var loaded by mutableStateOf(false)
        composeRule.setContent {
            FlipcashPreview {
                WalletScreenContent(
                    balanceState = WalletViewModel.State(
                        receivedMoney = true,
                        holdsBalance = true,
                        feedSyncState = FeedSyncState.Synced,
                    ),
                    tokenState = if (loaded) tokenState() else tokenState().copy(tokens = null),
                    dispatchEvent = {},
                    money = true,
                    topBar = {
                        Box(Modifier.padding(top = 24.dp)) {
                            MoneyTitleBar(profileAvatar = {}, dispatchEvent = {})
                        }
                    },
                )
            }
        }
        composeRule.waitForIdle()
        val loading = composeRule.onNodeWithTag("money_title").getBoundsInRoot()
        val avatar = composeRule.onNodeWithTag("money_profile").getBoundsInRoot()

        loaded = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("wallet_content").assertExists()
        val title = composeRule.onNodeWithTag("money_title").getBoundsInRoot()

        assertEquals(loading, title, "title, loading then loaded")
        assertEquals(barBottom(avatar).value, title.top.value, 0.5f, "top at the bar's bottom, title $title, avatar $avatar")
        assertTrue(title.top > 24.dp, "title below the stand-in status bar: $title")
    }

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
     * The avatar takes Add's slot in the bar's row: the two centre on the same point, Add's button
     * around its glyph and the avatar's 48dp target around its 32dp photo.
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
