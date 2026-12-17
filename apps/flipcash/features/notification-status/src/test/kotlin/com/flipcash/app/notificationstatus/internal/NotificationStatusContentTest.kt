package com.flipcash.app.notificationstatus.internal

import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.flipcash.app.auth.push.PushRegistrationAttempt
import com.flipcash.app.auth.push.PushRegistrationOutcome
import com.flipcash.app.notificationstatus.internal.NotificationStatusViewModel.Event
import com.flipcash.app.notificationstatus.internal.NotificationStatusViewModel.State
import com.flipcash.core.R
import com.getcode.theme.DesignSystem
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi")
class NotificationStatusContentTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val healthy = DeviceSnapshot(
        notificationsAllowed = true,
        channels = StatusChannel.entries.map { ChannelSetting(it, importance = 4) },
        ignoringBatteryOptimizations = true,
        backgroundRestricted = false,
        standbyBucket = "active",
        playServices = PlayServices.Available,
    )
    private val failure = RegistrationState.Finished(PushRegistrationOutcome.NoToken)
    private val actions = listOf(
        R.string.action_manageInSystemSettings,
        R.string.action_sendTestNotification,
        R.string.action_shareReport,
    )
    private var state by mutableStateOf(State())

    private fun show(scale: Float = 1f) {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                DesignSystem {
                    NotificationStatusContent(
                        state = state,
                        topPadding = 0.dp,
                        scrollState = rememberScrollState(),
                        hazeState = rememberHazeState(),
                        onFix = {},
                        onToggleExpanded = { state = state.copy(expanded = !state.expanded) },
                        onManage = {},
                        onSendTest = {},
                        onShareReport = {},
                    )
                }
            }
        }
    }

    private fun node(id: Int) = rule.onNodeWithText(rule.activity.getString(id))
    private fun bounds(id: Int) = node(id).getUnclippedBoundsInRoot()
    private fun rows() = actions.map { node(it).assertHasClickAction().getUnclippedBoundsInRoot() }

    @Test
    fun registrationFirst() {
        state = State(registration = failure)
        show()
        node(R.string.title_notificationStatusChecking).assertExists()
        rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand)).assertDoesNotExist()
        val hidden = actions + listOf(
            R.string.action_tryAgain,
            R.string.description_notificationTestFooter,
            R.string.title_notificationCheckRegistered,
        )
        hidden.forEach { node(it).assertDoesNotExist() }
        state = State(device = healthy, registration = failure, checked = true)
        assertTrue(bounds(R.string.action_tryAgain).bottom <= rows().first().top)
    }

    @Test
    fun largeTextPassShowsCountAndKeepsDisclosure() {
        state = State(device = healthy, registrationBelowActions = true)
        show(2f)
        val before = rows()
        node(actions[1]).assertIsEnabled()
        node(R.string.description_notificationTestFooter).assertExists()
        state = state.copy(
            registration = RegistrationState.Finished(PushRegistrationOutcome.Ok),
            checked = true,
        )
        assertEquals(before, rows())
        val count = state.status.rows.size
        val text = rule.activity.resources.getQuantityString(R.plurals.title_notificationStatusChecksPassed, count, count)
        rule.onNodeWithText(text, substring = true).assertExists()
        node(R.string.title_notificationStatusWorking).performClick()
        node(R.string.title_notificationCheckRegistered).assertExists()
        node(R.string.action_tryAgain).assertDoesNotExist()
    }

    @Test
    fun retryStaysDisabledDuringRequestAndDisappearsOnRecovery() {
        state = State(
            device = healthy,
            registration = failure,
            lastFinished = failure,
            checked = true,
            registrationBelowActions = true,
        )
        show()
        node(R.string.action_tryAgain).assertIsEnabled()
        state = state.copy(registration = RegistrationState.Checking)
        node(R.string.action_tryAgain).assertIsNotEnabled()
        state = state.copy(registration = failure)
        node(R.string.action_tryAgain).assertIsEnabled()
        state = state.copy(
            registration = RegistrationState.Finished(PushRegistrationOutcome.Ok),
        )
        node(R.string.action_tryAgain).assertDoesNotExist()
        node(R.string.title_notificationCheckRegistered).assertDoesNotExist()
        node(R.string.title_notificationStatusWorking).assertExists()
    }

    @Test
    fun knownSuccessStaysAboveActionsDuringRecheck() {
        val success = RegistrationState.Finished(PushRegistrationOutcome.Ok)
        state = State(
            device = healthy.copy(notificationsAllowed = false),
            checked = true,
            registration = success,
            lastFinished = success,
            settledSummary = Summary.NotificationsOff,
        )
        show()
        val before = rows()
        assertTrue(bounds(R.string.title_notificationCheckRegistered).bottom <= before.first().top)
        applyEvent(Event.RecheckStarted)
        applyEvent(Event.RegistrationStarted)
        assertEquals(before, rows())
        assertTrue(bounds(R.string.title_notificationCheckRegistered).bottom <= before.first().top)
    }

    @Test fun offSuccess() = resolution(1f, allowed = false)
    @Test fun offSuccessLarge() = resolution(2f, allowed = false)
    @Test fun expandedSuccess() = resolution(1f, allowed = true)
    @Test fun expandedSuccessLarge() = resolution(2f, allowed = true)
    @Test fun retryRecovery() = resolution(1f, allowed = true, retry = true)
    @Test fun retryRecoveryLarge() = resolution(2f, allowed = true, retry = true)
    @Test fun offRetryRecovery() = resolution(1f, allowed = false, retry = true)
    @Test fun offRetryRecoveryLarge() = resolution(2f, allowed = false, retry = true)

    private fun applyEvent(event: Event) {
        state = NotificationStatusViewModel.updateStateForEvent(event)(state)
    }

    private fun resolution(scale: Float, allowed: Boolean, retry: Boolean = false) {
        fun result(outcome: PushRegistrationOutcome) =
            Event.RegistrationFinished(PushRegistrationAttempt(outcome, null, null), null)

        val device = healthy.copy(notificationsAllowed = allowed)
        applyEvent(Event.DeviceRead(device))
        show(scale)
        if (allowed) node(R.string.title_notificationStatusChecking).performClick()
        val footer = if (allowed) {
            R.string.description_notificationTestFooter
        } else {
            R.string.description_notificationStatusTestDisabled
        }
        val caption = bounds(footer)
        val initial = rows()
        assertTrue(initial.last().bottom <= caption.top)

        fun checkPlacement() {
            val registration = R.string.title_notificationCheckRegistered
            rule.onAllNodesWithText(rule.activity.getString(registration)).assertCountEquals(1)
            assertTrue(bounds(registration).top >= caption.bottom)
            assertEquals(caption, bounds(footer))
            if (allowed) {
                node(actions[1]).assertIsEnabled()
                rule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse)).assertHasClickAction()
            } else {
                node(actions[1]).assertIsNotEnabled()
                assertTrue(bounds(R.string.action_turnOn).bottom <= initial.first().top)
            }
        }

        fun transition(step: String, vararg events: Event) {
            val before = rows()
            rule.mainClock.autoAdvance = false
            events.forEach(::applyEvent)
            rule.mainClock.advanceTimeByFrame()
            rule.mainClock.advanceTimeBy(128)
            val during = rows()
            rule.mainClock.autoAdvance = true
            val after = rows()
            println("scale=$scale allowed=$allowed retry=$retry step=$step before=$before during=$during after=$after")
            assertEquals(initial, before)
            assertEquals(before, during)
            assertEquals(before, after)
            checkPlacement()
        }

        checkPlacement()
        if (retry) {
            transition("failure", result(PushRegistrationOutcome.NoToken))
            node(R.string.action_tryAgain).assertIsEnabled()
            transition("retry", Event.RegistrationStarted)
            node(R.string.action_tryAgain).assertIsNotEnabled()
        }
        transition("success", result(PushRegistrationOutcome.Ok))
        node(R.string.action_tryAgain).assertDoesNotExist()
        transition("recheck", Event.RecheckStarted, Event.RegistrationStarted)
        transition("local", Event.DeviceRead(device))
        transition("recovered", result(PushRegistrationOutcome.Ok))
        node(R.string.action_tryAgain).assertDoesNotExist()
    }

    @Test fun folded() = lateFailure(1f)
    @Test fun foldedLarge() = lateFailure(2f)
    @Test fun expanded() = lateFailure(1f, expand = true)
    @Test fun expandedLarge() = lateFailure(2f, expand = true)
    @Test fun permissionOff() = lateFailure(1f, allowed = false)
    @Test fun permissionOffLarge() = lateFailure(2f, allowed = false)

    private fun lateFailure(scale: Float, allowed: Boolean = true, expand: Boolean = false) {
        state = State(device = healthy.copy(notificationsAllowed = allowed), registrationBelowActions = true)
        show(scale)
        if (expand) node(R.string.title_notificationStatusChecking).performClick()
        val footer = if (allowed) {
            R.string.description_notificationTestFooter
        } else {
            R.string.description_notificationStatusTestDisabled
        }
        val before = rows()
        val caption = bounds(footer)
        assertTrue(before.last().bottom <= caption.top)
        if (allowed) node(actions[1]).assertIsEnabled() else node(actions[1]).assertIsNotEnabled()
        rule.mainClock.autoAdvance = false
        state = state.copy(registration = failure, checked = true, firstResultIn = true)
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeBy(128)
        val during = rows()
        rule.mainClock.autoAdvance = true
        val after = rows()
        println("scale=$scale allowed=$allowed expanded=$expand before=$before during=$during after=$after")
        assertEquals(before, during)
        assertEquals(before, after)
        assertEquals(caption, bounds(footer))
        if (allowed) {
            node(actions[1]).assertIsEnabled()
            val title = rule.activity.resources.getQuantityString(R.plurals.title_notificationStatusThingsToFix, 1, 1)
            rule.onNodeWithText(title).assertExists()
            val action = if (expand) SemanticsActions.Collapse else SemanticsActions.Expand
            rule.onNode(SemanticsMatcher.keyIsDefined(action)).assertHasClickAction()
            if (!expand) node(R.string.title_notificationCheckAllowed).assertDoesNotExist()
        } else {
            node(actions[1]).assertIsNotEnabled()
            assertTrue(bounds(R.string.action_turnOn).bottom <= before.first().top)
        }
        if (expand) assertTrue(bounds(R.string.title_notificationCheckAllowed).bottom <= before.first().top)
        for (id in listOf(R.string.title_notificationCheckRegistered, R.string.action_tryAgain)) {
            rule.onAllNodesWithText(rule.activity.getString(id)).assertCountEquals(1)
            assertTrue(bounds(id).top >= caption.bottom)
        }
        node(R.string.action_tryAgain).assertIsEnabled()
    }
}
