package com.flipcash.app.theme.internal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.getcode.theme.ColorScheme
import com.getcode.theme.toMaterial3
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import androidx.compose.material3.ColorScheme as Material3ColorScheme

/**
 * Holds [FlipcashDarkColors] and [FlipcashLightColors] to the shared tokens: every colour that has an
 * Android slot, in both appearances, and every Material 3 role the tokens map.
 *
 * `design-tokens.json` beside this test is a pinned copy of flipcash-design's
 * `tokens/design-tokens.json` (branch android-redesign/p0-standard, 51624bc). Re-pin it when the
 * tokens change, and this test says which slots moved.
 */
class ColorTokenConformanceTest {

    private val tokens: JsonObject = Json.parseToJsonElement(readTokens()).jsonObject
    private val colors = tokens.getValue("colors").jsonObject
    private val slotTokens = colors.getValue("slots").jsonObject
    private val addedTokens = colors.getValue("noAndroidName").jsonObject

    /** Token colours Android leaves where they are for now, by appearance, with the PR that moves them. */
    private val deferred = emptyMap<String, Set<String>>()

    @Test
    fun `every slot matches its token in both appearances`() {
        val mismatches = mutableListOf<String>()
        forEachComparedToken { key, name, token ->
            val read = slotReaders[name] ?: return@forEachComparedToken
            for (appearance in appearances(token)) {
                if (appearance in deferred[key].orEmpty()) continue
                val scheme = if (appearance == DARK) FlipcashDarkColors else FlipcashLightColors
                val expected = token.getValue(tokenField(appearance)).jsonPrimitive.content
                val actual = read(scheme)
                if (!matches(actual, expected)) mismatches += "$name ($appearance): ${hex(actual)}, token $expected"
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    @Test
    fun `every token with an Android name has a slot`() {
        val missing = mutableListOf<String>()
        forEachComparedToken { key, name, token ->
            val named = token["androidName"] != null || key in slotTokens
            if (named && name !in slotReaders) missing += name
        }
        assertTrue(missing.isEmpty(), "No slot for: ${missing.joinToString()}")
    }

    @Test
    fun `every Material 3 role the tokens map matches in both appearances`() {
        val roles = colors.getValue("m3Roles").jsonObject.getValue("roles").jsonObject
        val mismatches = mutableListOf<String>()
        for ((role, spec) in roles) {
            val read = material3Readers[role] ?: fail("No reader for the M3 role $role")
            for (appearance in listOf(DARK, LIGHT)) {
                val scheme = if (appearance == DARK) FlipcashDarkColors else FlipcashLightColors
                val expected = expectedM3(spec.jsonObject, appearance)
                val actual = read(scheme.toMaterial3())
                if (!matches(actual, expected)) mismatches += "$role ($appearance): ${hex(actual)}, token $expected"
            }
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    // The tokens bake each composite from iOS's unrounded opacity, so the 8-bit fill lands within a step.
    @Test
    fun `each surfaceContainer is its fill flattened over the ground`() {
        for (scheme in listOf(FlipcashDarkColors, FlipcashLightColors)) {
            with(scheme) {
                assertWithinAStep(backgroundRow.compositeOver(backgroundMain), surfaceContainerLow)
                assertWithinAStep(fillSubtle.compositeOver(backgroundMain), surfaceContainer)
                assertWithinAStep(fillControl.compositeOver(backgroundMain), surfaceContainerHigh)
                assertWithinAStep(fillSelected.compositeOver(backgroundMain), surfaceContainerHighest)
            }
        }
    }

    private fun assertWithinAStep(expected: Color, actual: Color) {
        val e = expected.toArgb()
        val a = actual.toArgb()
        val worst = listOf(16, 8, 0).maxOf { shift -> abs(((e shr shift) and 0xFF) - ((a shr shift) and 0xFF)) }
        assertTrue(worst <= 1, "${hex(actual)} is not ${hex(expected)} within a step")
    }

    @Test
    fun `each scheme says which appearance it is`() {
        assertEquals(true, FlipcashDarkColors.isDark)
        assertEquals(false, FlipcashLightColors.isDark)
    }

    /** Runs [block] for each colour token with a value, keyed by the Android name it lands on. */
    private fun forEachComparedToken(block: (key: String, name: String, token: JsonObject) -> Unit) {
        for ((key, element) in slotTokens + addedTokens) {
            val token = element.jsonObject
            if (token["value"] == null) continue // Android-only, nothing to compare.
            val name = token["androidName"]?.jsonPrimitive?.content ?: key
            block(key, name, token)
        }
    }

    /** The appearances a token is compared in: both, unless its `compared` marker names Android's. */
    private fun appearances(token: JsonObject): List<String> {
        val android = token["compared"]?.jsonObject?.get("android") ?: return listOf(DARK, LIGHT)
        return android.jsonArray.map { it.jsonPrimitive.content }
    }

    private fun expectedM3(spec: JsonObject, appearance: String): String {
        val field = tokenField(appearance)
        spec["slot"]?.let { slot ->
            return slotTokens.getValue(slot.jsonPrimitive.content).jsonObject.getValue(field).jsonPrimitive.content
        }
        spec["role"]?.let { role ->
            return addedTokens.getValue(role.jsonPrimitive.content).jsonObject.getValue(field).jsonPrimitive.content
        }
        return spec.getValue(field).jsonPrimitive.content
    }

    private fun tokenField(appearance: String) = if (appearance == DARK) "value" else "light"

    /** Red, green and blue exactly; alpha within one step, the tokens' tolerance. */
    private fun matches(actual: Color, expected: String): Boolean {
        val argb = actual.toArgb()
        val want = expected.removePrefix("#").toLong(16)
        val rgbMatches = (argb and 0xFFFFFF).toLong() == (want shr 8)
        val alpha = (argb ushr 24) and 0xFF
        return rgbMatches && abs(alpha - (want and 0xFF).toInt()) <= 1
    }

    private fun hex(color: Color): String {
        val argb = color.toArgb()
        val rgb = (argb and 0xFFFFFF).toString(16).padStart(6, '0')
        val alpha = ((argb ushr 24) and 0xFF).toString(16).padStart(2, '0')
        return "#${rgb}$alpha".uppercase()
    }

    private fun readTokens(): String {
        val resource = javaClass.classLoader?.getResource("design-tokens.json")
        if (resource != null) return resource.readText()
        return File("src/commonTest/resources/design-tokens.json").readText()
    }

    private companion object {
        const val DARK = "dark"
        const val LIGHT = "light"

        val slotReaders: Map<String, (ColorScheme) -> Color> = mapOf(
            "backgroundMain" to { it.backgroundMain },
            "backgroundSecondary" to { it.backgroundSecondary },
            "backgroundRow" to { it.backgroundRow },
            "coverPlaceholder" to { it.coverPlaceholder },
            "fillSubtle" to { it.fillSubtle },
            "fillControl" to { it.fillControl },
            "fillSelected" to { it.fillSelected },
            "action" to { it.action },
            "textAction" to { it.textAction },
            "actionDisabled" to { it.actionDisabled },
            "textActionDisabled" to { it.textActionDisabled },
            "actionSecondary" to { it.actionSecondary },
            "textActionSecondaryDisabled" to { it.textActionSecondaryDisabled },
            "unreadIndicator" to { it.unreadIndicator },
            "indicatorSecondary" to { it.indicatorSecondary },
            "badgeFocus" to { it.badgeFocus },
            "warning" to { it.warning },
            "warningSecondary" to { it.warningSecondary },
            "textWarning" to { it.textWarning },
            "textError" to { it.textError },
            "success" to { it.success },
            "textSuccess" to { it.textSuccess },
            "textMain" to { it.textMain },
            "textSecondary" to { it.textSecondary },
            "textPlaceholder" to { it.textPlaceholder },
            "rowSeparator" to { it.rowSeparator },
            "bannerSuccess" to { it.bannerSuccess },
            "bannerInfo" to { it.bannerInfo },
            "bannerError" to { it.bannerError },
            "checkmarkBackground" to { it.checkmarkBackground },
            "reactionBoost" to { it.reactionBoost },
            "scrim" to { it.scrim },
            "Sentiment.positive" to { it.sentiment.positive },
            "Sentiment.positiveSecondary" to { it.sentiment.positiveSecondary },
            "Sentiment.negative" to { it.sentiment.negative },
            "Sentiment.negativeSecondary" to { it.sentiment.negativeSecondary },
            "chat.incomingBubble.background" to { it.chat.incomingBubble.background },
            "chat.outgoingBubble.background" to { it.chat.outgoingBubble.background },
            "ChatStyle.sentText" to { it.chat.sentText },
            "ChatStyle.secondaryText" to { it.chat.secondaryText },
            "ChatStyle.accentColor" to { it.chat.accent },
            "ChatStyle.accentTint" to { it.chat.accentTint },
            "ChatStyle.accentRing" to { it.chat.accentRing },
            "ChatStyle.quiet" to { it.chat.quiet },
            "ChatStyle.avatarStroke" to { it.chat.avatarStroke },
            "ChatStyle.replyIconColor" to { it.chat.replyIcon },
            "ChatStyle.mentionText" to { it.chat.mentionText },
            "ChatStyle.cardFill" to { it.chat.cardFill },
            "ChatStyle.pillFill" to { it.chat.pillFill },
        )

        val material3Readers: Map<String, (Material3ColorScheme) -> Color> = mapOf(
            "background" to { it.background },
            "surface" to { it.surface },
            "onBackground" to { it.onBackground },
            "onSurface" to { it.onSurface },
            "onSurfaceVariant" to { it.onSurfaceVariant },
            "primary" to { it.primary },
            "onPrimary" to { it.onPrimary },
            "surfaceContainerLow" to { it.surfaceContainerLow },
            "surfaceContainer" to { it.surfaceContainer },
            "surfaceContainerHigh" to { it.surfaceContainerHigh },
            "surfaceContainerHighest" to { it.surfaceContainerHighest },
            "outlineVariant" to { it.outlineVariant },
            "scrim" to { it.scrim },
            "surfaceTint" to { it.surfaceTint },
        )
    }
}
