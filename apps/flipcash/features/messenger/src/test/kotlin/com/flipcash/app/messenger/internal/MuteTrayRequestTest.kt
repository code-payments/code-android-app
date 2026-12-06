package com.flipcash.app.messenger.internal

import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The mute and silence trays confirm, then wait: the view model reports the request in flight for
 * the CTA's spinner, ignores a second confirm meanwhile, and calls back once the answer is in,
 * after the error tray on a failure, so the tray closes over the answer rather than on the tap.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MuteTrayRequestTest {

    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true)
    private val chatController = mockk<ChatController>(relaxed = true)
    private val resources = mockk<ResourceHelper>(relaxed = true)
    private val analytics = RecordingAnalytics()
    private val toasts = mockk<SystemToastController>(relaxed = true)
    private val chatId = ChatId(ByteArray(16) { 3 }.toList())
    private val otherId = ChatId(ByteArray(16) { 4 }.toList())
    private val userId = listOf<Byte>(1)
    private var done = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        BottomBarManager.clear()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        BottomBarManager.clear()
    }

    private fun muteViewModel() = MuteChatViewModel(chatCoordinator, resources, analytics)

    private fun silenceViewModel() =
        SilenceUserViewModel(chatController, resources, toasts, analytics, GroupRestrictionWrites())

    @Test
    fun `a mute is in flight until it answers, then calls back once`() {
        val answer = CompletableDeferred<Result<Unit>>()
        coEvery { chatCoordinator.mute(any(), any()) } coAnswers { answer.await() }
        val viewModel = muteViewModel()

        viewModel.mute(chatId, ChatType.GROUP, MuteOption.OneHour) { done++ }

        assertTrue(viewModel.isWorking.value)
        assertEquals(0, done)

        answer.complete(Result.success(Unit))

        assertFalse(viewModel.isWorking.value)
        assertEquals(1, done)
    }

    @Test
    fun `a second confirm while one is in flight sends nothing`() {
        val answer = CompletableDeferred<Result<Unit>>()
        coEvery { chatCoordinator.mute(any(), any()) } coAnswers { answer.await() }
        val viewModel = muteViewModel()

        viewModel.mute(chatId, ChatType.GROUP, MuteOption.OneHour) { done++ }
        viewModel.mute(chatId, ChatType.GROUP, MuteOption.Forever) { done++ }
        answer.complete(Result.success(Unit))

        coVerify(exactly = 1) { chatCoordinator.mute(any(), any()) }
        assertEquals(1, done)
    }

    @Test
    fun `a failed unmute raises the error tray before it calls back`() {
        coEvery { chatCoordinator.unmute(any()) } returns Result.failure(RuntimeException("io"))
        var errorsAtDone = -1

        muteViewModel().unmute(chatId, ChatType.GROUP) { errorsAtDone = BottomBarManager.messages.value.size }

        assertEquals(1, errorsAtDone)
    }

    @Test
    fun `a bulk mute calls back once, after every chat has answered`() {
        val first = CompletableDeferred<Result<Unit>>()
        val second = CompletableDeferred<Result<Unit>>()
        coEvery { chatCoordinator.mute(chatId, any()) } coAnswers { first.await() }
        coEvery { chatCoordinator.mute(otherId, any()) } coAnswers { second.await() }
        val viewModel = muteViewModel()

        viewModel.muteAll(listOf(chatId, otherId), listOf(ChatType.GROUP, ChatType.TIP_DM), MuteOption.OneWeek) { done++ }
        // Both go out at once, not one after the other.
        coVerify(exactly = 1) { chatCoordinator.mute(otherId, any()) }

        first.complete(Result.success(Unit))
        assertEquals(0, done)
        second.complete(Result.success(Unit))

        assertEquals(1, done)
        assertFalse(viewModel.isWorking.value)
    }

    @Test
    fun `a silence is in flight until it answers, then calls back once`() {
        val answer = CompletableDeferred<Result<Unit>>()
        coEvery { chatController.silenceUser(any(), any(), any()) } coAnswers { answer.await() }
        val viewModel = silenceViewModel()

        viewModel.silence(chatId, userId, "Ada", SilenceOption.OneHour) { done++ }
        viewModel.silence(chatId, userId, "Ada", SilenceOption.Forever) { done++ }

        assertTrue(viewModel.isWorking.value)
        answer.complete(Result.success(Unit))

        coVerify(exactly = 1) { chatController.silenceUser(any(), any(), any()) }
        assertFalse(viewModel.isWorking.value)
        assertEquals(1, done)
    }
}
