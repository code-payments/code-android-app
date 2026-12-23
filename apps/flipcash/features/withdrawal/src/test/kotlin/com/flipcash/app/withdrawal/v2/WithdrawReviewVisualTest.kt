package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.theme.CodeTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The Review draws under the app's [FlipcashTheme], like iOS. These render it there and check the tokens it
 * resolves and the pixels the pill, the callout and the card put down, so a screen that slips back to the
 * generic Code theme (purple-tinted ground, no outline, green label, no warning border) fails here.
 *
 * Left at mdpi, so a dp is a pixel.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class WithdrawReviewVisualTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun readyState(): ReviewState {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val model = WithdrawReviewModel(
            scope = scope,
            address = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v",
            amountMicros = 6_000_000,
            initial = WithdrawalFundingInputs(
                currency = CurrencyCode.USD,
                minorDigits = 2,
                flatFeeMicros = 250_000,
                balances = listOf(dollars(4_000_000), token("tok-a", 10_000_000)),
                usdRate = AT_PAR,
            ),
            funding = MutableSharedFlow(),
        )
        return model.state.value.also { scope.cancel() }
    }

    private fun show(state: ReviewState) {
        rule.setContent {
            FlipcashTheme(darkTheme = true) {
                Box(modifier = Modifier.fillMaxSize().background(CodeTheme.colors.backgroundMain)) {
                    WithdrawReviewContent(
                        state = state,
                        onConfirm = {},
                        onAccept = {},
                        onShowBreakdown = {},
                        onShowFeesInfo = {},
                        onBack = {},
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun PixelMap.any(of: Color, tolerance: Float = 0.06f): Boolean {
        for (x in 0 until width) for (y in 0 until height) if (this[x, y].near(of, tolerance)) return true
        return false
    }

    private fun Color.near(other: Color, tolerance: Float) =
        abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance && abs(blue - other.blue) <= tolerance

    private fun PixelMap.count(of: Color, tolerance: Float): Int {
        var n = 0
        for (x in 0 until width) for (y in 0 until height) if (this[x, y].near(of, tolerance)) n++
        return n
    }

    private fun tagPixels(tag: String): PixelMap = rule.onNodeWithTag(tag).captureToImage().toPixelMap()

    @Test
    fun theReviewResolvesTheFlipcashTokens() {
        var ground: Color? = null
        var secondary: Color? = null
        var success: Color? = null
        var warning: Color? = null
        var row: Color? = null
        rule.setContent {
            FlipcashTheme(darkTheme = true) {
                ground = CodeTheme.colors.backgroundMain
                secondary = CodeTheme.colors.textSecondary
                success = CodeTheme.colors.textSuccess
                warning = CodeTheme.colors.warning
                row = CodeTheme.colors.backgroundRow
            }
        }
        rule.waitForIdle()
        assertEquals(FlipcashDarkColors.backgroundMain, ground)
        assertEquals(FlipcashDarkColors.textSecondary, secondary)
        assertEquals(FlipcashDarkColors.textSuccess, success)
        assertEquals(FlipcashDarkColors.warning, warning)
        assertEquals(FlipcashDarkColors.backgroundRow, row)
    }

    @Test
    fun theUpdatedPillCarriesAGreenCheckAndASecondaryLabel() {
        show(readyState().copy(pill = QuotePill.Updated))

        val pill = tagPixels("withdraw-review-pill")
        assertTrue(pill.any(FlipcashDarkColors.textSuccess), "the circled check is textSuccess")
        // The label is textSecondary in both states, so no green leaks into the text: only the check has it.
        assertTrue(pill.any(FlipcashDarkColors.textSecondary, tolerance = 0.12f), "the label is textSecondary")
    }

    @Test
    fun theUpdatingPillHasASpinnerAndNoGreen() {
        show(readyState().copy(phase = ReviewPhase.Refreshing, pill = QuotePill.Updating))

        val pill = tagPixels("withdraw-review-pill")
        assertFalse(pill.any(FlipcashDarkColors.textSuccess), "nothing is green while the quote updates")
        assertTrue(pill.any(FlipcashDarkColors.textSecondary, tolerance = 0.12f), "the spinner and label are textSecondary")
    }

    // At three pixels a dp, so the tick and the spinner's stroke are wide enough to sample.
    @Test
    @Config(qualifiers = "+xxhdpi")
    fun theUpdatedCheckIsAFilledDiscWithADarkTick() {
        show(readyState().copy(pill = QuotePill.Updated))

        val check = tagPixels("withdraw-review-pill-check")
        val box = check.width * check.height
        val green = check.count(FlipcashDarkColors.textSuccess, tolerance = 0.06f)
        // A disc as wide as the icon covers about half its square once the tick is out of it. The outlined
        // ring this replaced covers a fifth.
        assertTrue(green * 100 >= box * 35, "the disc is filled: $green of $box pixels are textSuccess")
        assertTrue(
            check[check.width / 2, check.height / 5].near(FlipcashDarkColors.textSuccess, 0.06f),
            "the disc is solid above the tick",
        )
        // The tick is cut out of the disc's middle, so the pill behind it shows through as the dark stroke.
        val pill = FlipcashDarkColors.backgroundRow.compositeOver(FlipcashDarkColors.backgroundMain)
        var dark = 0
        for (x in check.width * 3 / 10 until check.width * 7 / 10) {
            for (y in check.height * 3 / 10 until check.height * 7 / 10) if (check[x, y].near(pill, 0.04f)) dark++
        }
        assertTrue(dark > 0, "the tick is dark, the pill showing through the disc")
    }

    @Test
    @Config(qualifiers = "+xxhdpi")
    fun theUpdatingSpinnerIsLegibleInEveryFrameOfItsTurn() {
        // Held, so the frame the spinner starts on is read as well as the ones it turns through.
        rule.mainClock.autoAdvance = false
        show(readyState().copy(phase = ReviewPhase.Refreshing, pill = QuotePill.Updating))

        val frames = List(SPINNER_FRAMES) {
            tagPixels("withdraw-review-pill-spinner").also { rule.mainClock.advanceTimeBy(SPINNER_STEP_MS) }
        }

        frames.forEachIndexed { i, frame ->
            val box = frame.width * frame.height
            val drawn = frame.count(FlipcashDarkColors.textSecondary, tolerance = 0.12f)
            // Three quarters of a 2dp ring in a 14dp square is over a quarter of it; a tenth allows for
            // the blended pixels at its edges. An arc collapsed to a point is a few pixels.
            assertTrue(drawn * 10 >= box, "at ${i * SPINNER_STEP_MS}ms the spinner draws $drawn of $box pixels")
        }
        assertTrue(frames.map { it.buffer.contentHashCode() }.distinct().size > 1, "the spinner turns")
    }

    @Test
    fun theChangedCalloutIsOutlinedInWarning() {
        show(
            readyState().copy(
                phase = ReviewPhase.Dropped,
                drop = QuoteDrop(previousCents = 21_379, newCents = 20_929),
            ),
        )

        val callout = tagPixels("withdraw-review-callout")
        // The 1dp outline sits on the first column and top row; the padding inside it is clear, so it is the ground.
        assertTrue(callout[0, callout.height / 2].near(FlipcashDarkColors.warning, 0.1f), "the border is warning")
        assertTrue(callout[callout.width / 2, 0].near(FlipcashDarkColors.warning, 0.1f), "the top edge is warning")
        assertTrue(
            callout[callout.width - 8, callout.height / 2].near(FlipcashDarkColors.backgroundMain, 0.03f),
            "the callout is outline only, not filled",
        )
    }

    @Test
    fun theCardIsOutlinedAndFilledAboveTheGround() {
        show(readyState())

        val card = tagPixels("withdraw-review-card")
        val fill = FlipcashDarkColors.backgroundRow.compositeOver(FlipcashDarkColors.backgroundMain)
        val interior = card[card.width / 2, 4]
        assertTrue(interior.near(fill, 0.03f), "the card is backgroundRow over the ground")
        val edge = card[0, card.height / 2]
        assertNotEquals(interior, edge, "the card has an outline")
        assertTrue(edge.red > interior.red, "the outline is lighter than the fill")
    }

    // The two rows of a mixed card that open something. Their visual row is 44dp; the touch bounds the
    // semantics report are read apart from it, so a row drawn tall but clicked short would fail here. mdpi, so a
    // dp is a pixel.
    @Test
    fun theMixedCardRowsAreAtLeast44dpToTouch() {
        show(readyState())

        for (label in listOf("Withdrawal amount", "Conversion fees")) {
            val node = rule.onNode(hasClickAction() and hasText(label, substring = true)).fetchSemanticsNode()
            val drawn = node.boundsInRoot
            val touch = node.touchBoundsInRoot
            assertTrue(drawn.height >= 44f, "$label row is drawn ${drawn.height}dp tall")
            assertTrue(touch.height >= 44f, "$label row's touch bounds are ${touch.height}dp tall")
            assertTrue(touch.width >= 44f, "$label row's touch bounds are ${touch.width}dp wide")
            println("touch-target $label drawn=${drawn.width}x${drawn.height} touch=${touch.width}x${touch.height}")
        }
    }

    private companion object {
        // 16 frames 60ms apart: past the 900ms the spinner takes to turn once.
        const val SPINNER_FRAMES = 16
        const val SPINNER_STEP_MS = 60L
    }
}
