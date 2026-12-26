package com.flipcash.app.e2e

import com.flipcash.app.e2e.withdraw.RESTART_SCENARIOS
import com.flipcash.app.e2e.withdraw.WithdrawLedger
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Lets the next process of one `withdraw-restart-*` run keep the app's data instead of wiping it,
 * so a test can prove the app recovers a withdrawal after a real process restart.
 *
 * The ticket works once: [take] deletes it whatever it holds, and so does every launch without a
 * runner. Without a valid ticket a launch resets as usual. It carries what the server knew, all of
 * it public. The account's key stays where the app itself keeps it.
 */
@Serializable
internal class RestartTicket(
    val scenario: String,
    /** The process that wrote this, from [ScriptedMode]. The same one cannot redeem it. */
    val process: String,
    val logLines: Int,
    val snapshot: WithdrawLedger.Snapshot,
    val version: Int = VERSION,
) {
    fun write(dataDir: File) {
        try {
            Files.newOutputStream(File(dataDir, NAME).toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
                .use { it.write(json.encodeToString(this).toByteArray()) }
        } catch (e: IOException) {
            throw ScriptedViolation("could not write the restart ticket: ${e.message}")
        }
    }

    companion object {
        const val NAME = "scripted-restart.ticket"
        private const val VERSION = 1
        private val json = Json { encodeDefaults = true }
        private val files = ScriptedSessionGuard.FileOps.Real

        /** Consumes the ticket, and returns it only when [process] is new and [log] is the run's own. */
        fun take(dataDir: File, log: File, process: String): RestartTicket? {
            val text = consume(File(dataDir, NAME)) ?: return null
            val ticket = runCatching { json.decodeFromString<RestartTicket>(text) }.getOrNull() ?: return null
            return ticket.takeIf {
                it.version == VERSION && it.scenario in RESTART_SCENARIOS && it.process != process &&
                    it.logLines > 0 && files.isPlainFile(log) && log.readLines().size >= it.logLines
            }
        }

        fun discard(dataDir: File) {
            consume(File(dataDir, NAME))
        }

        private fun consume(file: File): String? = try {
            if (!files.exists(file)) null else try {
                if (!files.isPlainFile(file)) null else {
                    Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS).bufferedReader().use { it.readText() }
                }
            } finally {
                Files.delete(file.toPath())
            }
        } catch (e: IOException) {
            throw ScriptedViolation("could not consume the restart ticket: ${e.message}")
        }
    }
}

/** A resumed process continues the saved sign-in, so a launch that asks for a new one is a mistake. */
internal fun scriptedResumeProblem(isResumed: Boolean, data: String?): String? =
    if (isResumed && data == ScriptedLogin.TRIGGER) "a resumed run must not sign in again" else null
