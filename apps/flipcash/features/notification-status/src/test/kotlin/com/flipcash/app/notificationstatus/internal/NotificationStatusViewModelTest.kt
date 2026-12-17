package com.flipcash.app.notificationstatus.internal

import com.flipcash.app.auth.push.PushRegistrar
import com.flipcash.app.auth.push.PushRegistration
import com.flipcash.app.auth.push.PushRegistrationOutcome
import com.flipcash.app.auth.push.PushRegistrationResult
import com.flipcash.app.auth.push.PushRegistrationSource
import com.flipcash.app.auth.push.PushRegistrationStore
import com.flipcash.app.notifications.TestPushMark
import com.flipcash.app.push.PushTokenProvider
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.libs.coroutines.TestDispatcherProvider
import com.flipcash.services.controllers.PushController
import com.flipcash.services.models.SendTestPushError
import io.grpc.Status
import io.grpc.StatusException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import java.io.IOException
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationStatusViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    private val healthy = DeviceSnapshot(
        notificationsAllowed = true,
        channels = StatusChannel.entries.map { ChannelSetting(it, importance = 4) },
        ignoringBatteryOptimizations = true,
        backgroundRestricted = false,
        standbyBucket = "active",
        playServices = PlayServices.Available,
    )

    private val reader: DeviceSnapshotReader = mockk { every { read() } returns healthy }
    private val pushController: PushController = mockk {
        // A round trip, so the run can be seen in progress.
        coEvery { addToken(any()) } coAnswers {
            delay(1_000)
            Result.success(Unit)
        }
        coEvery { sendTestPush() } coAnswers {
            delay(500)
            Result.success(Unit)
        }
    }
    private val tokenProvider: PushTokenProvider = mockk(relaxed = true) {
        coEvery { getToken() } returns "token-abc123"
    }

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private val store = FakeStore()
    private val testPushMark = TestPushMark()

    private fun viewModel() = NotificationStatusViewModel(
        context = mockk(relaxed = true),
        reader = reader,
        registrar = PushRegistrar(pushController, tokenProvider, mockk(relaxed = true), store),
        pushController = pushController,
        testPushMark = testPushMark,
        dispatchers = TestDispatcherProvider(dispatcher),
    )

    @Test
    fun `check again resets every row to checking in place and calls AddToken again`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()
        val settled = viewModel.stateFlow.value.status
        assertEquals(Summary.Working, settled.summary)
        coVerify(exactly = 1) { pushController.addToken("token-abc123") }

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)

        val during = viewModel.stateFlow.value
        assertEquals(settled.rows.map { it.key }, during.status.rows.map { it.key })
        assertTrue(during.status.rows.all { it.status == CheckStatus.Checking })
        assertTrue(during.running)
        // Folded when the run started, so it stays folded rather than opening and closing again.
        assertTrue(during.folded)

        advanceUntilIdle()
        coVerify(exactly = 2) { pushController.addToken("token-abc123") }
        val after = viewModel.stateFlow.value
        assertEquals(Summary.Working, after.status.summary)
        assertFalse(after.running)
    }

    @Test
    fun `returning to the foreground re-reads the phone without registering again`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()
        assertTrue(viewModel.stateFlow.value.folded)
        coVerify(exactly = 1) { pushController.addToken(any()) }

        val folded = mutableListOf<Boolean>()
        val watch = launch { viewModel.stateFlow.collect { folded += it.folded } }
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.Refresh)
        advanceUntilIdle()
        watch.cancel()

        verify(exactly = 2) { reader.read() }
        coVerify(exactly = 1) { pushController.addToken(any()) }
        // Registration kept its result, so the page never unfolded.
        assertTrue(folded.all { it })
        assertFalse(viewModel.stateFlow.value.running)
    }

    @Test
    fun `check again while a run is in progress is ignored`() = runTest(dispatcher) {
        val viewModel = viewModel()
        // The open's registration is still on its way.
        assertTrue(viewModel.stateFlow.value.running)

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)
        advanceUntilIdle()

        coVerify(exactly = 1) { pushController.addToken(any()) }
    }

    @Test
    fun `the first run keeps the checks folded under the card, with no pass count`() = runTest(dispatcher) {
        val viewModel = viewModel()

        val state = viewModel.stateFlow.value
        // The phone's settings are read; registration is still on its way.
        assertTrue(state.running)
        assertTrue(state.awaitingFirstResult)
        assertTrue(state.folded)
        assertFalse(state.checksVisible)
        assertEquals(null, state.passedCount)
    }

    @Test
    fun `a first run that passes opens folded, so the rows below the card never move`() = runTest(dispatcher) {
        val seen = mutableListOf<NotificationStatusViewModel.State>()
        val viewModel = viewModel()
        val watch = launch { viewModel.stateFlow.collect { seen += it } }
        advanceUntilIdle()
        watch.cancel()

        assertTrue(seen.none { it.checksVisible })
        // The count appears only with the result.
        assertTrue(seen.filter { it.awaitingFirstResult }.all { it.passedCount == null })
        val settled = viewModel.stateFlow.value
        assertFalse(settled.awaitingFirstResult)
        assertTrue(settled.folded)
        assertEquals(settled.status.rows.size, settled.passedCount)
    }

    @Test
    fun `a problem shows the checks at once, before registration finishes`() = runTest(dispatcher) {
        every { reader.read() } returns healthy.copy(notificationsAllowed = false)

        val viewModel = viewModel()
        advanceTimeBy(100)

        val state = viewModel.stateFlow.value
        assertTrue(state.running)
        assertFalse(state.awaitingFirstResult)
        assertFalse(state.folded)
        assertTrue(state.checksVisible)
        assertEquals(null, state.passedCount)
        // The off-state fix is on its row.
        assertEquals(Fix.TurnOn, state.status.phoneRows.first { it is CheckRow.Permission }.fix)

        advanceUntilIdle()
        assertTrue(viewModel.stateFlow.value.checksVisible)
    }

    @Test
    fun `checks opened by a problem stay open when it is fixed before the first run ends`() = runTest(dispatcher) {
        every { reader.read() } returns healthy.copy(notificationsAllowed = false)
        val viewModel = viewModel()
        advanceTimeBy(100)
        assertTrue(viewModel.stateFlow.value.checksVisible)

        // Turned on in system settings; registration from the open is still out.
        every { reader.read() } returns healthy
        val visible = mutableListOf<Boolean>()
        val watch = launch { viewModel.stateFlow.collect { visible += it.checksVisible } }
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.Refresh)
        advanceTimeBy(100)
        val during = viewModel.stateFlow.value
        assertTrue(during.running)
        assertEquals(Summary.Checking, during.status.summary)
        assertEquals(null, during.passedCount)
        watch.cancel()
        assertTrue(visible.all { it })

        // The pass folds them as any later pass does, animated.
        advanceUntilIdle()
        assertTrue(viewModel.stateFlow.value.folded)
        assertFalse(viewModel.stateFlow.value.awaitingFirstResult)
    }

    @Test
    fun `check again on a passing page keeps the checks folded and the count shown`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)
        val during = viewModel.stateFlow.value
        assertTrue(during.running)
        assertFalse(during.awaitingFirstResult)
        assertFalse(during.checksVisible)
        assertEquals(during.status.rows.size, during.passedCount)

        advanceUntilIdle()
        assertFalse(viewModel.stateFlow.value.checksVisible)
    }

    @Test
    fun `the card opens the checks while the first run is out and keeps them open once it passes`() = runTest(dispatcher) {
        val viewModel = viewModel()

        // A stalled run can still be looked into.
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.ToggleExpanded)
        assertTrue(viewModel.stateFlow.value.awaitingFirstResult)
        assertTrue(viewModel.stateFlow.value.checksVisible)
        assertEquals(null, viewModel.stateFlow.value.passedCount)

        advanceUntilIdle()
        val settled = viewModel.stateFlow.value
        assertTrue(settled.folded)
        assertTrue(settled.checksVisible)

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.ToggleExpanded)
        assertFalse(viewModel.stateFlow.value.checksVisible)
    }

    // The first read of the phone's settings, held on a scheduler of its own until the test lets it
    // through. Registration and every other coroutine run on the shared test dispatcher.
    private val ioScheduler = TestCoroutineScheduler()

    private fun firstLoadViewModel() = NotificationStatusViewModel(
        context = mockk(relaxed = true),
        reader = reader,
        registrar = PushRegistrar(pushController, tokenProvider, mockk(relaxed = true), store),
        pushController = pushController,
        testPushMark = testPushMark,
        dispatchers = object : DispatcherProvider {
            override val Default: CoroutineDispatcher = dispatcher
            override val Main: CoroutineDispatcher = dispatcher
            override val IO: CoroutineDispatcher = StandardTestDispatcher(ioScheduler)
        },
    )

    /** The phone's settings come back. */
    private fun releaseDeviceRead() = ioScheduler.runCurrent()

    @Test
    fun `the page shows only the checking card until the phone's settings are read`() = runTest(dispatcher) {
        val viewModel = firstLoadViewModel()

        val state = viewModel.stateFlow.value
        assertEquals(null, state.device)
        assertEquals(Summary.Checking, state.summary)
        assertFalse(state.checksVisible)
        assertEquals(null, state.passedCount)
        assertFalse(state.sendTestEnabled)

        // A tap on the card before the read can't open the checks when they appear.
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.ToggleExpanded)
        assertFalse(viewModel.stateFlow.value.expanded)
        assertFalse(viewModel.stateFlow.value.checksVisible)
        assertFalse(state.foldable)
        assertFalse(state.revealed)
    }

    @Test
    fun `registration that finishes before the phone's settings are read changes nothing on the page`() = runTest(dispatcher) {
        coEvery { tokenProvider.getToken() } returns null
        val viewModel = firstLoadViewModel()
        advanceUntilIdle()

        val pending = viewModel.stateFlow.value
        assertEquals(RegistrationState.Finished(PushRegistrationOutcome.NoToken), pending.registration)
        assertEquals(null, pending.device)
        assertEquals(Summary.Checking, pending.summary)
        assertFalse(pending.checksVisible)
        assertEquals(null, pending.passedCount)
        assertFalse(pending.sendTestEnabled)
        assertFalse(pending.foldable)
        assertFalse(pending.revealed)
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.ToggleExpanded)
        assertFalse(viewModel.stateFlow.value.expanded)

        releaseDeviceRead()

        // The failed registration opens the checks with its fix, in place.
        val revealed = viewModel.stateFlow.value
        assertTrue(revealed.revealed)
        assertEquals(Summary.ThingsToFix(1), revealed.summary)
        assertTrue(revealed.checksVisible)
        assertFalse(revealed.registrationBelowActions)
        assertFalse(revealed.expanded)
        assertEquals(Fix.TryAgain, revealed.status.flipcashRows.single().fix)
        assertTrue(revealed.sendTestEnabled)
        assertEquals(null, revealed.status.testBlocked)
    }

    @Test
    fun `notifications off shows the fix and actions with the read, while registration is still out`() = runTest(dispatcher) {
        every { reader.read() } returns healthy.copy(notificationsAllowed = false)
        coEvery { pushController.addToken(any()) } coAnswers { awaitCancellation() }
        val viewModel = firstLoadViewModel()
        advanceTimeBy(100)
        // Nothing has been read, so nothing may say notifications are off yet.
        assertFalse(viewModel.stateFlow.value.revealed)

        releaseDeviceRead()

        val state = viewModel.stateFlow.value
        assertEquals(RegistrationState.Checking, state.registration)
        assertTrue(state.revealed)
        assertEquals(Summary.NotificationsOff, state.summary)
        assertTrue(state.checksVisible)
        assertEquals(Fix.TurnOn, state.status.phoneRows.first { it is CheckRow.Permission }.fix)
        // Send Test stays gated as shipped, and the footer says why.
        assertFalse(state.sendTestEnabled)
        assertEquals(TestBlocked.NotificationsOff, state.status.testBlocked)
    }

    @Test
    fun `notifications on shows the actions with the read, folded, while registration is still out`() = runTest(dispatcher) {
        val seen = mutableListOf<NotificationStatusViewModel.State>()
        val viewModel = firstLoadViewModel()
        val watch = launch { viewModel.stateFlow.collect { seen += it } }
        advanceTimeBy(100)
        assertFalse(viewModel.stateFlow.value.revealed)

        releaseDeviceRead()

        val state = viewModel.stateFlow.value
        assertEquals(RegistrationState.Checking, state.registration)
        assertTrue(state.revealed)
        assertEquals(Summary.Checking, state.summary)
        assertTrue(state.folded)
        assertTrue(state.foldable)
        assertFalse(state.checksVisible)
        assertEquals(null, state.passedCount)
        assertTrue(state.sendTestEnabled)
        assertEquals(null, state.status.testBlocked)

        // The card opens the checks once the read is in, and they stay open when registration passes.
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.ToggleExpanded)
        assertTrue(viewModel.stateFlow.value.checksVisible)
        advanceUntilIdle()
        watch.cancel()
        val settled = viewModel.stateFlow.value
        assertEquals(Summary.Working, settled.summary)
        assertTrue(settled.folded)
        assertTrue(settled.checksVisible)

        // Once revealed, the actions never go away again, and the checks never show unasked.
        val afterReveal = seen.dropWhile { !it.revealed }
        assertTrue(afterReveal.isNotEmpty())
        assertTrue(afterReveal.all { it.revealed })
        assertTrue(afterReveal.takeWhile { !it.expanded }.none { it.checksVisible })
        // Nothing showed while the read was out, though the card said Checking throughout.
        val before = seen.takeWhile { !it.revealed }
        assertTrue(before.isNotEmpty())
        assertTrue(before.none { it.checksVisible || it.foldable || it.sendTestEnabled })
        assertTrue(before.all { it.summary == Summary.Checking })
    }

    @Test
    fun `a slow failure updates the summary without opening the phone checks`() = runTest(dispatcher) {
        coEvery { pushController.addToken(any()) } coAnswers {
            delay(5_000)
            Result.failure(StatusException(Status.INTERNAL))
        }
        val viewModel = firstLoadViewModel()
        releaseDeviceRead()
        assertTrue(viewModel.stateFlow.value.revealed)
        assertFalse(viewModel.stateFlow.value.checksVisible)

        advanceUntilIdle()

        val settled = viewModel.stateFlow.value
        assertTrue(settled.revealed)
        assertFalse(settled.checksVisible)
        assertTrue(settled.registrationBelowActions)
        assertTrue(settled.foldable)
        assertEquals(null, settled.passedCount)
        assertEquals(Summary.ThingsToFix(1), settled.summary)
        assertEquals(Fix.TryAgain, settled.status.flipcashRows.single().fix)
        assertTrue(settled.sendTestEnabled)
    }

    @Test
    fun `late retries stay below until recovery and a later failure returns there`() = runTest(dispatcher) {
        var succeed = false
        coEvery { pushController.addToken(any()) } coAnswers {
            delay(1_000)
            if (succeed) Result.success(Unit) else Result.failure(StatusException(Status.INTERNAL))
        }
        val viewModel = viewModel()
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.ToggleExpanded)
        advanceUntilIdle()

        fun assertLateFailure() {
            val state = viewModel.stateFlow.value
            assertTrue(state.registrationBelowActions)
            assertTrue(state.foldable && state.expanded && state.checksVisible)
            assertEquals(Fix.TryAgain, state.status.flipcashRows.single().fix)
            assertEquals(null, state.passedCount)
        }
        assertLateFailure()
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.TryAgain)
        assertLateFailure()
        assertTrue(viewModel.stateFlow.value.running)
        advanceUntilIdle()
        assertLateFailure()
        coVerify(exactly = 2) { pushController.addToken(any()) }

        succeed = true
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)
        assertLateFailure()
        advanceUntilIdle()
        val recovered = viewModel.stateFlow.value
        assertFalse(recovered.registrationBelowActions)
        assertEquals(null, recovered.status.flipcashRows.single().fix)
        assertEquals(recovered.status.rows.size, recovered.passedCount)
        coVerify(exactly = 3) { pushController.addToken(any()) }

        succeed = false
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)
        advanceUntilIdle()
        assertLateFailure()
        coVerify(exactly = 4) { pushController.addToken(any()) }
    }

    // Test case 11b, end to end: the saved ok softens a real timeout.
    @Test
    fun `a timeout after a saved ok is a warning that says when it was last confirmed`() = runTest(dispatcher) {
        val confirmedAt = Instant.fromEpochSeconds(1_761_600_000)
        store.saved = PushRegistration(confirmedAt, PushRegistrationResult.Ok, PushRegistrationSource.Login, lastOkAt = confirmedAt)
        coEvery { pushController.addToken(any()) } coAnswers { awaitCancellation() }

        val viewModel = viewModel()
        advanceTimeBy(9_999)
        assertEquals(RegistrationState.Checking, viewModel.stateFlow.value.registration)
        advanceUntilIdle()

        val state = viewModel.stateFlow.value
        val row = state.status.flipcashRows.single()
        assertEquals(CheckStatus.Warning, row.status)
        assertEquals(RegistrationState.Finished(PushRegistrationOutcome.Transport, confirmedAt), state.registration)
        // The report names the token this attempt sent, and the saved ok time survives the failure.
        assertEquals("abc123", state.tokenSuffix)
        assertEquals(PushRegistrationResult.Transport, store.saved?.result)
        assertEquals(confirmedAt, store.saved?.lastOkAt)
    }

    @Test
    fun `a timeout with no saved ok fails`() = runTest(dispatcher) {
        // A record exists, but it never said ok.
        store.saved = PushRegistration(Instant.fromEpochSeconds(1), PushRegistrationResult.Transport, PushRegistrationSource.Login)
        coEvery { pushController.addToken(any()) } coAnswers { awaitCancellation() }

        val viewModel = viewModel()
        advanceUntilIdle()

        assertEquals(CheckStatus.Fail, viewModel.stateFlow.value.status.flipcashRows.single().status)
    }

    @Test
    fun `checked just now shows once the first run finishes and stays through check again`() = runTest(dispatcher) {
        val viewModel = viewModel()
        assertFalse(viewModel.stateFlow.value.checked)

        advanceUntilIdle()
        assertTrue(viewModel.stateFlow.value.checked)

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)
        assertTrue(viewModel.stateFlow.value.running)
        assertTrue(viewModel.stateFlow.value.checked)
    }

    @Test
    fun `check again keeps the last summary until the run finishes, then shows the new one`() = runTest(dispatcher) {
        val viewModel = viewModel()
        // The first run has nothing earlier to show.
        assertEquals(Summary.Checking, viewModel.stateFlow.value.summary)
        advanceUntilIdle()
        assertEquals(Summary.Working, viewModel.stateFlow.value.summary)

        // Battery optimization came back on; the re-run finds it.
        every { reader.read() } returns healthy.copy(ignoringBatteryOptimizations = false)
        val summaries = mutableListOf<Summary>()
        val watch = launch { viewModel.stateFlow.collect { summaries += it.summary } }
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)
        assertTrue(viewModel.stateFlow.value.running)
        assertEquals(Summary.Working, viewModel.stateFlow.value.summary)
        advanceUntilIdle()
        watch.cancel()

        // Never Checking in between.
        assertEquals(listOf(Summary.Working, Summary.ThingsToCheck(1)), summaries.distinct())
    }

    @Test
    fun `try again keeps the last summary until the run finishes, then shows the new one`() = runTest(dispatcher) {
        coEvery { tokenProvider.getToken() } returns null
        val viewModel = viewModel()
        advanceUntilIdle()
        val failed = viewModel.stateFlow.value.summary
        assertTrue(failed is Summary.ThingsToFix)

        coEvery { tokenProvider.getToken() } returns "token-abc123"
        val summaries = mutableListOf<Summary>()
        val watch = launch { viewModel.stateFlow.collect { summaries += it.summary } }
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.TryAgain)
        assertTrue(viewModel.stateFlow.value.running)
        advanceUntilIdle()
        watch.cancel()

        assertEquals(listOf(failed, Summary.Working), summaries.distinct())
    }

    @Test
    fun `granting the permission keeps the last summary until the run finishes, then shows the new one`() = runTest(dispatcher) {
        // Registration failed too, so the phone read landing before the new registration
        // would show "1 thing to fix" in between.
        every { reader.read() } returns healthy.copy(notificationsAllowed = false)
        coEvery { tokenProvider.getToken() } returns null
        val viewModel = viewModel()
        advanceUntilIdle()
        assertEquals(Summary.NotificationsOff, viewModel.stateFlow.value.summary)

        every { reader.read() } returns healthy
        coEvery { tokenProvider.getToken() } returns "token-abc123"
        val summaries = mutableListOf<Summary>()
        val watch = launch { viewModel.stateFlow.collect { summaries += it.summary } }
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.PermissionGranted)
        assertTrue(viewModel.stateFlow.value.running)
        assertEquals(Summary.NotificationsOff, viewModel.stateFlow.value.summary)
        advanceUntilIdle()
        watch.cancel()

        assertEquals(listOf(Summary.NotificationsOff, Summary.Working), summaries.distinct())
    }

    @Test
    fun `granting the permission runs every check, registration included`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()
        coVerify(exactly = 1) { pushController.addToken(any()) }

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.PermissionGranted)
        advanceUntilIdle()

        verify(exactly = 2) { reader.read() }
        coVerify(exactly = 2) { pushController.addToken(any()) }
    }

    @Test
    fun `check again keeps try again on the registration row, disabled while it runs`() = runTest(dispatcher) {
        // Slow enough that the re-run is still going when the row is read.
        coEvery { tokenProvider.getToken() } coAnswers { delay(1_000); null }
        val viewModel = viewModel()
        advanceUntilIdle()
        assertEquals(Fix.TryAgain, viewModel.stateFlow.value.status.flipcashRows.single().fix)

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.CheckAgain)
        val row = viewModel.stateFlow.value.status.flipcashRows.single()
        assertEquals(CheckStatus.Checking, row.status)
        assertEquals(Fix.TryAgain, row.fix)
    }

    @Test
    fun `no token clears the suffix from an earlier attempt`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()
        assertEquals("abc123", viewModel.stateFlow.value.tokenSuffix)

        coEvery { tokenProvider.getToken() } returns null
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.TryAgain)
        advanceUntilIdle()

        assertEquals(null, viewModel.stateFlow.value.tokenSuffix)
    }

    private fun TestScope.sendTest(viewModel: NotificationStatusViewModel): List<TestResult> {
        val results = mutableListOf<TestResult>()
        backgroundScope.launch {
            viewModel.eventFlow
                .filterIsInstance<NotificationStatusViewModel.Event.TestFinished>()
                .collect { results += it.result }
        }
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.SendTest)
        return results
    }

    @Test
    fun `send test is loading while SendTestPush runs, then reads send again`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()

        val results = sendTest(viewModel)
        assertTrue(viewModel.stateFlow.value.sendingTest)
        assertFalse(viewModel.stateFlow.value.testSent)

        advanceUntilIdle()
        assertEquals(listOf(TestResult.Sent), results)
        assertFalse(viewModel.stateFlow.value.sendingTest)
        assertTrue(viewModel.stateFlow.value.testSent)
        coVerify(exactly = 1) { pushController.sendTestPush() }
    }

    @Test
    fun `send test marks a test in flight before SendTestPush returns, and leaves it for the push`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()

        sendTest(viewModel)
        // The push can arrive before the response.
        assertTrue(testPushMark.isMarked)

        advanceUntilIdle()
        assertTrue(testPushMark.isMarked)
    }

    @Test
    fun `a failed send clears the test mark`() = runTest(dispatcher) {
        coEvery { pushController.sendTestPush() } returns Result.failure(SendTestPushError.Other())
        val viewModel = viewModel()
        advanceUntilIdle()

        sendTest(viewModel)
        advanceUntilIdle()

        assertFalse(testPushMark.isMarked)
    }

    @Test
    fun `send test while one is in flight is ignored`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()

        sendTest(viewModel)
        viewModel.dispatchEvent(NotificationStatusViewModel.Event.SendTest)
        advanceUntilIdle()

        coVerify(exactly = 1) { pushController.sendTestPush() }
    }

    @Test
    fun `a transport failure says it couldn't reach Flipcash`() = runTest(dispatcher) {
        coEvery { pushController.sendTestPush() } returns Result.failure(
            SendTestPushError.Other(cause = IOException("offline")),
        )
        val viewModel = viewModel()
        advanceUntilIdle()

        val results = sendTest(viewModel)
        advanceUntilIdle()

        assertEquals(listOf(TestResult.Unreachable), results)
        assertFalse(viewModel.stateFlow.value.testSent)
        assertFalse(viewModel.stateFlow.value.sendingTest)
    }

    @Test
    fun `a cancelled call says it couldn't reach Flipcash`() = runTest(dispatcher) {
        coEvery { pushController.sendTestPush() } returns Result.failure(
            SendTestPushError.Other(cause = StatusException(Status.CANCELLED)),
        )
        val viewModel = viewModel()
        advanceUntilIdle()

        val results = sendTest(viewModel)
        advanceUntilIdle()

        assertEquals(listOf(TestResult.Unreachable), results)
        assertFalse(viewModel.stateFlow.value.testSent)
    }

    @Test
    fun `cancelling the send itself shows no result`() = runTest(dispatcher) {
        // Leaving the page cancels the coroutine; that is not a failed send and gets no toast.
        coEvery { pushController.sendTestPush() } throws CancellationException("left the page")
        val viewModel = viewModel()
        advanceUntilIdle()

        val results = sendTest(viewModel)
        advanceUntilIdle()

        assertEquals(emptyList(), results)
    }

    @Test
    fun `a failed send after one that worked still reads send again`() = runTest(dispatcher) {
        coEvery { pushController.sendTestPush() } returns Result.success(Unit) andThen
            Result.failure(SendTestPushError.Other())
        val viewModel = viewModel()
        advanceUntilIdle()

        val results = sendTest(viewModel)
        advanceUntilIdle()
        assertTrue(viewModel.stateFlow.value.testSent)

        viewModel.dispatchEvent(NotificationStatusViewModel.Event.SendTest)
        advanceUntilIdle()

        assertEquals(listOf(TestResult.Sent, TestResult.Failed), results)
        assertTrue(viewModel.stateFlow.value.testSent)
        assertFalse(viewModel.stateFlow.value.sendingTest)
    }

    @Test
    fun `no answer within 10 seconds says it couldn't reach Flipcash`() = runTest(dispatcher) {
        coEvery { pushController.sendTestPush() } coAnswers { awaitCancellation() }
        val viewModel = viewModel()
        advanceUntilIdle()

        val results = sendTest(viewModel)
        advanceTimeBy(9_999)
        assertTrue(viewModel.stateFlow.value.sendingTest)
        advanceUntilIdle()

        assertEquals(listOf(TestResult.Unreachable), results)
        assertFalse(viewModel.stateFlow.value.testSent)
    }

    @Test
    fun `any other failure says it couldn't send a test`() = runTest(dispatcher) {
        coEvery { pushController.sendTestPush() } returns Result.failure(SendTestPushError.Other())
        val viewModel = viewModel()
        advanceUntilIdle()

        val results = sendTest(viewModel)
        advanceUntilIdle()

        assertEquals(listOf(TestResult.Failed), results)
        assertFalse(viewModel.stateFlow.value.testSent)
    }

    @Test
    fun `permission gone since the page opened sends nothing and shows notifications off`() = runTest(dispatcher) {
        val viewModel = viewModel()
        advanceUntilIdle()

        every { reader.read() } returns healthy.copy(notificationsAllowed = false)
        val results = sendTest(viewModel)
        advanceUntilIdle()

        coVerify(exactly = 0) { pushController.sendTestPush() }
        assertEquals(emptyList(), results)
        assertEquals(Summary.NotificationsOff, viewModel.stateFlow.value.status.summary)
    }

    private class FakeStore : PushRegistrationStore {
        var saved: PushRegistration? = null
        override suspend fun read() = saved
        override suspend fun save(registration: PushRegistration) { saved = registration }
        override suspend fun clear() { saved = null }
    }
}
