package com.flipcash.app.tokens.internal

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.cardexpand.CardExpansionController
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.CurrencyShortcut
import com.flipcash.app.core.tokens.TokenPurpose
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tokens.CardExpandHostLayout
import com.flipcash.app.tokens.TokenSelectScreen
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithLocalizedBalance
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The currencies screen ("N currencies >" on the Money tab, node 13729:744)
 * draws the wallet's card deck, and a tapped card opens its currency over the deck through the
 * same card-expand host the wallet uses. The overlay is swapped for a tagged box: the real one
 * needs Hilt, and what is under test is that the host draws something for the tapped mint.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class CurrenciesDeckTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val tokens = listOf(Token.usdf, Token.usdc).mapIndexed { index, token ->
        TokenWithLocalizedBalance(
            token = token,
            balance = LocalFiat(
                usdf = Fiat(quarks = 1_000_000L),
                nativeAmount = Fiat(fiat = 1.0, currencyCode = CurrencyCode.USD),
            ),
            displayName = "Token $index",
        )
    }

    @Test
    fun `the Money tab's currencies screen draws the deck`() {
        assertTrue(showsCurrencyDeck(TokenPurpose.Balance))
    }

    @Test
    fun `the other pickers keep the list`() {
        assertFalse(showsCurrencyDeck(TokenPurpose.Select))
        assertFalse(showsCurrencyDeck(TokenPurpose.Deposit))
    }

    @Test
    fun `a restored withdrawal picker returns to the opener without starting a withdrawal`() {
        val restored = AppRoute.Sheets.TokenSelection(TokenPurpose.Withdraw)
        val stack = NavBackStack<NavKey>(AppRoute.Tabs.Wallet, restored)
        val navigator = CodeNavigator(stack, EmptyCodeNavigator.resultStore, onRootReached = {})
        composeRule.setContent {
            CompositionLocalProvider(LocalCodeNavigator provides navigator) {
                TokenSelectScreen(restored.purpose)
            }
        }
        composeRule.runOnIdle { assertEquals(listOf<NavKey>(AppRoute.Tabs.Wallet), stack.toList()) }
    }

    @Test
    fun `the deck draws a card for each currency`() {
        setDeck(CardExpansionController())

        composeRule.onNodeWithTag(StackTag).assertExists()
        assertEquals(tokens.size, composeRule.onAllNodes(isCard).fetchSemanticsNodes().size)
    }

    // region shortcut tiles

    @Test
    fun `no currencies draws no tiles`() {
        setContent(tokens = emptyList())

        composeRule.onNodeWithTag(StackTag).assertDoesNotExist()
        assertNoTiles()
    }

    @Test
    fun `currencies still loading draw no tiles`() {
        setContent(tokens = null)

        assertNoTiles()
    }

    @Test
    fun `a single currency draws both tiles below its card`() {
        setContent(tokens = tokens.take(1))

        CurrencyShortcut.entries.forEach { composeRule.onNodeWithTag(it.tileTag).assertIsDisplayed() }
        val card = composeRule.onAllNodes(isCard)[0].getUnclippedBoundsInRoot()
        val tile = composeRule.onNodeWithTag(CurrencyShortcut.CreateCurrency.tileTag).getUnclippedBoundsInRoot()
        assertTrue(tile.top >= card.bottom, "tiles sit below the card")
    }

    @Test
    fun `tiles read create first, then the leaderboard`() {
        setContent(tokens = tokens.take(1))

        val create = composeRule.onNodeWithTag(CurrencyShortcut.CreateCurrency.tileTag).getUnclippedBoundsInRoot()
        val leaderboard = composeRule.onNodeWithTag(CurrencyShortcut.Leaderboard.tileTag).getUnclippedBoundsInRoot()
        assertTrue(create.left < leaderboard.left)
        assertEquals(listOf(CurrencyShortcut.CreateCurrency, CurrencyShortcut.Leaderboard), CurrencyShortcut.entries)
    }

    @Test
    fun `many currencies keep the tiles below the whole stack`() {
        setContent(tokens = manyTokens)
        composeRule.onNodeWithTag(StackTag)
            .performScrollToNode(hasTestTag(CurrencyShortcut.Leaderboard.tileTag))
        pump()

        CurrencyShortcut.entries.forEach { composeRule.onNodeWithTag(it.tileTag).assertIsDisplayed() }
        val tileTop = composeRule.onNodeWithTag(CurrencyShortcut.Leaderboard.tileTag).getUnclippedBoundsInRoot().top
        val lowestCard = composeRule.onAllNodes(isCard).fetchSemanticsNodes().size
        assertEquals(manyTokens.size, lowestCard)
        composeRule.onAllNodes(isCard).fetchSemanticsNodes().indices.forEach { i ->
            assertTrue(composeRule.onAllNodes(isCard)[i].getUnclippedBoundsInRoot().bottom <= tileTop)
        }
    }

    @Test
    fun `the tiles open the create and leaderboard routes`() {
        val opened = mutableListOf<AppRoute>()
        setContent(tokens = manyTokens, onShortcut = { opened += it.route })
        composeRule.onNodeWithTag(StackTag)
            .performScrollToNode(hasTestTag(CurrencyShortcut.Leaderboard.tileTag))

        composeRule.onNodeWithTag(CurrencyShortcut.CreateCurrency.tileTag).performClick()
        composeRule.onNodeWithTag(CurrencyShortcut.Leaderboard.tileTag).performClick()

        assertEquals(listOf(AppRoute.Token.CurrencyCreator, AppRoute.Token.Discovery), opened)
    }

    @Test
    fun `tile tags are the snake_case ids the Maestro flows use`() {
        assertEquals(
            listOf("wallet_tile_create_currency", "wallet_tile_discover_currencies"),
            CurrencyShortcut.entries.map { it.tileTag },
        )
    }

    // endregion

    @Test
    fun `tapping a card opens that currency over the deck`() {
        val controller = CardExpansionController()
        setDeck(controller)

        openCard(index = 1)

        composeRule.onNodeWithTag(overlayTag(Token.usdc.address)).assertExists()
        assertEquals(Token.usdc.address, controller.expandedKey)
        assertEquals(1f, controller.progress.value)
    }

    @Test
    fun `back closes the open currency into the deck`() {
        val controller = CardExpansionController()
        setDeck(controller)
        openCard(index = 1)
        composeRule.onNodeWithTag(overlayTag(Token.usdc.address)).assertExists()

        composeRule.runOnUiThread { composeRule.activity.onBackPressedDispatcher.onBackPressed() }
        pump()

        composeRule.onNodeWithTag(overlayTag(Token.usdc.address)).assertDoesNotExist()
        assertNull(controller.expandedKey)
        assertEquals(0f, controller.progress.value)
    }

    private val manyTokens = (0 until 8).map { index ->
        tokens[0].copy(displayName = "Token $index")
    }

    private val isCard = hasClickAction() and
        !hasTestTag(CurrencyShortcut.CreateCurrency.tileTag) and
        !hasTestTag(CurrencyShortcut.Leaderboard.tileTag)

    private fun assertNoTiles() = CurrencyShortcut.entries.forEach {
        composeRule.onNodeWithTag(it.tileTag).assertDoesNotExist()
    }

    private fun setContent(
        tokens: List<TokenWithLocalizedBalance>?,
        onShortcut: (CurrencyShortcut) -> Unit = {},
    ) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashPreview {
                CurrenciesContent(
                    tokens = tokens,
                    controller = remember { CardExpansionController() },
                    onShortcut = onShortcut,
                    modifier = Modifier.testTag(StackTag),
                )
            }
        }
        pump()
    }

    private fun setDeck(controller: CardExpansionController) {
        // The card's async icon keeps scheduling work, so drive frames rather than waiting for idle.
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashPreview {
                CardExpandHostLayout(
                    controller = controller,
                    overlay = { _, mint, _ ->
                        Box(Modifier.fillMaxSize().testTag(overlayTag(mint)))
                    },
                ) {
                    CurrenciesDeck(
                        tokens = tokens,
                        controller = controller,
                        onShortcut = {},
                        modifier = Modifier.testTag(StackTag),
                    )
                }
            }
        }
        pump()
    }

    private fun openCard(index: Int) {
        composeRule.onAllNodes(isCard)[index].performSemanticsAction(SemanticsActions.OnClick)
        pump()
    }

    // Long enough for the expand and collapse tweens to finish.
    private fun pump() = composeRule.mainClock.advanceTimeBy(2_000L)

    private fun overlayTag(mint: Mint) = "overlay_${mint.base58()}"

    private companion object {
        const val StackTag = "currencies_deck"
    }
}
