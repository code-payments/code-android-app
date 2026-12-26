package com.flipcash.app.e2e

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * Keeps a scripted session apart from real data. A scripted launch signs in as a throwaway
 * account and writes its own prefs and history; a plain launch must never open that, and a
 * scripted launch must never open a real user's.
 *
 * The marker file sits at the data directory root, outside the directories that get wiped.
 * Nothing is wiped on the strength of a marker that is not exactly what this guard wrote, and
 * every filesystem step that fails throws [ScriptedViolation], so startup stops before the app
 * can make a real call or open a real session.
 */
internal object ScriptedSessionGuard {
    const val MARKER = "scripted-session.marker"
    internal const val MARKER_CONTENT = "scripted\n"

    /** Directories under the data dir that hold sign-in state, prefs and history. */
    val wiped = listOf("databases", "shared_prefs", "files", "no_backup")

    enum class Outcome { Started, Reset, Cleared, Untouched, Resumed }

    /**
     * Applies the isolation rules for one launch.
     * - armed, marker present: wipe leftovers of the earlier scripted run, keep the marker.
     * - armed, no marker, empty data: write the marker.
     * - armed, no marker, existing data: refuse, so a real account is never opened.
     * - not armed, marker present: wipe the scripted leftovers and remove the marker.
     * - a marker that is not a plain file with exactly [MARKER_CONTENT]: refuse, wipe nothing.
     */
    fun apply(dataDir: File, armed: Boolean): Outcome = apply(dataDir, armed, FileOps.Real)

    internal fun apply(dataDir: File, armed: Boolean, ops: FileOps): Outcome {
        val marker = File(dataDir, MARKER)
        return when {
            exists(marker, ops) -> {
                requireTrustedMarker(marker, ops)
                requireWipeable(dataDir, ops)
                wipe(dataDir, ops)
                if (armed) {
                    Outcome.Reset
                } else {
                    removeMarker(marker, ops)
                    Outcome.Cleared
                }
            }
            armed -> {
                if (hasData(dataDir, ops)) {
                    throw ScriptedViolation("a scripted run met existing app data without a scripted marker")
                }
                writeMarker(marker, ops)
                Outcome.Started
            }
            else -> Outcome.Untouched
        }
    }

    /**
     * The one launch that keeps an earlier scripted run's data: the restart a [RestartTicket]
     * allows. The marker and directories must pass the same checks as before a wipe.
     */
    fun resume(dataDir: File): Outcome {
        val marker = File(dataDir, MARKER)
        if (!exists(marker, FileOps.Real)) throw ScriptedViolation("a resumed run has no scripted marker")
        requireTrustedMarker(marker, FileOps.Real)
        requireWipeable(dataDir, FileOps.Real)
        return Outcome.Resumed
    }

    /** A check that cannot tell is a violation: only a missing path counts as absent. */
    private fun exists(file: File, ops: FileOps): Boolean = try {
        ops.exists(file)
    } catch (e: IOException) {
        throw ScriptedViolation("could not check ${file.name}: ${e.message}")
    }

    /** The marker must be a plain file holding exactly what [writeMarker] wrote. */
    private fun requireTrustedMarker(marker: File, ops: FileOps) {
        if (!ops.isPlainFile(marker)) throw ScriptedViolation("the scripted marker is not a plain file")
        val text = try {
            ops.readText(marker)
        } catch (e: IOException) {
            throw ScriptedViolation("the scripted marker could not be read: ${e.message}")
        }
        if (text != MARKER_CONTENT) throw ScriptedViolation("the scripted marker is malformed")
    }

    /** Each directory to be wiped must really sit under the data dir, not behind a link out of it. */
    private fun requireWipeable(dataDir: File, ops: FileOps) {
        wiped.forEach { name ->
            val dir = File(dataDir, name)
            // A path that cannot be resolved is as untrusted as one that leads outside.
            val inside = try { ops.isInside(dataDir, dir) } catch (_: IOException) { false }
            if (exists(dir, ops) && !inside) {
                throw ScriptedViolation("$name is not inside the data directory")
            }
        }
    }

    private fun writeMarker(marker: File, ops: FileOps) {
        try {
            ops.writeText(marker, MARKER_CONTENT)
        } catch (e: IOException) {
            throw ScriptedViolation("the scripted marker could not be written: ${e.message}")
        }
        requireTrustedMarker(marker, ops)
    }

    private fun removeMarker(marker: File, ops: FileOps) {
        if (!ops.delete(marker) || exists(marker, ops)) {
            throw ScriptedViolation("the scripted marker could not be removed")
        }
    }

    /** Data counts as present unless every directory is known to be absent or empty. */
    private fun hasData(dataDir: File, ops: FileOps): Boolean = wiped.any { name ->
        val dir = File(dataDir, name)
        if (!exists(dir, ops)) return@any false
        val entries = ops.list(dir) ?: throw ScriptedViolation("could not list $name")
        entries.isNotEmpty()
    }

    private fun wipe(dataDir: File, ops: FileOps) {
        wiped.forEach { name ->
            val dir = File(dataDir, name)
            if (exists(dir, ops) && (!ops.deleteRecursively(dir) || exists(dir, ops))) {
                throw ScriptedViolation("could not clear $name from an earlier scripted session")
            }
        }
    }

    /** The filesystem steps the guard takes, so a test can make each one fail. */
    internal interface FileOps {
        /** Throws [IOException] when it cannot tell; only a missing path is `false`. */
        fun exists(file: File): Boolean
        fun isPlainFile(file: File): Boolean
        fun isInside(parent: File, child: File): Boolean
        fun list(dir: File): Array<String>?
        fun readText(file: File): String
        fun writeText(file: File, text: String)
        fun delete(file: File): Boolean
        fun deleteRecursively(dir: File): Boolean

        object Real : FileOps {
            // A link counts as existing even when it dangles, so a planted one is seen, not skipped.
            // Files.exists would turn any IOException into absence; only a missing path is absent here.
            override fun exists(file: File): Boolean = try {
                Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                true
            } catch (_: NoSuchFileException) {
                false
            }
            override fun isPlainFile(file: File): Boolean =
                Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)
            override fun isInside(parent: File, child: File): Boolean =
                child.canonicalFile.parentFile == parent.canonicalFile
            override fun list(dir: File): Array<String>? = dir.list()
            override fun readText(file: File): String = file.readText()
            override fun writeText(file: File, text: String) = file.writeText(text)
            override fun delete(file: File): Boolean = file.delete()
            // A link met on the way is removed, never followed: File.deleteRecursively would empty
            // whatever directory a planted link points at.
            override fun deleteRecursively(dir: File): Boolean = try {
                Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        Files.delete(file)
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        if (exc != null) throw exc
                        Files.delete(dir)
                        return FileVisitResult.CONTINUE
                    }
                })
                true
            } catch (_: IOException) {
                false
            }
        }
    }
}

/**
 * Cross-checks a launch intent against the armed scenario: a scripted launch carries both
 * `ui_testing` and the armed id in `e2e_scenario`, and a plain launch carries neither.
 * Returns the problem, or null when the launch is consistent.
 */
internal fun scriptedLaunchProblem(armedId: String?, uiTesting: Boolean, scenario: String?): String? = when {
    armedId == null && (uiTesting || scenario != null) ->
        "launch asked for a scripted scenario but this process is not armed"
    armedId == null -> null
    !uiTesting -> "armed launch is missing ui_testing"
    scenario == null -> "armed launch is missing e2e_scenario"
    scenario != armedId -> "launch scenario does not match the armed one"
    else -> null
}

/**
 * The same cross-check over the raw extras. An extra that is present but not the expected type
 * (including an explicit null) is a problem on its own: reading it with a default would pass a
 * plain launch off as one that carries neither.
 */
internal fun scriptedLaunchProblem(
    armedId: String?,
    has: (String) -> Boolean,
    get: (String) -> Any?,
): String? {
    val uiPresent = has(ScriptedArming.EXTRA_UI_TESTING)
    val scenarioPresent = has(ScriptedArming.EXTRA_SCENARIO)
    val ui = if (uiPresent) runCatching { get(ScriptedArming.EXTRA_UI_TESTING) }.getOrNull() else null
    val scenario = if (scenarioPresent) runCatching { get(ScriptedArming.EXTRA_SCENARIO) }.getOrNull() else null
    return when {
        uiPresent && ui !is Boolean -> "ui_testing extra is malformed"
        scenarioPresent && scenario !is String -> "e2e_scenario extra is malformed"
        else -> scriptedLaunchProblem(armedId, ui == true, scenario as String?)
    }
}

internal const val MANUAL_REQUEST = "scripted-launch.request"

/** Consume once, even when malformed. Only the session guard can authorize a wipe. */
internal fun prepareSession(
    dataDir: File,
    armed: Boolean,
    resumed: Boolean = false,
    arm: (String) -> Unit,
): ScriptedSessionGuard.Outcome {
    // The runner has already taken its ticket. One still here belongs to a run that never resumed.
    RestartTicket.discard(dataDir)
    val request = File(dataDir, MANUAL_REQUEST)
    val files = ScriptedSessionGuard.FileOps.Real
    val spec = try {
        if (!files.exists(request)) null else try {
            when {
                armed -> null // A runner has priority over even a stale or malformed request.
                !files.isPlainFile(request) -> throw ScriptedViolation("invalid manual request file")
                else -> Files.newInputStream(request.toPath(), LinkOption.NOFOLLOW_LINKS)
                    .bufferedReader().use { it.readText() }
            }
        } finally {
            Files.delete(request.toPath())
        }
    } catch (_: IOException) {
        throw ScriptedViolation("could not consume manual launch request")
    }
    if (spec != null) {
        if (!ScriptedArming.parseSpec(spec).second) throw ScriptedViolation("manual launch requires record mode")
        arm(spec)
    }
    if (resumed) return ScriptedSessionGuard.resume(dataDir)
    return ScriptedSessionGuard.apply(dataDir, armed || spec != null)
}

/**
 * Runs before `Application.onCreate`, so before any plain launch could send an RPC: applies
 * [ScriptedSessionGuard] and installs the launch cross-check.
 */
class ScriptedSessionProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val app = context as? Application ?: return true
        try {
            ScriptedMode.prepareSession(app)
        } catch (violation: ScriptedViolation) {
            // Startup ends here, before the app can open a session or make a call.
            ScriptedMode.stop("scripted.session: ${violation.reason}")
            return true
        }
        app.registerActivityLifecycleCallbacks(LaunchCheck)
        return true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private object LaunchCheck : Application.ActivityLifecycleCallbacks {
        override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (activity.javaClass.name != MAIN_ACTIVITY) return
            val extras = activity.intent?.extras
            @Suppress("DEPRECATION")
            val problem = scriptedLaunchProblem(
                armedId = ScriptedMode.armedScenarioId,
                has = { key -> extras?.containsKey(key) ?: false },
                get = { key -> extras?.get(key) },
            ) ?: scriptedResumeProblem(ScriptedMode.isResumed, activity.intent?.dataString)
            if (problem != null) {
                ScriptedMode.stop("scripted.launch: $problem")
                return
            }
            // Runs before the activity reads its intent, so the app sees an ordinary login link.
            val link = ScriptedLogin.linkFor(
                data = activity.intent?.dataString,
                armed = ScriptedMode.isArmed,
                firstCreation = savedInstanceState == null,
                newKey = ScriptedLogin::newKey,
            ) ?: return
            activity.intent = Intent(activity.intent).setData(Uri.parse(link))
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private companion object {
        const val MAIN_ACTIVITY = "com.flipcash.app.MainActivity"
    }
}
