package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.flipcash.app.messenger.internal.PrivateLeave
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The owning flow lands a private leave, whichever of its steps is on screen when it succeeds. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class PrivateLeaveLandingEffectTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val chat = mockk<NavKey>(relaxed = true)
    private val stack = NavBackStack<NavKey>(AppRoute.Tabs.Chats).apply {
        add(AppRoute.Messaging.ArchivedChats)
        add(chat)
    }
    private val navigator = CodeNavigator(
        backStack = stack,
        resultStore = EmptyCodeNavigator.resultStore,
        onRootReached = {},
    )
    private val before = stack.toList()

    private val leave = MutableStateFlow<PrivateLeave?>(null)
    private var onProfile by mutableStateOf(true)

    private fun show() {
        composeRule.setContent {
            CompositionLocalProvider(LocalCodeNavigator provides navigator) {
                PrivateLeaveLandingEffect(leave)
                Text(if (onProfile) "Group Info" else "Conversation")
            }
        }
    }

    private fun settleOn(value: PrivateLeave?) {
        composeRule.runOnIdle { leave.value = value }
        composeRule.waitForIdle()
    }

    @Test
    fun aLeaveThatSucceedsWhileTheChatIsOpenLandsOnTheChatList() {
        show()
        settleOn(PrivateLeave.Pending)
        composeRule.runOnIdle { onProfile = false }
        composeRule.waitForIdle()

        settleOn(PrivateLeave.Succeeded)

        assertEquals<List<NavKey>>(listOf(AppRoute.Tabs.Chats), stack.toList())
    }

    @Test
    fun aLeaveThatWasAlreadyConfirmedLandsWhenTheFlowComesBack() {
        leave.value = PrivateLeave.Succeeded

        show()
        composeRule.waitForIdle()

        assertEquals<List<NavKey>>(listOf(AppRoute.Tabs.Chats), stack.toList())
    }

    @Test
    fun aLeaveThatFailsLandsNowhere() {
        show()
        settleOn(PrivateLeave.Pending)
        settleOn(null)

        assertEquals(before, stack.toList())
    }

    /** The effect only helps where the flow composes it, and that screen can't be built here. */
    @Test
    fun theChatFlowComposesTheLanding() {
        val source = File("src/main/kotlin/com/flipcash/app/messenger/ChatFlowScreen.kt").readLines()
        assertTrue(
            source.any {
                it.trim().startsWith("PrivateLeaveLandingEffect(") && "it.privateLeave" in it
            },
        )
    }

    @Test
    fun nothingLandsWithoutAPrivateLeave() {
        show()
        composeRule.waitForIdle()

        assertEquals(before, stack.toList())
    }
}
