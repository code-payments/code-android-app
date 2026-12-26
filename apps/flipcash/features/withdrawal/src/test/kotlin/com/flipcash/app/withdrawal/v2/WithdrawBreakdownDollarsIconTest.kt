package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import com.flipcash.app.core.ui.DOLLARS_FALLBACK_ICON_TAG
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

/** The Dollars row's logo: the cache's image when it has one, the bundled Dollars coin when not, never the person placeholder. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-mdpi")
class WithdrawBreakdownDollarsIconTest {

    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun row(source: String, image: Any?) = BreakdownRow(
        source = source,
        name = source,
        usedMicros = 1_000_000L,
        balanceMicros = 1_000_000L,
        partial = false,
        image = image,
    )

    private fun show(vararg rows: BreakdownRow) {
        rule.setContent {
            DesignSystem {
                WithdrawBreakdownContent(
                    rows = rows.toList(),
                    totalMicros = 1_000_000L * rows.size,
                    currencyCode = CurrencyCode.USD,
                    onBack = {},
                    bottomInsets = WindowInsets(0, 0, 0, 0),
                )
            }
        }
        rule.waitForIdle()
    }

    private fun fallbacks() =
        rule.onAllNodesWithTag(DOLLARS_FALLBACK_ICON_TAG, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test
    fun `a Dollars row with no cached image draws the bundled Dollars coin`() {
        show(row(WithdrawalFunding.DOLLARS_ID, image = null))

        assertEquals(1, fallbacks())
    }

    @Test
    fun `a Dollars row with a cached image draws that image, not the bundled coin`() {
        show(row(WithdrawalFunding.DOLLARS_ID, image = "https://img/dollars.png"))

        assertEquals(0, fallbacks())
    }

    @Test
    fun `a Dollars row whose cached image fails to load falls back to the bundled coin`() {
        // Nothing can fetch a bare object, so the request fails the way a dead URL does.
        show(row(WithdrawalFunding.DOLLARS_ID, image = Any()))

        rule.waitUntil(timeoutMillis = 5_000) { fallbacks() == 1 }
        assertEquals(1, fallbacks())
    }

    @Test
    fun `another currency with no image keeps the icon's own fallback, not the Dollars coin`() {
        show(row("coin-a", image = null))

        assertEquals(0, fallbacks())
    }
}
