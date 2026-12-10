package com.flipcash.app.funding.internal

import androidx.compose.foundation.layout.Row
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import com.flipcash.app.funding.DrawableResKey
import com.flipcash.app.funding.PurchaseMethodMetadata
import com.flipcash.app.funding.PurchaseMethodState
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.app.theme.internal.FlipcashLightColors
import com.flipcash.shared.funding.R
import com.getcode.theme.ColorScheme
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.ResourceHelper
import io.mockk.mockk
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Debit Card row's Google Pay mark follows the app's appearance: the grey-lettered mark on a
 * light sheet, the white-lettered one on a dark sheet. A white-lettered mark on a light card loses
 * its "Pay".
 */
@RunWith(RobolectricTestRunner::class)
class PurchaseOptionsBrandMarkTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `light appearance draws the light-background Google Pay mark`() {
        setDebitCardRow(FlipcashLightColors)
        assertBrandMark(R.drawable.ic_google_pay)
    }

    @Test
    fun `dark appearance draws the white-lettered Google Pay mark`() {
        setDebitCardRow(FlipcashDarkColors)
        assertBrandMark(R.drawable.ic_google_pay_brand_mark)
    }

    private fun setDebitCardRow(colors: ColorScheme) {
        val debitCard = purchaseOptions(
            state = PurchaseMethodState(coinbaseOnRampAvailable = true),
            metadata = PurchaseMethodMetadata(),
            resources = mockk<ResourceHelper>(relaxed = true),
            onClick = {},
        ).single { it.testTag == "purchase_method_coinbase" }

        composeTestRule.setContent {
            DesignSystem(colorScheme = colors) {
                Row { debitCard.content!!.invoke(this) }
            }
        }
    }

    private fun assertBrandMark(expected: Int) {
        composeTestRule
            .onNode(SemanticsMatcher.expectValue(DrawableResKey, expected))
            .assertExists("Debit Card row should draw drawable $expected")
    }
}
