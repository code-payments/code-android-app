package com.flipcash.app.messenger.internal.request

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.flipcash.app.tokens.PaymentDetailsRow
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test

/** The Pay tray's Payment Details page (R14): "<name> Gets", then the rows and the minimum footer. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class PaymentDetailsRowsTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val details = PaymentDetailsUi(
        pay = PaymentDetailsTokenRow(null, PaymentDetailsRow("Dollars", "$10.00")),
        use = listOf(PaymentDetailsTokenRow(null, PaymentDetailsRow("Dollars", "$10.00"))),
        total = PaymentDetailsRow("Total", "$10.00"),
    )

    @Test
    fun `the tray's page heads the first section with the payee and carries the footer`() {
        composeTestRule.setContent {
            DesignSystem {
                PaymentDetailsRows(details, payHeading = "Sam Gets", footer = "Google Pay adds $5.00, the least it can add.")
            }
        }
        composeTestRule.onNodeWithText("Sam Gets").assertExists()
        composeTestRule.onNodeWithText("You’ll Pay").assertDoesNotExist()
        composeTestRule.onNodeWithText("You’ll Use").assertExists()
        composeTestRule.onNodeWithTag(PAYMENT_DETAILS_FOOTER_TAG).assertExists()
    }

    @Test
    fun `without a footer none is drawn, and the pay sheet keeps You'll Pay`() {
        composeTestRule.setContent { DesignSystem { PaymentDetailsRows(details) } }
        composeTestRule.onNodeWithText("You’ll Pay").assertExists()
        composeTestRule.onNodeWithTag(PAYMENT_DETAILS_FOOTER_TAG).assertDoesNotExist()
    }
}
