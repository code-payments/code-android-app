package com.flipcash.app.e2e

import java.io.File

/**
 * The scripted run's call log: one `<service>/<method> <outcome>` line per call, which
 * `test-vectors/scenarios/check_call_log.py` judges. The file is truncated when a run is armed, unless
 * [keep] says the run continues one that a restart interrupted.
 * Lines carry method names and outcomes only, never request contents.
 */
internal class ScriptedCallLog(val file: File, keep: Boolean = false) {
    private val lock = Any()

    init {
        file.parentFile?.mkdirs()
        if (!keep) file.writeText("")
    }

    fun append(method: String, outcome: String) {
        synchronized(lock) { file.appendText("$method $outcome\n") }
    }

    fun lines(): List<String> = synchronized(lock) { file.readLines() }

    /**
     * Every line for a `StatefulSwap` or a `SubmitIntent`, whatever its outcome: the wire method and
     * each alias a scenario logs it under, so a call the scenario never scripted counts as well.
     */
    fun moneyCalls(): List<String> = lines().filter { line -> MONEY_METHODS.any(line::startsWith) }

    /** Copies the log into [dir] as `scripted-calls.log`, for the test harness to collect. */
    fun export(dir: File) {
        synchronized(lock) {
            dir.mkdirs()
            file.copyTo(File(dir, EXPORT_NAME), overwrite = true)
        }
    }

    companion object {
        const val EXPORT_NAME = "scripted-calls.log"
        private val MONEY_METHODS = listOf(
            "ocp.transaction.v1.Transaction/StatefulSwap",
            "ocp.transaction.v1.Transaction/SubmitIntent",
        )
    }
}
