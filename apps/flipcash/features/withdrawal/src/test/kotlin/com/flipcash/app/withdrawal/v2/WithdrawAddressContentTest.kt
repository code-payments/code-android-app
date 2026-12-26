package com.flipcash.app.withdrawal.v2

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.dp
import com.flipcash.features.withdrawal.R
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/**
 * The address step's own behaviour: Done on the keyboard leaves the field once, the content scrolls when the
 * keyboard leaves little room, and every tappable text is announced as a button.
 */
@RunWith(RobolectricTestRunner::class)
class WithdrawAddressContentTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ComponentActivity>()

    private val focusEvents = mutableListOf<Boolean>()
    private val textField = TextFieldState()

    private fun string(id: Int) = composeTestRule.activity.getString(id)

    private fun show(state: AddressState = AddressState(canPaste = true), height: Int? = null) {
        composeTestRule.setContent {
            DesignSystem {
                Box(if (height != null) Modifier.height(height.dp) else Modifier) {
                    WithdrawAddressContent(
                        state = state,
                        textField = textField,
                        onTextChanged = {},
                        onFocusChanged = { focusEvents += it },
                        onPaste = {},
                        onClear = {},
                        onRetry = {},
                        onNext = {},
                        onNoWallet = {},
                        onBack = {},
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun hasButtonRole() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @Test
    fun `Done on the keyboard takes focus out of the field once`() {
        show()
        val field = composeTestRule.onNode(hasSetTextAction())
        field.performSemanticsAction(SemanticsActions.RequestFocus)
        composeTestRule.waitForIdle()
        assertEquals(true, focusEvents.last(), "the field has focus before Done")
        val blursBefore = focusEvents.count { !it }
        field.performImeAction()
        composeTestRule.waitForIdle()
        assertEquals(false, focusEvents.last(), "Done leaves the field")
        assertEquals(blursBefore + 1, focusEvents.count { !it }, "and does so once")
    }

    @Test
    fun `the content scrolls to the wallet link when the screen is short`() {
        show(height = 260)
        composeTestRule.onNodeWithText(string(R.string.withdrawV2_address_noWallet)).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun `Paste is announced as a button`() {
        show(AddressState(canPaste = true))
        composeTestRule.onNode(hasText(string(R.string.withdrawV2_address_paste)) and hasButtonRole()).assertExists()
    }

    @Test
    fun `Clear is announced as a button`() {
        show(AddressState(text = "Address1111", status = AddressStatus.Unchecked))
        composeTestRule.onNode(hasText(string(R.string.withdrawV2_address_clear)) and hasButtonRole()).assertExists()
    }

    @Test
    fun `the wallet link is announced as a button`() {
        show()
        composeTestRule.onNode(hasText(string(R.string.withdrawV2_address_noWallet)) and hasButtonRole()).assertExists()
    }

    @Test
    fun `Try again is announced as a button`() {
        show(AddressState(text = "Address1111", status = AddressStatus.CheckFailed))
        composeTestRule.onNode(hasText(string(R.string.withdrawV2_address_retry)) and hasButtonRole()).assertExists()
    }
}
