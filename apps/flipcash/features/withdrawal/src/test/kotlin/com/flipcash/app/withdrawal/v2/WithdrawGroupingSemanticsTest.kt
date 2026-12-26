package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.flipcash.features.withdrawal.R
import com.flipcash.shared.payments.withdrawal.WithdrawalReceipt
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.PublicKey
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a screen reader gets from the receipt, the Breakdown rows and the 3.5c callout: the receipt title as a
 * heading, the amount on one line, and each row or callout read as one item instead of loose fragments.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class WithdrawGroupingSemanticsTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private fun receipt(netUsdcCents: Long) = WithdrawalReceipt(
        authorizationId = "auth",
        netUsdMicros = netUsdcCents * 10_000,
        netUsdcCents = netUsdcCents,
        destination = PublicKey(List(32) { (it + 1).toByte() }),
        destinationOwner = PublicKey(List(32) { (it + 1).toByte() }),
    )

    private fun showReceipt(netUsdcCents: Long, width: Int? = null) {
        composeTestRule.setContent {
            DesignSystem {
                Box(if (width != null) Modifier.requiredWidth(width.dp) else Modifier) {
                    WithdrawReceiptContent(receipt(netUsdcCents), onDone = {})
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun lineCountOf(tag: String, within: Int): Int {
        val node = composeTestRule.onNodeWithTag(tag).fetchSemanticsNode()
        val widthDp = node.size.width / composeTestRule.density.density
        assertTrue(widthDp <= within, "the amount is laid out inside the $within dp it was given, was $widthDp")
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().lineCount
    }

    @Test
    fun `the receipt title is a heading`() {
        showReceipt(21_379)
        composeTestRule.onNodeWithTag("withdraw-receipt-title")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `a large amount stays on one line`() {
        showReceipt(netUsdcCents = 99_999_999_999, width = 220)
        assertEquals(1, lineCountOf("withdraw-receipt-amount", within = 220))
    }

    @Test
    fun `a short amount keeps its full size`() {
        showReceipt(netUsdcCents = 21_379, width = 360)
        assertEquals(1, lineCountOf("withdraw-receipt-amount", within = 360))
    }

    @Test
    fun `a Breakdown row reads as one item with its name and amount`() {
        composeTestRule.setContent {
            DesignSystem {
                WithdrawBreakdownContent(
                    rows = List(3) {
                        BreakdownRow(
                            source = "tok-$it",
                            name = "Coin $it",
                            usedMicros = 1_000_000L * (it + 1),
                            balanceMicros = 4_000_000L * (it + 1),
                            partial = false,
                            image = "https://img/coin-$it.png",
                        )
                    },
                    totalMicros = 10_000_000,
                    currencyCode = CurrencyCode.USD,
                    onBack = {},
                    bottomInsets = WindowInsets(0, 0, 0, 0),
                )
            }
        }
        composeTestRule.waitForIdle()
        val rows = composeTestRule.onAllNodesWithTag(BREAKDOWN_ROW_TAG)
        rows.fetchSemanticsNodes().forEachIndexed { i, node ->
            val texts = (node.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).map { it.text }
            assertTrue("Coin $i" in texts, "row $i carries its name, was $texts")
            assertEquals(2, texts.size, "row $i carries its name and its amount together, was $texts")
        }
    }

    @Test
    fun `the changed callout reads as one item`() {
        composeTestRule.setContent {
            DesignSystem {
                WithdrawReviewContent(
                    state = readyReviewState().copy(
                        phase = ReviewPhase.Dropped,
                        drop = QuoteDrop(previousCents = 21_379, newCents = 20_929),
                    ),
                    onConfirm = {},
                    onAccept = {},
                    onShowBreakdown = {},
                    onShowFeesInfo = {},
                    onBack = {},
                )
            }
        }
        composeTestRule.waitForIdle()
        val node = composeTestRule.onNodeWithTag("withdraw-review-callout").fetchSemanticsNode()
        val texts = (node.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).map { it.text }
        assertEquals(2, texts.size, "the callout carries its title and its body together, was $texts")
    }

    @Test
    fun `a Breakdown row's icon is 30 dp, 12 dp before the name, centred, and says nothing to TalkBack`() {
        composeTestRule.setContent {
            DesignSystem {
                WithdrawBreakdownContent(
                    rows = listOf(
                        BreakdownRow(
                            source = "tok-0",
                            name = "Coin 0",
                            usedMicros = 1_000_000,
                            balanceMicros = 4_000_000,
                            partial = false,
                            image = null,
                        ),
                    ),
                    totalMicros = 10_000_000,
                    currencyCode = CurrencyCode.USD,
                    onBack = {},
                    bottomInsets = WindowInsets(0, 0, 0, 0),
                )
            }
        }
        composeTestRule.waitForIdle()
        val icon = composeTestRule.onAllNodes(hasTestTag(BREAKDOWN_ICON_TAG), useUnmergedTree = true).onFirst()
        val name = composeTestRule.onAllNodes(hasText("Coin 0"), useUnmergedTree = true).onFirst()
        val row = composeTestRule.onNodeWithTag(BREAKDOWN_ROW_TAG)
        val iconBox: DpRect = icon.getBoundsInRoot()
        val nameBox: DpRect = name.getBoundsInRoot()
        val rowBox: DpRect = row.getBoundsInRoot()
        assertEquals(30f, iconBox.width.value, 0.5f)
        assertEquals(30f, iconBox.height.value, 0.5f)
        assertEquals(12f, nameBox.left.value - iconBox.right.value, 0.5f, "12 dp between icon and name")
        assertEquals(rowBox.top.value + rowBox.height.value / 2, iconBox.top.value + iconBox.height.value / 2, 0.5f)
        val config = icon.fetchSemanticsNode().config
        assertTrue(
            config.getOrNull(SemanticsProperties.ContentDescription) == null,
            "the icon carries no description of its own",
        )
    }
}
