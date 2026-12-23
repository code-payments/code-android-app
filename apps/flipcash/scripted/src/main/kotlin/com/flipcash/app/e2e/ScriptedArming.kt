package com.flipcash.app.e2e

import com.flipcash.app.e2e.withdraw.SESSION_RESUME
import com.flipcash.app.e2e.withdraw.bytes
import java.io.File
import java.io.FileNotFoundException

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
 * The one [ScriptedArming] a process holds, made on the first arm. A real channel built before
 * that is remembered and carried into it, so arming afterwards fails closed like any late arm.
 */
internal class ScriptedProcessState {
    var arming: ScriptedArming? = null
        private set

    private var realChannelBeforeSetup = false

    @Synchronized
    internal fun noteRealChannel() {
        val state = arming
        if (state != null) state.noteRealChannel() else realChannelBeforeSetup = true
    }

    /** Arms [spec], or switches an armed run to it, making the arming with [newArming] if needed. */
    @Synchronized
    fun arm(spec: String, newArming: () -> ScriptedArming): ScriptedArming.Armed {
        val state = arming ?: create(newArming)
        return if (state.armed == null) state.arm(spec) else state.rearm(spec)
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
