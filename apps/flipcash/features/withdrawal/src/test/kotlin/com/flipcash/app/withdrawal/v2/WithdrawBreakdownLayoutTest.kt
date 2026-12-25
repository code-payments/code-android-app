package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.theme.CodeTheme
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
 * 3.7 as the frame draws it: the total large at the top, the lead under it, then plain rows with the icon one
 * inset from the screen edge, the name 12 dp after it, and a part-used row's "used of balance" small under
 * its name while its right side reads the amount used.
 *
 * Left at mdpi, so a dp is a pixel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class WithdrawBreakdownLayoutTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var inset = 0f

    private fun row(n: Int, partial: Boolean = false, name: String = "Coin $n") = BreakdownRow(
        source = "tok-$n",
        name = name,
        usedMicros = 1_000_000L * (n + 1),
        balanceMicros = 4_000_000L * (n + 1),
        partial = partial,
        image = null,
    )

    private fun show(
        rows: List<BreakdownRow>,
        totalMicros: Long = 10_000_000,
        fontScale: Float? = null,
    ) {
        rule.setContent {
            DesignSystem {
                inset = CodeTheme.dimens.inset.value
                val density = LocalDensity.current
                val scaled = if (fontScale == null) density else Density(density.density, fontScale)
                CompositionLocalProvider(LocalDensity provides scaled) {
                    WithdrawBreakdownContent(
                        rows = rows,
                        totalMicros = totalMicros,
                        currencyCode = CurrencyCode.USD,
                        onBack = {},
                        bottomInsets = WindowInsets(0, 0, 0, 0),
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun textsOf(tag: String): List<String> =
        rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map { node ->
            (node.config.getOrNull(SemanticsProperties.Text) ?: emptyList()).joinToString("") { it.text }
        }

    private fun boundsOf(tag: String): List<DpRect> =
        rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().indices.map {
            rule.onAllNodesWithTag(tag, useUnmergedTree = true)[it].getBoundsInRoot()
        }

    private fun lineCountOf(tag: String): Int {
        val node = rule.onAllNodesWithTag(tag, useUnmergedTree = true).onFirst().fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        return results.single().lineCount
    }

    @Test
    fun theTotalIsTheFigureTheFlowHoldsAndSitsAboveTheLeadAndTheRows() {
        // 10.00 is not the rows' sum (1 + 2): the screen shows what it was given and adds nothing up itself.
        show(List(2) { row(it) }, totalMicros = 10_000_000)

        assertEquals(listOf("$10.00"), textsOf(BREAKDOWN_TOTAL_TAG))
        val total = boundsOf(BREAKDOWN_TOTAL_TAG).single()
        val lead = boundsOf(BREAKDOWN_LEAD_TAG).single()
        val firstRow = boundsOf(BREAKDOWN_ROW_TAG).first()
        assertTrue(total.bottom <= lead.top, "the total is above the lead: $total $lead")
        assertTrue(lead.bottom <= firstRow.top, "the lead is above the rows: $lead $firstRow")
        assertEquals(inset, total.left.value, 0.5f, "the total starts at the inset")
        assertEquals(inset, lead.left.value, 0.5f, "the lead starts at the inset")
    }

    @Test
    fun aLargeTotalStaysOnOneLine() {
        show(List(1) { row(it) }, totalMicros = 99_999_999_999_000_000)
        assertEquals(1, lineCountOf(BREAKDOWN_TOTAL_TAG))
    }

    @Test
    fun aRowIsAtLeast62DpWithItsIconAtTheInsetAndItsNameTwelveAfterIt() {
        show(List(3) { row(it) })

        val rows = boundsOf(BREAKDOWN_ROW_TAG)
        val icons = boundsOf(BREAKDOWN_ICON_TAG)
        assertEquals(3, rows.size)
        rows.forEachIndexed { i, row ->
            assertTrue(row.height.value >= 62f, "row $i is ${row.height.value} dp tall")
            assertEquals(0f, row.left.value, 0.5f, "row $i runs from the screen edge")
            assertEquals(inset, icons[i].left.value, 0.5f, "row $i icon sits one inset in")
            assertEquals(30f, icons[i].width.value, 0.5f)
        }
        rows.zipWithNext { above, below ->
            assertEquals(above.bottom.value, below.top.value, 0.5f, "rows stack with nothing between them")
        }
        val name = rule.onAllNodes(hasTestTag(BREAKDOWN_NAME_TAG), useUnmergedTree = true).onFirst().getBoundsInRoot()
        assertEquals(icons[0].right.value + 12f, name.left.value, 0.5f, "the name starts 12 dp after the icon")
        assertEquals(inset + 30f + 12f, name.left.value, 0.5f)
    }

    @Test
    fun theAmountIsAtTheRightInsetAndBesideTheName() {
        show(List(1) { row(it) })
        val rowBox = boundsOf(BREAKDOWN_ROW_TAG).single()
        val amount = boundsOf(BREAKDOWN_AMOUNT_TAG).single()
        assertEquals(rowBox.right.value - inset, amount.right.value, 0.5f)
    }

    @Test
    fun aPartUsedRowShowsUsedOfBalanceSmallUnderItsNameAndTheUsedAmountOnTheRight() {
        show(List(2) { row(it, partial = it == 1) })

        val rows = rule.onAllNodesWithTag(BREAKDOWN_ROW_TAG).fetchSemanticsNodes()
        fun textsOfRow(i: Int) = (rows[i].config.getOrNull(SemanticsProperties.Text) ?: emptyList()).map { it.text }
        assertEquals(listOf("Coin 0", "$1.00"), textsOfRow(0), "a whole row has no sub-line")
        assertEquals(listOf("Coin 1", "$2.00 of $8.00", "$2.00").sorted(), textsOfRow(1).sorted())

        // Right side: the used amount alone. Sub-line: the "of" text, under the name and aligned with it.
        assertEquals(listOf("$1.00", "$2.00"), textsOf(BREAKDOWN_AMOUNT_TAG))
        assertEquals(listOf("$2.00 of $8.00"), textsOf(BREAKDOWN_SUBLINE_TAG))
        val name = boundsOf(BREAKDOWN_NAME_TAG)[1]
        val sub = boundsOf(BREAKDOWN_SUBLINE_TAG).single()
        assertEquals(name.left.value, sub.left.value, 0.5f, "the sub-line lines up with the name")
        assertTrue(sub.top >= name.bottom, "the sub-line is under the name: $name $sub")
        assertTrue(sub.height.value < name.height.value, "the sub-line is the smaller text: $name $sub")
    }

    @Test
    fun aLongNameWrapsAndTheAmountStaysOnOneLineAtTheLargestFontScale() {
        val long = "A currency with a remarkably long name that cannot fit on one line"
        show(
            listOf(row(0, name = long), row(1, partial = true, name = long)),
            totalMicros = 10_000_000,
            fontScale = 2f,
        )
        boundsOf(BREAKDOWN_ROW_TAG).forEachIndexed { i, row ->
            assertTrue(row.height.value >= 62f, "row $i is ${row.height.value} dp tall")
        }
        val amounts = rule.onAllNodesWithTag(BREAKDOWN_AMOUNT_TAG, useUnmergedTree = true)
        for (i in 0..1) {
            val results = mutableListOf<TextLayoutResult>()
            amounts[i].fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            assertEquals(1, results.single().lineCount, "amount $i stays on one line")
        }
        val names = rule.onAllNodesWithTag(BREAKDOWN_NAME_TAG, useUnmergedTree = true)
        val results = mutableListOf<TextLayoutResult>()
        names[0].fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
        assertTrue(results.single().lineCount in 2..2, "the name wraps to two lines and stops there")
        assertEquals(1, lineCountOf(BREAKDOWN_TOTAL_TAG))
    }
}
