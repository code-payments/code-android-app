package com.flipcash.app.theme.internal

import androidx.compose.ui.unit.Dp
import com.getcode.theme.ButtonMetrics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Holds [ButtonMetrics] to the shared tokens' `metrics.button` and `metrics.bottomEdge`: each metric
 * takes the token's Android value where it records one (the M3 heights), and the shared value
 * otherwise.
 */
class ButtonTokenConformanceTest {

    private val metrics = Json.parseToJsonElement(readTokens()).jsonObject
        .getValue("metrics").jsonObject
    private val button = metrics.getValue("button").jsonObject
    private val bottomEdge = metrics.getValue("bottomEdge").jsonObject

    @Test
    fun `button metrics match the tokens`() {
        val mismatches = buildList {
            compare("Metrics.buttonHeight", ButtonMetrics.Height)
            compare("Metrics.buttonHeightThin", ButtonMetrics.CompactHeight)
            compare("TextLinkButtonStyle.height", ButtonMetrics.TextLinkHeight)
            compare("Metrics.buttonGap", ButtonMetrics.Gap)
            compare("Metrics.buttonPadding", ButtonMetrics.HorizontalInset)
            compare("View.bottomEdgePadding", ButtonMetrics.BottomEdgeInset, bottomEdge)
            compare("Metrics.buttonPaddingUnderTextLink", ButtonMetrics.BottomEdgeInsetUnderTextLink, bottomEdge)
            val scale = androidValue(button.getValue("ButtonStyle.minimumScaleFactor").jsonObject)
            if (scale != ButtonMetrics.MinimumScaleFactor) add("minimumScaleFactor ${ButtonMetrics.MinimumScaleFactor}, token $scale")
        }
        assertEquals(emptyList(), mismatches)
    }

    private fun MutableList<String>.compare(key: String, actual: Dp, group: JsonObject = button) {
        val token = androidValue(group.getValue(key).jsonObject)
        if (actual.value != token) add("$key ${actual.value}, token $token")
    }

    private fun androidValue(token: JsonObject): Float {
        val android = token["android"] as? JsonObject
        return (android?.get("value") ?: token.getValue("value")).jsonPrimitive.float
    }

    private fun readTokens(): String {
        // Gradle runs host tests from the module directory.
        return File("src/commonTest/resources/design-tokens.json").readText()
    }
}
