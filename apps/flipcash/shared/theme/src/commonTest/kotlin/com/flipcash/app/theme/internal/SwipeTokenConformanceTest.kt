package com.flipcash.app.theme.internal

import com.getcode.theme.DurationBounce
import com.getcode.theme.SwipeMetrics
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.float
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Holds [SwipeMetrics] to the shared tokens: `metrics.swipe` (the commit rule's thresholds
 * included), the swipe's springs and its timings. The commit rule decides when money moves, so a
 * token change that would move it fails here before it ships.
 */
class SwipeTokenConformanceTest {

    private val tokens = Json.parseToJsonElement(readTokens()).jsonObject
    private val swipe = tokens.getValue("metrics").jsonObject.getValue("swipe").jsonObject

    @Test
    fun `swipe metrics match the tokens`() {
        val mismatches = buildList {
            compare("SwipeMetrics.height", SwipeMetrics.Height.value)
            compare("SwipeMetrics.thumbInset", SwipeMetrics.ThumbInset.value)
            compare("SwipeMetrics.thumbWidth", SwipeMetrics.ThumbWidth.value)
            compare("SwipeMetrics.arrowSize", SwipeMetrics.ArrowSize.value)
            compare("SwipeMetrics.disabledOpacity", SwipeMetrics.DisabledOpacity)
            compare("SwipeMetrics.labelMinimumScale", SwipeMetrics.LabelMinimumScale)
            compare("SwipeMetrics.nudgeDistance", SwipeMetrics.NudgeDistance.value)
            compare("SwipeMetrics.pressScale", SwipeMetrics.PressScale)
            compare("SwipeMetrics.pressDim", SwipeMetrics.PressDim)
            compare("SwipeMetrics.shakeDistance", SwipeMetrics.ShakeDistance.value)
            compare("SwipeMetrics.shakeCount", SwipeMetrics.ShakeCount.toFloat())
            compare("SwipeMetrics.failureTint", SwipeMetrics.FailureTint)
            compare("SwipeControl.Layout.commitFraction", SwipeMetrics.CommitFraction)
            compare("SwipeControl.Layout.velocityAssistFraction", SwipeMetrics.VelocityAssistFraction)
            compare("SwipeControl.Layout.velocityAssistMinimum", SwipeMetrics.VelocityAssistMinimum.value)
        }
        assertEquals(emptyList(), mismatches)
    }

    @Test
    fun `swipe springs and timings match the tokens`() {
        val springs = tokens.getValue("springs").jsonObject
        val timings = tokens.getValue("timings").jsonObject
        val delays = tokens.getValue("delays").jsonObject
        val mismatches = buildList {
            spring(springs, "SwipeMetrics.snapBack", SwipeMetrics.SnapBack)
            spring(springs, "SwipeMetrics.press", SwipeMetrics.Press)
            spring(springs, "SwipeMetrics.nudge", SwipeMetrics.Nudge)
            millis(timings, "SwipeMetrics.shakeDuration", SwipeMetrics.ShakeDurationMillis.toLong())
            millis(timings, "SwipeMetrics.failureTintFade", SwipeMetrics.FailureTintFadeMillis.toLong())
            millis(timings, "SwipeMetrics.reduceMotionFade", SwipeMetrics.ReduceMotionFadeMillis.toLong())
            val hold = delays.getValue("SwipeMetrics.failureHold").jsonObject.getValue("value").jsonPrimitive.float
            if (abs(hold * 1000 - SwipeMetrics.FailureHoldMillis) > 0.5f) add("failureHold ${SwipeMetrics.FailureHoldMillis} ms, token $hold s")
        }
        assertEquals(emptyList(), mismatches)
    }

    @Test
    fun `the press and snap springs map to the plan's Compose values`() {
        // Redesign plan §3: press 0.3/0.25 is spring(0.75, 439) and snap 0.4/0 is spring(1, 247).
        assertEquals(0.75f, SwipeMetrics.Press.dampingRatio)
        assertEquals(439f, SwipeMetrics.Press.stiffness, 0.5f)
        assertEquals(1f, SwipeMetrics.SnapBack.dampingRatio)
        assertEquals(247f, SwipeMetrics.SnapBack.stiffness, 0.5f)
    }

    private fun MutableList<String>.compare(key: String, actual: Float) {
        val token = swipe.getValue(key).jsonObject.getValue("value").jsonPrimitive.float
        if (abs(actual - token) > 0.0001f) add("$key $actual, token $token")
    }

    private fun MutableList<String>.spring(springs: JsonObject, key: String, actual: DurationBounce) {
        val value = springs.getValue(key).jsonObject.getValue("value").jsonObject
        val duration = value.getValue("duration").jsonPrimitive.float
        val bounce = value.getValue("bounce").jsonPrimitive.float
        if (actual.duration != duration || actual.bounce != bounce) add("$key $actual, token $duration/$bounce")
    }

    private fun MutableList<String>.millis(timings: JsonObject, key: String, actual: Long) {
        val seconds = timings.getValue(key).jsonObject.getValue("value").jsonObject.getValue("duration").jsonPrimitive.float
        if (abs(seconds * 1000 - actual) > 0.5f) add("$key $actual ms, token $seconds s")
    }

    private fun readTokens(): String {
        // Gradle runs host tests from the module directory.
        return File("src/commonTest/resources/design-tokens.json").readText()
    }
}
