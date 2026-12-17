package com.flipcash.app.notificationstatus.internal

import android.content.Context
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.viewModelScope
import com.flipcash.app.auth.push.PushRegistrar
import com.flipcash.app.auth.push.PushRegistration
import com.flipcash.app.auth.push.PushRegistrationAttempt
import com.flipcash.app.auth.push.PushRegistrationOutcome
import com.flipcash.app.auth.push.PushRegistrationSource
import com.flipcash.app.notifications.TestPushMark
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.controllers.PushController
import com.flipcash.services.models.SendTestPushError
import com.getcode.view.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaInstant

@HiltViewModel
internal class NotificationStatusViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val reader: DeviceSnapshotReader,
    private val registrar: PushRegistrar,
    private val pushController: PushController,
    private val testPushMark: TestPushMark,
    private val dispatchers: DispatcherProvider,
) : BaseViewModel<NotificationStatusViewModel.State, NotificationStatusViewModel.Event>(
    initialState = State(),
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
) {

    data class State(
        val device: DeviceSnapshot? = null,
        val registration: RegistrationState = RegistrationState.Checking,
        /** The page's last finished registration; its fix stays on the row while the next one runs. */
        val lastFinished: RegistrationState.Finished? = null,
        val lastRegistration: PushRegistration? = null,
        val tokenSuffix: String? = null,
        val expanded: Boolean = false,
        /** The server accepted a test push from this page. */
        val testSent: Boolean = false,
        /** `SendTestPush` is in flight. */
        val sendingTest: Boolean = false,
        /** "Check again" is waiting on the phone's settings; the last read shows as Checking. */
        val rechecking: Boolean = false,
        /** Keep the previous disclosure while the phone settings are being read again. */
        val foldedAtRecheck: Boolean = false,
        /** The first run has finished, so the summary can say when it last checked. */
        val checked: Boolean = false,
        /** The summary when the last run finished; the card keeps it while the next one runs. */
        val settledSummary: Summary? = null,
        /** The first run has found a result or a problem; once set, it stays. */
        val firstResultIn: Boolean = false,
        /** Registration was still pending when the actions appeared. Keep its retry in the same slot. */
        val registrationBelowActions: Boolean = false,
    ) {
        val status: NotificationStatus
            get() = evaluateNotificationStatus(device, registration, rechecking, lastFinished)

        /** Any check still running; "Check again" is disabled until it ends. */
        val running: Boolean
            get() = device == null || rechecking || registration == RegistrationState.Checking

        /**
         * The first run has found nothing yet: no result and no problem. The checks stay folded under
         * the card so the rows below it don't move when the result lands; a problem ends it at once,
         * and a problem fixed before the run ends doesn't bring it back.
         */
        val awaitingFirstResult: Boolean
            get() = !firstResultIn && !checked && status.summary == Summary.Checking

        /**
         * The first read of the phone's settings is in. Until then the page shows only the Checking
         * card: no checks, fixes, actions or footer, even if registration has already finished, so
         * nothing is drawn where the fixes will land and nothing claims notifications are off. The
         * read is local and fast; the server is not waited on.
         */
        val revealed: Boolean get() = device != null

        /** The checks sit folded under the card, which opens them. */
        val folded: Boolean
            get() = !revealed || status.allPassing || (rechecking && foldedAtRecheck) || awaitingFirstResult ||
                (registrationBelowActions && checked && status.phoneRows.all { it.status == CheckStatus.Pass })

        /** The card opens and closes the checks; not before they can be shown. */
        val foldable: Boolean get() = revealed && folded

        val checksVisible: Boolean get() = revealed && (!folded || expanded)

        /** Send Test can be tapped: the test is allowed and none is in flight. */
        val sendTestEnabled: Boolean get() = revealed && status.canSendTest && !sendingTest

        /** The card's "N checks passed": only once a run has passed, never while the first one runs. */
        val passedCount: Int?
            get() = if (revealed && folded && summary == Summary.Working) status.rows.size else null

        /**
         * "Checking…" until the phone's settings are read and the first run finishes; after that,
         * the last finished summary.
         */
        val summary: Summary
            get() = if (!revealed) Summary.Checking else settledSummary?.takeIf { running } ?: status.summary
    }

    sealed interface Event {
        /** Re-read the phone's settings: on open and on every return to the foreground. */
        data object Refresh : Event
        data class DeviceRead(val device: DeviceSnapshot) : Event
        data object RegistrationStarted : Event
        data class RegistrationFinished(val attempt: PushRegistrationAttempt, val saved: PushRegistration?) : Event
        data object TryAgain : Event
        /** The in-app "Turn On" got the permission: re-read the phone and register again. */
        data object PermissionGranted : Event
        /** Re-run every check, Registration included: the top bar's "Check again". */
        data object CheckAgain : Event
        data object RecheckStarted : Event
        data object ToggleExpanded : Event
        data object SendTest : Event
        data object TestStarted : Event
        data class TestFinished(val result: TestResult) : Event
        data object ShareReportRequested : Event
        data class ShareReport(val text: String) : Event
    }

    private var registration: Job? = null
    private var test: Job? = null

    init {
        eventFlow
            .filterIsInstance<Event.Refresh>()
            .onEach { dispatchEvent(Event.DeviceRead(withContext(dispatchers.IO) { reader.read() })) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.TryAgain>()
            .onEach { register() }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.PermissionGranted>()
            .onEach {
                dispatchEvent(Event.Refresh)
                register()
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.CheckAgain>()
            .onEach {
                if (stateFlow.value.running) return@onEach
                dispatchEvent(Event.RecheckStarted)
                register()
                // The settings read is instant; hold Checking long enough to see that it ran.
                val device = withContext(dispatchers.IO) { reader.read() }
                delay(MinimumRecheck)
                dispatchEvent(Event.DeviceRead(device))
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.SendTest>()
            .onEach { sendTest() }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.ShareReportRequested>()
            .onEach { dispatchEvent(Event.ShareReport(report())) }
            .launchIn(viewModelScope)

        dispatchEvent(Event.Refresh)
        register()
    }

    private fun register() {
        if (registration?.isActive == true) return
        val state = stateFlow.value
        // A rejected token won't be accepted again; replace it first.
        val resetToken = (state.registration as? RegistrationState.Finished)?.outcome ==
            PushRegistrationOutcome.InvalidPushToken
        registration = viewModelScope.launch {
            dispatchEvent(Event.RegistrationStarted)
            // If the page closes mid-run this is cancelled before anything is saved.
            val attempt = registrar.register(
                source = PushRegistrationSource.StatusPage,
                resetToken = resetToken,
            )
            dispatchEvent(Event.RegistrationFinished(attempt, registrar.lastSaved()))
        }
    }

    private fun sendTest() {
        if (test?.isActive == true) return
        test = viewModelScope.launch {
            // Permission may have gone while the page was open; re-check before sending.
            val device = withContext(dispatchers.IO) { reader.read() }
            dispatchEvent(Event.DeviceRead(device))
            if (!device.notificationsAllowed) return@launch
            dispatchEvent(Event.TestStarted)
            // Before the call: the push can arrive before the response.
            testPushMark.mark()
            val result = withTimeoutOrNull(TestTimeout) { pushController.sendTestPush() }
            // A send the server refused brings no push. A timeout may still bring one, so its mark
            // is left to lapse.
            if (result?.isFailure == true) testPushMark.clear()
            dispatchEvent(Event.TestFinished(testResult(result)))
        }
    }

    private suspend fun report(): String {
        val state = stateFlow.value
        val device = state.device ?: withContext(dispatchers.IO) { reader.read() }
        val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val zone = ZoneId.systemDefault()
        fun format(time: ZonedDateTime) =
            "${time.format(ReportTimeFormat)} (UTC${utcOffset(time)})"
        val header = ReportHeader(
            generatedAt = format(ZonedDateTime.now(zone)),
            appVersion = "${packageInfo.versionName} (${PackageInfoCompat.getLongVersionCode(packageInfo)})",
            osVersion = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
        )
        return buildNotificationReport(
            header = header,
            device = device,
            registration = state.registration,
            lastRecord = state.lastRegistration,
            tokenSuffix = state.tokenSuffix,
            formatTime = { format(ZonedDateTime.ofInstant(it.toJavaInstant(), zone)) },
        )
    }

    internal companion object {
        val MinimumRecheck = 600.milliseconds
        val TestTimeout = 10.seconds

        /** @param result null when [TestTimeout] fired first. */
        private fun testResult(result: Result<Unit>?): TestResult {
            val error = result?.exceptionOrNull()
            return when {
                result == null -> TestResult.Unreachable
                error == null -> TestResult.Sent
                error is SendTestPushError.Other && error.isTransportFailure -> TestResult.Unreachable
                else -> TestResult.Failed
            }
        }

        private val ReportTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        // "-4", "+5:30", "+0"
        private fun utcOffset(time: ZonedDateTime): String {
            val seconds = time.offset.totalSeconds
            val sign = if (seconds < 0) "-" else "+"
            val hours = Math.abs(seconds) / 3600
            val minutes = Math.abs(seconds) % 3600 / 60
            return if (minutes == 0) "$sign$hours" else "$sign$hours:%02d".format(minutes)
        }

        private val updateStateForEvent: (Event) -> (State.() -> State) = { event ->
            val update: State.() -> State = when (event) {
                is Event.DeviceRead -> { {
                    copy(
                        device = event.device,
                        rechecking = false,
                        registrationBelowActions = registrationBelowActions ||
                            (!revealed && registration == RegistrationState.Checking),
                    )
                } }
                is Event.RecheckStarted -> { {
                    copy(rechecking = true, foldedAtRecheck = folded)
                } }
                is Event.RegistrationStarted -> { {
                    copy(
                        registration = RegistrationState.Checking,
                        registrationBelowActions = registrationBelowActions ||
                            lastFinished?.outcome == PushRegistrationOutcome.Ok,
                    )
                } }
                is Event.RegistrationFinished -> { {
                    val attempt = event.attempt
                    // The record from before the attempt, not the one it just wrote.
                    val finished = RegistrationState.Finished(attempt.outcome, attempt.previous?.lastOkAt)
                    copy(
                        registration = finished,
                        registrationBelowActions = registrationBelowActions && attempt.outcome != PushRegistrationOutcome.Ok,
                        lastFinished = finished,
                        lastRegistration = event.saved,
                        // The token this attempt sent; none when it couldn't fetch one.
                        tokenSuffix = attempt.tokenSuffix,
                    )
                } }
                // Nothing to open until the phone's settings are read.
                is Event.ToggleExpanded -> { { if (revealed) copy(expanded = !expanded) else this } }
                is Event.TestStarted -> { { copy(sendingTest = true) } }
                is Event.TestFinished -> { {
                    copy(sendingTest = false, testSent = testSent || event.result == TestResult.Sent)
                } }
                is Event.Refresh,
                is Event.TryAgain,
                is Event.PermissionGranted,
                is Event.CheckAgain,
                is Event.SendTest,
                is Event.ShareReportRequested,
                is Event.ShareReport -> { { this } }
            }
            // "Checked just now" shows once the first run ends and stays through later runs.
            {
                update()
                    .let { if (it.running) it else it.copy(checked = true, settledSummary = it.status.summary) }
                    .let { if (it.firstResultIn || !it.awaitingFirstResult) it.copy(firstResultIn = true) else it }
            }
        }
    }
}

enum class TestResult { Sent, Unreachable, Failed }
