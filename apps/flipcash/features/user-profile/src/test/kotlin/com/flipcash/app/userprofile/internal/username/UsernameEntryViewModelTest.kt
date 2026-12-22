package com.flipcash.app.userprofile.internal.username

import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.ProfileField
import com.flipcash.analytics.events.ProfileEvents
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.userprofile.internal.username.UsernameEntryViewModel.Event
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.user.UserManager
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.job
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class UsernameEntryViewModelTest {

    @get:Rule
    val mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val analytics = RecordingAnalytics()
    // Mockito for the Result-returning suspend method (MockK double-boxes Result inline class)
    private val profileController = mock<ProfileController>()

    private fun createViewModel(): UsernameEntryViewModel {
        val userManager = mockk<UserManager>(relaxed = true)
        every { userManager.state } returns MutableStateFlow(UserManager.State())
        return UsernameEntryViewModel(
            userManager = userManager,
            profileController = profileController,
            userFlags = mockk(relaxed = true),
            resources = FakeResourceHelper(),
            exchange = mockk(relaxed = true),
            analytics = analytics,
        )
    }

    @After
    fun tearDown() = BottomBarManager.clear()

    // BaseViewModel publishes on Default. Subscribe before sending the command, then
    // join the model's jobs before MainCoroutineRule resets Main.
    private suspend fun checkUsername(expected: Event) {
        val model = createViewModel()
        try {
            model.eventFlow.onSubscription { model.dispatchEvent(Event.CheckUsername) }
                .first { it == expected }
        } finally {
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun `a claimed username sends Profile Field Saved for the username`() = runTest(mainCoroutineRule.dispatcher) {
        whenever(profileController.setUsername(any())).thenReturn(Result.success(Unit))

        checkUsername(Event.OnUsernameApproved)

        assertEquals(listOf<AnalyticsEvent>(ProfileEvents.fieldSaved(ProfileField.USERNAME)), analytics.events)
    }

    @Test
    fun `a failed username claim sends nothing`() = runTest(mainCoroutineRule.dispatcher) {
        whenever(profileController.setUsername(any())).thenReturn(Result.failure(IllegalStateException("boom")))

        checkUsername(Event.UpdateProcessingState())

        assertEquals(emptyList<AnalyticsEvent>(), analytics.events)
    }
}
