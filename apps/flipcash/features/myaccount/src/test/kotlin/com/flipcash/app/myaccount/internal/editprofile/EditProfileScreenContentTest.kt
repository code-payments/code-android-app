package com.flipcash.app.myaccount.internal.editprofile

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.flipcash.app.core.userprofile.UpdateProfileStep
import com.flipcash.core.R
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.shared.common.ui.settings.ProfileSettingsMetrics
import com.getcode.theme.DesignSystem
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Edit Profile as it lays out (spec R4, R5, R9): the avatar control, then Name, Username and
 * Minimum to Chat value rows with their footers, and the value-row label at large text sizes.
 * Native graphics so text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class EditProfileScreenContentTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val events = mutableListOf<EditProfileViewModel.Event>()

    private val filled = EditProfileViewModel.State(
        displayName = "Ted Livingston",
        username = "ted",
        usernameNeedsClaim = false,
        minimumToChat = "$2.00",
    )

    private fun string(id: Int, vararg args: Any): String = composeRule.activity.getString(id, *args)

    private val nameLabel get() = string(R.string.label_editProfileName)
    private val usernameLabel get() = string(R.string.title_username)
    private val minimumLabel get() = string(R.string.label_minimumToChat)
    private val labels get() = listOf(nameLabel, usernameLabel, minimumLabel)

    private fun show(state: EditProfileViewModel.State = filled, fontScale: Float = 1f) {
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                DesignSystem {
                    EditProfileScreenContent(state = state, dispatch = { events += it })
                }
            }
        }
        composeRule.waitForIdle()
    }

    private fun bounds(node: SemanticsNodeInteraction): Rect = node.fetchSemanticsNode().boundsInRoot

    private fun labelText(label: String) = composeRule.onNodeWithText(label, useUnmergedTree = true)

    private fun valueText(value: String) = composeRule.onNodeWithText(value, useUnmergedTree = true)

    private fun layoutOf(node: SemanticsNodeInteraction): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    /**
     * Every line of [label] is drawn in full: no line is cut to "…", and each line's glyphs fit
     * the box the label was given. A label that wraps-content can report a paragraph wider than its
     * box through [SemanticsActions.GetTextLayoutResult], so the check measures the drawn lines, not
     * [TextLayoutResult.hasVisualOverflow].
     */
    private fun assertLabelReadsInFull(label: String) {
        val layout = layoutOf(labelText(label))
        assertEquals(label, layout.layoutInput.text.text)
        val box = bounds(labelText(label))
        for (line in 0 until layout.lineCount) {
            assertFalse(layout.isLineEllipsized(line), "\"$label\" is ellipsized on line $line")
            val drawn = layout.getLineRight(line) - layout.getLineLeft(line)
            assertTrue(drawn <= box.width + 1f, "\"$label\" line $line is ${drawn}px in a ${box.width}px box")
        }
        assertTrue(
            layout.getLineBottom(layout.lineCount - 1) <= box.height + 1f,
            "\"$label\" is taller than its ${box.height}px box",
        )
    }

    private val labelColumnPx: Float
        get() = with(composeRule.density) { ProfileSettingsMetrics.valueRowLabelWidth.toPx() }

    // ---------------------------------------------------------------
    // Rows
    // ---------------------------------------------------------------

    @Test
    fun `the page has the photo control and exactly Name, Username and Minimum to Chat rows, in that order`() {
        show()

        val buttons = composeRule
            .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }
        assertEquals(4, buttons.size, "photo control plus three rows")

        val photo = buttons.first()
        assertEquals(
            listOf(string(R.string.action_addProfilePhoto)),
            photo.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val rowTexts = buttons.drop(1).map { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        }
        assertEquals(
            listOf(
                listOf(nameLabel, "Ted Livingston"),
                listOf(usernameLabel, "@ted"),
                listOf(minimumLabel, "$2.00"),
            ),
            rowTexts,
        )
    }

    @Test
    fun `bio, cover and favorite chats are gone from the page`() {
        show()

        listOf(
            R.string.title_bio,
            R.string.placeholder_bio,
            R.string.action_addCoverPhoto,
            R.string.action_changeCover,
            R.string.title_featuredGroups,
            R.string.placeholder_featuredGroups,
        ).forEach { id ->
            val text = string(id)
            composeRule.onAllNodesWithText(text, useUnmergedTree = true).assertCountEquals(0)
            composeRule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(text)))
                .assertCountEquals(0)
        }
    }

    @Test
    fun `empty values show the placeholders`() {
        show(EditProfileViewModel.State())

        valueText(string(R.string.placeholder_editProfileName)).fetchSemanticsNode()
        valueText(string(R.string.placeholder_editProfileUsername)).fetchSemanticsNode()
        valueText(string(R.string.placeholder_minimumToChat)).fetchSemanticsNode()
    }

    @Test
    fun `each row and the photo open their own editor`() {
        show()

        composeRule.onNodeWithText(nameLabel).performClick()
        composeRule.onNodeWithText(usernameLabel).performClick()
        composeRule.onNodeWithText(minimumLabel).performClick()
        composeRule.onNodeWithContentDescription(string(R.string.action_addProfilePhoto)).performClick()

        assertEquals<List<EditProfileViewModel.Event>>(
            listOf(
                EditProfileViewModel.Event.OpenStep(EditProfileViewModel.nameStep),
                EditProfileViewModel.Event.UsernameClicked,
                EditProfileViewModel.Event.OpenStep(UpdateProfileStep.MinimumTip),
                EditProfileViewModel.Event.OpenStep(UpdateProfileStep.Photo),
            ),
            events,
        )
    }

    // ---------------------------------------------------------------
    // Footers
    // ---------------------------------------------------------------

    @Test
    fun `the profile link footer names the handle between Username and Minimum to Chat`() {
        show()

        val footer = valueText(string(R.string.description_profileLinkFooter, "ted"))
        val footerBounds = bounds(footer)
        assertTrue(footerBounds.top >= bounds(composeRule.onNodeWithText(usernameLabel)).bottom)
        assertTrue(footerBounds.bottom <= bounds(composeRule.onNodeWithText(minimumLabel)).top)
    }

    @Test
    fun `no handle, no profile link footer`() {
        val linkPrefix = string(R.string.description_profileLinkFooter, "")
        var state by mutableStateOf(EditProfileViewModel.State(displayName = "Ted", username = null))
        composeRule.setContent {
            DesignSystem { EditProfileScreenContent(state = state, dispatch = { events += it }) }
        }
        listOf(null, "", "  ").forEach { username ->
            state = state.copy(username = username)
            composeRule.waitForIdle()
            composeRule.onAllNodesWithText(linkPrefix, substring = true, useUnmergedTree = true)
                .assertCountEquals(0)
            valueText(string(R.string.placeholder_editProfileUsername)).fetchSemanticsNode()
        }
    }

    @Test
    fun `the Minimum to Chat footer sits under its row, with or without a handle`() {
        show(EditProfileViewModel.State())

        val footer = valueText(string(R.string.description_minimumToChatFooter))
        assertTrue(bounds(footer).top >= bounds(composeRule.onNodeWithText(minimumLabel)).bottom)
    }

    // ---------------------------------------------------------------
    // Photo badge
    // ---------------------------------------------------------------

    @Test
    fun `with a photo the control reads Change photo`() {
        show(filled.copy(avatar = MediaItem(renditions = emptyList())))

        composeRule.onNodeWithContentDescription(string(R.string.action_changePhoto)).performClick()
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf(string(R.string.action_addProfilePhoto)),
            )
        ).assertCountEquals(0)
        assertEquals<List<EditProfileViewModel.Event>>(listOf(EditProfileViewModel.Event.OpenStep(UpdateProfileStep.Photo)), events)
    }

    // ---------------------------------------------------------------
    // Label layout by text size
    // ---------------------------------------------------------------

    @Test
    fun `at default text size each label sits in the 152dp column beside its value`() {
        show()

        val values = listOf("Ted Livingston", "@ted", "$2.00")
        labels.zip(values).forEach { (label, value) ->
            assertLabelReadsInFull(label)
            val labelBounds = bounds(labelText(label))
            val valueBounds = bounds(valueText(value))
            assertTrue(abs(labelBounds.width - labelColumnPx) < 1f, "\"$label\" is ${labelBounds.width}px wide")
            assertTrue(valueBounds.left >= labelBounds.right, "\"$value\" is not beside \"$label\"")
            assertTrue(valueBounds.top < labelBounds.bottom, "\"$value\" is not on the line of \"$label\"")
        }
    }

    @Test
    fun `just under the stacking scale labels wrap in their column instead of ellipsizing`() {
        show(fontScale = 1.45f)

        labels.forEach { label ->
            assertLabelReadsInFull(label)
            assertTrue(abs(bounds(labelText(label)).width - labelColumnPx) < 1f)
        }
    }

    @Test
    fun `at 2x text Minimum to Chat reads in full, stacked above its value`() {
        show(fontScale = 2f)

        // Before the stacked layout, "Minimum to Chat" was cut to "Minimum …" here.
        labels.forEach { assertLabelReadsInFull(it) }

        val values = listOf("Ted Livingston", "@ted", "$2.00")
        labels.zip(values).forEach { (label, value) ->
            val labelBounds = bounds(labelText(label))
            val valueBounds = bounds(valueText(value))
            assertTrue(valueBounds.top >= labelBounds.bottom, "\"$value\" is not under \"$label\"")
            assertTrue(abs(valueBounds.left - labelBounds.left) < 1f, "\"$value\" does not start under \"$label\"")
        }
        // The stacked label takes the row's width, not the 152dp column.
        assertTrue(bounds(labelText(minimumLabel)).width > labelColumnPx)
        // On one line at full width, no cut or wrap mid-word.
        val minimum = layoutOf(labelText(minimumLabel))
        assertEquals(1, minimum.lineCount, "\"$minimumLabel\" wrapped at 2x on a 400dp screen")
    }
}
