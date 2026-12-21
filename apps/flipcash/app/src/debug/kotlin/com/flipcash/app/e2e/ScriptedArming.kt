package com.flipcash.app.e2e

import java.io.File

/**
 * The armed state of one process: which scenario it serves, the responder, the call log and the
 * in-process server. Pure of Android so unit tests construct it with a temp log file and an
 * asset reader backed by the checked-in files.
 *
 * Arming fails closed: an unknown scenario id, a scenario or allowlist that does not decode,
 * a second arm, or an arm after a real channel was built all throw [ScriptedViolation].
 */
class ScriptedArming(
    private val readAsset: (String) -> String,
    private val logFile: File,
) {
    class Armed(
        val scenario: ScriptedScenario,
        val responder: ScriptedResponder,
        val log: ScriptedCallLog,
        val isRecording: Boolean,
    )

    @Volatile
    var armed: Armed? = null
        private set

    @Volatile
    var realChannelBuilt: Boolean = false
        private set

    /** The app built a channel to the real backend. Arming after this would have missed its calls. */
    fun noteRealChannel() {
        realChannelBuilt = true
    }

    /**
     * Arms the scenario named by [spec], `<id>` or `<id>:record`.
     * A record run answers unlisted methods UNIMPLEMENTED and logs them `unscripted`.
     */
    @Synchronized
    fun arm(spec: String): Armed {
        if (realChannelBuilt) throw ScriptedViolation("armed after a real channel was built")
        if (armed != null) throw ScriptedViolation("already armed")
        val (id, record) = parseSpec(spec)
        val scenario = ScriptedScenario.decode(readAsset("$ASSET_DIR/$id.json"))
        if (scenario.id != id) throw ScriptedViolation("scenario file for $id names ${scenario.id}")
        val allowlist = ScriptedAllowlist.decode(readAsset("$ASSET_DIR/$id.allow.json"))
        val log = ScriptedCallLog(logFile)
        // A record run answers anything unlisted, so its log must never pass as a run of the
        // scenario: the checker rejects an `unscripted` outcome, even when every call was covered.
        if (record) log.append(RECORD_MARKER_METHOD, RECORD_MARKER_OUTCOME)
        val result = Armed(
            scenario = scenario,
            responder = ScriptedResponder(scenario, allowlist, isRecording = record),
            log = log,
            isRecording = record,
        )
        armed = result
        return result
    }

    /**
     * Switches an armed run to a record run before any call was served. Only the runner's
     * `e2e_scenario` argument asks for this.
     */
    @Synchronized
    fun rearm(spec: String): Armed {
        val current = armed ?: throw ScriptedViolation("not armed")
        if (current.log.lines().any { it != RECORD_MARKER_LINE }) throw ScriptedViolation("re-armed after a call was served")
        armed = null
        return arm(spec)
    }

    companion object {
        const val ASSET_DIR = "e2e"
        const val EXTRA_UI_TESTING = "ui_testing"
        const val EXTRA_SCENARIO = "e2e_scenario"

        /** First line of every record run's log; its outcome is one the checker never accepts. */
        const val RECORD_MARKER_METHOD = "scripted.session/Record"
        const val RECORD_MARKER_OUTCOME = "unscripted"
        const val RECORD_MARKER_LINE = "$RECORD_MARKER_METHOD $RECORD_MARKER_OUTCOME"

        /** The scenarios this app ships. */
        val knownScenarios = setOf("chat-send-retry")

        fun parseSpec(spec: String): Pair<String, Boolean> {
            val parts = spec.split(':')
            val id = parts.first()
            val record = when (parts.drop(1)) {
                emptyList<String>() -> false
                listOf("record") -> true
                else -> throw ScriptedViolation("e2e scenario '$spec' is malformed")
            }
            if (id !in knownScenarios) throw ScriptedViolation("e2e scenario '$id' is not known")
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
    fun noteRealChannel() {
        val state = arming
        if (state != null) state.noteRealChannel() else realChannelBeforeSetup = true
    }

    /** Arms [spec], or switches an armed run to it, making the arming with [newArming] if needed. */
    @Synchronized
    fun arm(spec: String, newArming: () -> ScriptedArming): ScriptedArming.Armed {
        val state = arming ?: newArming().also {
            if (realChannelBeforeSetup) it.noteRealChannel()
            arming = it
        }
        return if (state.armed == null) state.arm(spec) else state.rearm(spec)
    }
}
