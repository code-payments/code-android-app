package com.flipcash.app.messenger.internal.request

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.util.resources.AndroidResources
import com.getcode.util.resources.LocalSystemSettings
import com.getcode.util.resources.SettingsHelper
import com.getcode.util.resources.StubSettingsHelper
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w402dp-h900dp-xhdpi")
class PaymentRequestFailureMotionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun ringShakesBeforeRetry() = failure(reduced = false)

    @Test
    fun reducedMotionGoesStraightToRetry() = failure(reduced = true)

    private fun failure(reduced: Boolean) {
        val pay = mutableStateOf(RequestPayFlow.State(open = true, tray = true, finishing = true))
        val calls = mutableListOf<HapticFeedbackType>()
        val haptics = object : HapticFeedback {
            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                calls += hapticFeedbackType
            }
        }
        val settings = object : SettingsHelper by StubSettingsHelper {
            override fun getGlobalFloatSettingsValue(key: String) = if (reduced) 0f else 1f
        }
        val resources = AndroidResources(rule.activity)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            FlipcashTheme {
                CompositionLocalProvider(LocalSystemSettings provides settings, LocalHapticFeedback provides haptics) {
                    PaymentRequestPayTraySheet(
                        pay.value, emptyMap(), null, null, resources, { false }, {}, {}, {}, {}, {}, {},
                    )
                }
            }
        }
        rule.mainClock.advanceTimeBy(1000)
        val ring = rule.onNodeWithTag(PAY_TRAY_RING_TAG, useUnmergedTree = true)
        val swipe = rule.onNodeWithTag(PAY_TRAY_SWIPE_TAG, useUnmergedTree = true)
        val start = ring.fetchSemanticsNode().boundsInRoot.center.x
        rule.runOnIdle {
            pay.value = pay.value.copy(finishing = false, topUpSafe = "$5.00")
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeBy(64)
        rule.waitForIdle()
        assertEquals(listOf(HapticFeedbackType.Reject), calls)
        if (reduced) {
            ring.assertDoesNotExist()
        } else {
            swipe.assertDoesNotExist()
            val offsets = List(12) {
                rule.mainClock.advanceTimeByFrame()
                ring.fetchSemanticsNode().boundsInRoot.center.x - start
            }
            assertTrue(offsets.min() < -1 && offsets.max() > 1, offsets.toString())
        }
        rule.mainClock.advanceTimeBy(1000)
        ring.assertDoesNotExist()
        swipe.assertExists()
        assertEquals(listOf(HapticFeedbackType.Reject), calls)
    }
}
