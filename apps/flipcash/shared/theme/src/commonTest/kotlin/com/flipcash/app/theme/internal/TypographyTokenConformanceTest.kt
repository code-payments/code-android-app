package com.flipcash.app.theme.internal

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import com.getcode.theme.roles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Holds [FlipcashTypography] to the shared tokens' typography: every iOS style with an Android role
 * has the same size and weight, the amount styles set tabular figures, and every role draws the one
 * bundled family at 400, 500 or 600.
 *
 * Line heights are not compared: the tokens carry iOS's (none) and Android's Avenir-era ones, and
 * record that Roboto's land with PR 04. [robotoLineHeights] records them until the tokens do.
 */
class TypographyTokenConformanceTest {

    private val typography = Json.parseToJsonElement(readTokens()).jsonObject
        .getValue("typography").jsonObject
    private val roles: Map<String, TextStyle> = FlipcashTypography.roles().toMap()

    /** The Android role for each iOS style the tokens list under `noAndroidName`, or why there is none. */
    private val addedRoles = mapOf(
        "appTextXL" to "textXL",
        "appTextMenu" to "textMenu",
        "appTextBody" to "textBody",
        "appTextHeading" to "textHeading",
        "appTextAccessKey" to "accessKey",
    )
    private val noRole = mapOf(
        "appBarButton" to "the M3 top app bar's title style owns it",
        "ChatStyle.body" to "chat-ui's ChatStyle.body, a textBody copy at 17/22; ChatStyleTokenConformanceTest holds it to the token",
    )

    /** Android's Roboto line heights in sp, about 1.25-1.3x the size; null is the font's own line. */
    private val robotoLineHeights = mapOf(
        "displayExtraLarge" to 92.5f,
        "displayLarge" to 68.75f,
        "displayMedium" to 50f,
        "displayCompact" to 37.5f,
        "displaySmall" to 30f,
        "displayExtraSmall" to 26f,
        "keyboard" to null,
        "screenTitle" to 26f,
        "screenTitleLarge" to 41f,
        "textXL" to 28f,
        "textMenu" to 28f,
        "textLarge" to 26f,
        "textMedium" to 20f,
        "textSmall" to 18f,
        "textMessage" to 20f,
        "textBody" to 21f,
        "textHeading" to 16f,
        "caption" to 16f,
        "accessKey" to 12f,
        "linkMedium" to 20f,
        "linkSmall" to 18f,
    )

    @Test
    fun `every iOS style with an Android role matches its size and weight`() {
        val mismatches = mutableListOf<String>()
        val styles = typography.getValue("styles").jsonObject
        for ((key, token) in styles) {
            // Android-only roles (the link styles) have no iOS value to match.
            if (token.jsonObject["value"] == null) continue
            val name = token.jsonObject.getValue("android").jsonObject.getValue("symbol").jsonPrimitive.content
            compare(key, name, token.jsonObject, mismatches)
        }
        val added = typography.getValue("noAndroidName").jsonObject
        for ((key, token) in added) {
            val name = addedRoles[key]
            if (name == null) {
                assertNotNull(noRole[key], "No Android role for $key, and no reason why")
                continue
            }
            compare(key, name, token.jsonObject, mismatches)
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    @Test
    fun `the amount styles set tabular figures`() {
        val styles = typography.getValue("tabularDigits").jsonObject.getValue("styles").jsonArray
        assertTrue(styles.isNotEmpty())
        for (style in styles) {
            val name = style.jsonPrimitive.content
            val features = roles[name]?.fontFeatureSettings.orEmpty()
            assertTrue("tnum" in features, "$name sets no tnum: '$features'")
        }
    }

    @Test
    fun `every role draws the one bundled family at 400, 500 or 600`() {
        val families = roles.values.map { it.fontFamily }.toSet()
        assertEquals(1, families.size, "families: $families")
        val family = families.single()
        assertNotNull(family)
        assertNotEquals<FontFamily>(FontFamily.Default, family)
        roles.forEach { (name, style) ->
            assertTrue(style.fontWeight?.weight in setOf(400, 500, 600), "$name: ${style.fontWeight}")
        }
    }

    @Test
    fun `every role has its recorded Roboto line height`() {
        assertEquals(robotoLineHeights.keys, roles.keys)
        val mismatches = roles.mapNotNull { (name, style) ->
            val lineHeight = style.lineHeight
            val sp = when {
                lineHeight.isSp -> lineHeight.value
                lineHeight.isEm -> lineHeight.value * style.fontSize.value
                else -> null
            }
            if (sp == robotoLineHeights[name]) null else "$name: $sp, recorded ${robotoLineHeights[name]}"
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    private fun compare(key: String, name: String, token: JsonObject, mismatches: MutableList<String>) {
        val role = roles[name] ?: return run { mismatches += "$key: no role $name" }
        val value = token.getValue("value").jsonObject
        val size = value.getValue("size").jsonPrimitive.float
        val weight = value.getValue("weight").jsonPrimitive.int
        if (role.fontSize.value != size) mismatches += "$name size ${role.fontSize.value}, token $size"
        if (role.fontWeight?.weight != weight) mismatches += "$name weight ${role.fontWeight?.weight}, token $weight"
    }

    private fun readTokens(): String {
        // Gradle runs host tests from the module directory.
        return File("src/commonTest/resources/design-tokens.json").readText()
    }
}
