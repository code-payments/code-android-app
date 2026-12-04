package com.getcode.ui.components

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.icons.CentralIcon
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [ListRow]'s metrics (iOS ListRowMetrics) and the role each kind of row reports. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class ListRowTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `a single-line row is 60dp and its title starts past the leading slot`() {
        composeRule.setContent {
            DesignSystem {
                Column(Modifier.width(360.dp)) {
                    ListRow(
                        "With icon",
                        onClick = {},
                        modifier = Modifier.testTag(ROW),
                        leading = { ListRowIcon(CentralIcon.key1) },
                    )
                    ListRow("Without icon", onClick = {})
                }
            }
        }
        composeRule.onNodeWithTag(ROW).assertHeightIsEqualTo(60.dp)
        // margin 20 + slot 30 + gap 12, and the margin alone without a leading slot.
        assertEquals(62.dp, composeRule.onNodeWithText("With icon", useUnmergedTree = true).getBoundsInRoot().left)
        assertEquals(20.dp, composeRule.onNodeWithText("Without icon", useUnmergedTree = true).getBoundsInRoot().left)
    }

    @Test
    fun `a plain row is a button and runs its action`() {
        var taps = 0
        composeRule.setContent {
            DesignSystem { ListRow("Blocked", onClick = { taps++ }, modifier = Modifier.testTag(ROW)) }
        }
        composeRule.onNodeWithTag(ROW)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals(1, taps)
    }

    @Test
    fun `a selected row is a selected radio button`() {
        composeRule.setContent {
            DesignSystem {
                ListRow("US Dollar", onClick = {}, selected = true, modifier = Modifier.testTag(ROW))
            }
        }
        composeRule.onNodeWithTag(ROW)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assertIsSelected()
    }

    @Test
    fun `a toggle row is one switch target, and a disabled row takes no tap`() {
        var taps = 0
        composeRule.setContent {
            DesignSystem {
                ListRow(
                    "Require Biometrics",
                    onClick = { taps++ },
                    enabled = false,
                    toggled = true,
                    modifier = Modifier.testTag(ROW),
                ) { ListRowDefaults.Toggle(checked = true, enabled = false) }
            }
        }
        composeRule.onNodeWithTag(ROW)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assertIsNotEnabled()
            .performClick()
        assertEquals(0, taps)
    }

    @Test
    fun `a section title is a heading that carries 24dp above its text`() {
        composeRule.setContent {
            DesignSystem {
                Column(Modifier.width(360.dp)) {
                    ListRow("Above", onClick = {}, modifier = Modifier.testTag(ROW))
                    ListSectionTitle("Account", modifier = Modifier.testTag(TITLE))
                }
            }
        }
        composeRule.onNodeWithTag(TITLE).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        val rowBottom = composeRule.onNodeWithTag(ROW).getBoundsInRoot().bottom
        val title = composeRule.onNodeWithTag(TITLE).getBoundsInRoot()
        // Flush under the row, its own 24dp above one 14sp line and nothing below it.
        assertEquals(rowBottom, title.top)
        assertTrue(title.bottom - title.top in 38.dp..44.dp, "title $title")
    }

    private companion object {
        const val ROW = "row"
        const val TITLE = "title"
    }
}
