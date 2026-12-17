package com.flipcash.app.balance.internal

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.AppRoute
import com.flipcash.app.theme.FlipcashPreview
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The group money shell has no You tab, so the Money avatar that opens You also takes the You
 * tab's long press: the account switcher. The app passes a null callback while the switcher's gate
 * is closed; then a hold on the avatar does nothing, with no haptic, and a tap still opens You.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MoneyProfileLongPressTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val haptics = mutableListOf<HapticFeedbackType>()
    private val events = mutableListOf<WalletViewModel.Event>()
    private var longClicks = 0

    private fun setBar(
        onProfileLongClick: (() -> Unit)?,
    ) {
        composeRule.setContent {
            FlipcashPreview {
                CompositionLocalProvider(
                    LocalHapticFeedback provides object : HapticFeedback {
                        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                            haptics += hapticFeedbackType
                        }
                    },
                ) {
                    MoneyTitleBar(
                        profileAvatar = { Text("AB", modifier = Modifier.fillMaxSize()) },
                        dispatchEvent = { events += it },
                        onProfileLongClick = onProfileLongClick,
                    )
                }
            }
        }
    }

    @Test
    fun `gate open - long press on the avatar fires the haptic and opens the switcher`() {
        setBar(onProfileLongClick = { longClicks++ })

        composeRule.onNodeWithTag("money_profile").performTouchInput { longClick() }

        assertEquals(1, longClicks)
        assertEquals(listOf(HapticFeedbackType.LongPress), haptics)
        assertEquals(emptyList(), events)
    }

    @Test
    fun `gate closed - long press on the avatar does nothing`() {
        setBar(onProfileLongClick = null)

        composeRule.onNodeWithTag("money_profile").performTouchInput { longClick() }

        assertEquals(0, longClicks)
        assertEquals(emptyList(), haptics)
        // Not a slow tap: a hold does not open You.
        assertEquals(emptyList(), events)
    }

    @Test
    fun `gate closed - a tap on the avatar still opens You`() {
        setBar(onProfileLongClick = null)

        composeRule.onNodeWithTag("money_profile").performTouchInput { click() }

        assertEquals(listOf<WalletViewModel.Event>(WalletViewModel.Event.OpenScreen(AppRoute.Menu.OwnProfile)), events)
        assertEquals(emptyList(), haptics)
    }

    @Test
    fun `gate open - a tap on the avatar still opens You`() {
        setBar(onProfileLongClick = { longClicks++ })

        composeRule.onNodeWithTag("money_profile").performTouchInput { click() }

        assertEquals(listOf<WalletViewModel.Event>(WalletViewModel.Event.OpenScreen(AppRoute.Menu.OwnProfile)), events)
        assertEquals(0, longClicks)
        assertEquals(emptyList(), haptics)
    }

    @Test
    fun `initials fill the avatar with no separate badge layer in the bar`() {
        setBar(onProfileLongClick = null)

        val avatar = composeRule.onNodeWithTag("money_profile")
        avatar.assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
        val initials = composeRule.onNodeWithText("AB", useUnmergedTree = true)
        initials.assertWidthIsEqualTo(36.dp).assertHeightIsEqualTo(36.dp)
        composeRule.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(1)

        val avatarNode = avatar.fetchSemanticsNode()
        val targetCenter = avatarNode.boundsInRoot.center
        val initialsCenter = initials.fetchSemanticsNode().boundsInRoot.center
        assertEquals(targetCenter.x, initialsCenter.x, 0.5f, "initials center x")
        assertEquals(targetCenter.y, initialsCenter.y, 0.5f, "initials center y")

        // The target sits directly in the full-width bar. The old badge overlay wrapped
        // it in another target-sized box even when the badge slot drew nothing.
        val target = avatarNode.layoutInfo
        assertTrue(requireNotNull(target.parentInfo).width > target.width)
    }

    @Test
    fun `gate closed - accessible long click does nothing`() {
        setBar(onProfileLongClick = null)

        composeRule.onNodeWithTag("money_profile").performSemanticsAction(SemanticsActions.OnLongClick)

        assertEquals(0, longClicks)
        assertEquals(emptyList(), haptics)
        assertEquals(emptyList(), events)
    }

    @Test
    fun `gate open - accessible long click opens the switcher`() {
        setBar(onProfileLongClick = { longClicks++ })

        composeRule.onNodeWithTag("money_profile").performSemanticsAction(SemanticsActions.OnLongClick)

        assertEquals(1, longClicks)
        assertEquals(emptyList(), events)
    }
}
