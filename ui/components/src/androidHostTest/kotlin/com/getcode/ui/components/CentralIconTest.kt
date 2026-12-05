package com.getcode.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.getcode.theme.DesignSystem
import com.getcode.util.resources.icons.CentralIcon
import org.jetbrains.compose.resources.painterResource
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Holds [CentralIcon] to the shared tokens' `icons.names` (iOS's `Icon` enum) and to the
 * `ic_central_*` vectors in ui/resources, and checks [FlipcashIcon] is decorative unless labelled.
 *
 * The tokens are the copy PR 02 pinned beside `ColorTokenConformanceTest` in shared/theme, read by
 * path so there is one pinned copy.
 */
@RunWith(RobolectricTestRunner::class)
class CentralIconTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `every token icon is a CentralIcon with its raw value, and nothing else is`() {
        val tokens = tokenIconNames()
        val icons = CentralIcon.entries.associate { it.name to it.rawValue }
        assertEquals(81, tokens.size, "the tokens' icon count moved")
        assertEquals(tokens, icons)
    }

    @Test
    fun `every CentralIcon has an ic_central vector and every vector has a CentralIcon`() {
        val files = drawableDir.listFiles().orEmpty()
            .map { it.name }
            .filter { it.startsWith("ic_central_") }
            .map { it.removeSuffix(".xml") }
            .toSet()
        val expected = CentralIcon.entries.map { resourceName(it.rawValue.removePrefix("central/")) }.toSet() +
            CentralIcon.entries.filter { it.light != null }
                .map { resourceName(it.rawValue.removePrefix("central/")).replaceFirst("ic_central_", "ic_central_light_") }
        assertEquals(expected, files)
    }

    @Test
    fun `only the tray set has a light glyph, and each loads as a 24 dp vector`() {
        val lights = CentralIcon.entries.filter { it.light != null }
        assertEquals(
            setOf(
                CentralIcon.bell2Off,
                CentralIcon.bellOff,
                CentralIcon.circleCheck,
                CentralIcon.circleInfo,
                CentralIcon.exclamationCircle,
                CentralIcon.lock,
            ),
            lights.toSet(),
        )
        val sizes = mutableMapOf<CentralIcon, Size>()
        var px = 0f
        composeRule.setContent {
            px = with(LocalDensity.current) { 24.dp.toPx() }
            lights.forEach { sizes[it] = painterResource(it.light!!).intrinsicSize }
        }
        composeRule.waitForIdle()
        assertEquals(lights.associateWith { Size(px, px) }, sizes)
    }

    @Test
    fun `every CentralIcon loads as a 24 dp vector`() {
        val sizes = mutableMapOf<CentralIcon, Size>()
        var px = 0f
        composeRule.setContent {
            px = with(LocalDensity.current) { 24.dp.toPx() }
            CentralIcon.entries.forEach { sizes[it] = painterResource(it.res).intrinsicSize }
        }
        composeRule.waitForIdle()
        val wrong = sizes.filterValues { it != Size(px, px) }
        assertEquals(CentralIcon.entries.size, sizes.size)
        assertTrue(wrong.isEmpty(), "not 24 dp: $wrong")
    }

    @Test
    fun `FlipcashIcon is decorative by default`() {
        composeRule.setContent {
            DesignSystem { FlipcashIcon(CentralIcon.shareOs, modifier = Modifier.testTag("icon"), size = 22.dp) }
        }
        composeRule.onNodeWithTag("icon")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
            .assertWidthIsEqualTo(22.dp)
            .assertHeightIsEqualTo(22.dp)
    }

    @Test
    fun `FlipcashIcon with a description reads as an image`() {
        composeRule.setContent {
            DesignSystem { FlipcashIcon(CentralIcon.shareOs, contentDescription = "Share") }
        }
        composeRule.onNodeWithContentDescription("Share")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Image))
            .assertWidthIsEqualTo(24.dp)
    }

    private val drawableDir = File("../resources/src/androidMain/res/drawable")

    private fun tokenIconNames(): Map<String, String> {
        val json = File("../../apps/flipcash/shared/theme/src/commonTest/resources/design-tokens.json").readText()
        val icons = json.substring(json.indexOf("\n  \"icons\": {"))
        val names = icons.substring(icons.indexOf("\"names\": {")).substringBefore('}')
        return Regex("\"(\\w+)\"\\s*:\\s*\"(central/\\w+)\"").findAll(names)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    /** The tokens' rule, `ic_central_<snake_case>`, with a digit run (`1x3`) kept whole. */
    private fun resourceName(name: String): String =
        "ic_central_" + Regex("[A-Z][a-z]*|\\d+x\\d+|\\d+|[a-z]+").findAll(name)
            .joinToString("_") { it.value.lowercase() }
}
