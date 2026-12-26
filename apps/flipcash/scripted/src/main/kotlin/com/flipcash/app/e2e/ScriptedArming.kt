package com.flipcash.app.e2e

import com.flipcash.app.e2e.payment.PaymentLedger
import com.flipcash.app.e2e.withdraw.SESSION_RESUME
import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.app.e2e.withdraw.bytes
import com.getcode.opencode.utils.network.defaultClientInterceptors
import com.getcode.utils.network.NetworkConnectivityListener
import io.grpc.ConnectivityState
import io.grpc.ManagedChannel
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Provider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The armed state of one process: which scenario it serves, the responder, the call log and the
 * in-process server. Pure of Android so unit tests construct it with a temp log file and an
 * asset reader backed by the checked-in files.
 *
 * Arming fails closed: an unknown scenario id, a scenario or allowlist that does not decode,
 * a second arm, or an arm after a real channel was built all throw [ScriptedViolation].
 */
class ScriptedArming internal constructor(
    private val readAsset: (String) -> String,
    private val logFile: File,
) {
    internal class Armed(
        val scenario: ScriptedScenario,
        val allowlisted: Set<String>,
        val log: ScriptedCallLog,
        val isRecording: Boolean,
        /** Set when this process continues a run after its one restart. */
        private val ticket: RestartTicket? = null,
    ) {
        private val linesWhenArmed = log.lines().size
        private var resolved: ScriptedResponder? = null
        val responder: ScriptedResponder get() = checkNotNull(resolved)

        fun resolve(features: Set<ScriptedFeature>): ScriptedResponder {
            if (resolved != null || !isUnserved()) throw ScriptedViolation("late feature registration")
            val responder = ScriptedResponder(scenario, allowlisted, isRecording, features)
            if (ticket != null) {
                responder.withState {
                    owner = ticket.snapshot.owner.bytes()
                    val ledger = withdrawal ?: throw ScriptedViolation("${scenario.id} is not a withdrawal")
                    ledger.resume(ticket.snapshot)
                }
                log.append(SESSION_RESUME, "ok")
            }
            return responder.also { resolved = it }
        }

        val isResumed get() = ticket != null

        fun canRearm() = ticket == null && resolved == null && isUnserved()

        private fun isUnserved() =
            if (ticket != null) log.lines().size == linesWhenArmed else log.lines().none { it != RECORD_MARKER_LINE }
    }

    @Volatile
    internal var armed: Armed? = null
        private set

    @Volatile
    private var realChannelBuilt: Boolean = false
        private set

    /** The app built a channel to the real backend. Arming after this would have missed its calls. */
    internal fun noteRealChannel() {
        realChannelBuilt = true
    }

    /**
     * Arms the scenario named by [spec], `<id>` or `<id>:record`.
     * A record run answers unlisted methods UNIMPLEMENTED and logs them `unscripted`.
     * With a [ticket] the run continues after its restart, on the log it already has.
     */
    @Synchronized
    internal fun arm(spec: String, ticket: RestartTicket? = null): Armed {
        if (realChannelBuilt) throw ScriptedViolation("armed after a real channel was built")
        if (armed != null) throw ScriptedViolation("already armed")
        val (id, record) = parseSpec(spec)
        if (ticket != null && (record || id != ticket.scenario)) throw ScriptedViolation("the restart ticket is for another run")
        val base = ScriptedScenario.BASE
        val scenario = try {
            ScriptedScenario.decode(
                readAsset("$ASSET_DIR/$base.json"),
                id,
                if (id == base) null else readAsset("$ASSET_DIR/$id.json"),
            )
        } catch (_: FileNotFoundException) {
            throw ScriptedViolation("missing scenario asset for $id")
        }
        val allowlisted = setOf(base, id).flatMap { name ->
            val text = try {
                readAsset("$ASSET_DIR/$name.allow.json")
            } catch (_: FileNotFoundException) {
                if (name == base) throw ScriptedViolation("missing base allowlist")
                return@flatMap emptyList()
            }
            val list = ScriptedAllowlist.decode(text)
            if (list.scenario != name) throw ScriptedViolation("wrong allowlist for $name")
            if (name == base && id == "request-pay" && GET_LIMITS in scenario.featureMethods) {
                list.unimplemented - GET_LIMITS
            } else list.unimplemented
        }.toSet()
        if (allowlisted.any { it in scenario.calls }) throw ScriptedViolation("allowlist repeats scripted methods")
        val log = ScriptedCallLog(logFile, keep = ticket != null)
        // A record run answers anything unlisted, so its log must never pass as a run of the
        // scenario: the checker rejects an `unscripted` outcome, even when every call was covered.
        if (record) log.append(RECORD_MARKER_METHOD, RECORD_MARKER_OUTCOME)
        val result = Armed(
            scenario = scenario,
            allowlisted = allowlisted,
            log = log,
            isRecording = record,
            ticket = ticket,
        )
        armed = result
        return result
    }

    /**
     * Switches scenario or mode before the first channel. Only the runner's
     * `e2e_scenario` argument asks for this.
     */
    @Synchronized
    internal fun rearm(spec: String): Armed {
        val current = armed ?: throw ScriptedViolation("not armed")
        if (!current.canRearm()) throw ScriptedViolation("re-armed after a call was served")
        armed = null
        return arm(spec)
    }

    companion object {
        private const val GET_LIMITS = "ocp.transaction.v1.Transaction/GetLimits"
        internal const val ASSET_DIR = "e2e"
        const val EXTRA_UI_TESTING = "ui_testing"
        const val EXTRA_SCENARIO = "e2e_scenario"

        /** First line of every record run's log; its outcome is one the checker never accepts. */
        internal const val RECORD_MARKER_METHOD = "scripted.session/Record"
        internal const val RECORD_MARKER_OUTCOME = "unscripted"
        internal const val RECORD_MARKER_LINE = "$RECORD_MARKER_METHOD $RECORD_MARKER_OUTCOME"

        internal fun parseSpec(spec: String): Pair<String, Boolean> {
            val parts = spec.split(':')
            val id = parts.first()
            val record = when (parts.drop(1)) {
                emptyList<String>() -> false
                listOf("record") -> true
                else -> throw ScriptedViolation("malformed scenario spec")
            }
            if (!ScriptedScenario.validId.matches(id)) throw ScriptedViolation("invalid scenario id")
            return id to record
        }
    }
}

/**
 * The one [ScriptedArming] a process holds, made on the first arm, and the server and channels
 * that serve it. A real channel built before the first arm is remembered and carried into it, so
 * arming afterwards fails closed like any late arm.
 */
internal class ScriptedProcessState {
    @Volatile
    var arming: ScriptedArming? = null
        private set

    @Volatile
    var server: ScriptedServer? = null
        private set

    @Volatile
    var manualLaunch = false
        private set

    private var realChannelBeforeSetup = false

    private val channels = CopyOnWriteArrayList<ManagedChannel>()
    private val changes = MutableStateFlow(0)

    /** Moves each time [isServingWithdrawal] may have changed. */
    val servingChanges: StateFlow<Int> = changes.asStateFlow()

    /**
     * Whether a strict, runner-armed withdrawal has a running server and an open channel to it.
     * Computed on every read and without a lock: the UI reads it on the main thread, and nothing
     * that stopped serving may still read as reachable.
     */
    val isServingWithdrawal: Boolean
        get() {
            val run = arming?.armed ?: return false
            return !run.isRecording &&
                !manualLaunch &&
                run.scenario.id in WITHDRAW_SCENARIOS &&
                server?.isRunning == true &&
                channels.any { !it.isShutdown }
        }

    /** Marks this process as armed by a manual launch request, not by the runner. */
    @Synchronized
    fun noteManualLaunch() {
        manualLaunch = true
        changes.update { it + 1 }
    }

    /**
     * [real] in an unarmed process, otherwise a [ScriptedNetworkObserver] around it. The app may
     * ask before it builds a channel, so the observer decides on each read whether one is serving.
     */
    fun networkObserver(real: NetworkConnectivityListener): NetworkConnectivityListener =
        if (arming?.armed == null) real else ScriptedNetworkObserver(real, this)

    /**
     * A channel to this run's server, which the first call starts, or null when unarmed. [stop]
     * ends the process when the server cannot start.
     */
    @Synchronized
    fun channel(features: Provider<Set<ScriptedFeature>>, stop: (String) -> Unit): ManagedChannel? {
        val armed = arming?.armed ?: return null
        val running = server ?: run {
            try {
                val responder = armed.resolve(features.get())
                if (manualLaunch) responder.withState {
                    (featureState as? PaymentLedger)?.let { it.releaseAfterMs = it.payingDwellMs }
                }
            } catch (_: Exception) {
                // Never return null here. That would select a real channel.
                stop("scripted feature registration failed")
                error("scripted process did not terminate")
            }
            ScriptedServer(
                armed,
                manualLaunch,
                onShutdown = { changes.update { it + 1 } },
                onViolation = stop,
            ).also { server = it }
        }
        return running.channelBuilder().intercept(defaultClientInterceptors()).build().also {
            channels += it
            watch(it)
        }
    }

    /** Reports each state change of [channel] until it is shut down. */
    private fun watch(channel: ManagedChannel) {
        val state = channel.getState(false)
        changes.update { it + 1 }
        if (state != ConnectivityState.SHUTDOWN) channel.notifyWhenStateChanged(state) { watch(channel) }
    }

    @Synchronized
    internal fun noteRealChannel() {
        val state = arming
        if (state != null) state.noteRealChannel() else realChannelBeforeSetup = true
    }

    /** Arms [spec], or switches an armed run to it, making the arming with [newArming] if needed. */
    @Synchronized
    fun arm(spec: String, newArming: () -> ScriptedArming): ScriptedArming.Armed {
        val state = arming ?: create(newArming)
        return (if (state.armed == null) state.arm(spec) else state.rearm(spec)).also { changes.update { it + 1 } }
    }

    /** Arms the run [ticket] continues. Only the first arm of a process can. */
    @Synchronized
    fun resume(ticket: RestartTicket, newArming: () -> ScriptedArming): ScriptedArming.Armed {
        if (arming != null) throw ScriptedViolation("resumed after arming")
        return create(newArming).arm(ticket.scenario, ticket)
    }

    private fun create(newArming: () -> ScriptedArming) = newArming().also {
        if (realChannelBeforeSetup) it.noteRealChannel()
        arming = it
    }
}
