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

/**
 * Keeps a scripted session apart from real data. A scripted launch signs in as a throwaway
 * account and writes its own prefs and history; a plain launch must never open that, and a
 * scripted launch must never open a real user's.
 *
 * The marker file sits at the data directory root, outside the directories that get wiped.
 */
object ScriptedSessionGuard {
    const val MARKER = "scripted-session.marker"

    /** Directories under the data dir that hold sign-in state, prefs and history. */
    val wiped = listOf("databases", "shared_prefs", "files", "no_backup")

    enum class Outcome { Started, Reset, Cleared, Untouched }

    /**
     * Applies the isolation rules for one launch.
     * - armed, marker present: wipe leftovers of the earlier scripted run, keep the marker.
     * - armed, no marker, empty data: write the marker.
     * - armed, no marker, existing data: refuse, so a real account is never opened.
     * - not armed, marker present: wipe the scripted leftovers and remove the marker.
     */
    fun apply(dataDir: File, armed: Boolean): Outcome {
        val marker = File(dataDir, MARKER)
        return when {
            armed && marker.exists() -> {
                wipe(dataDir)
                Outcome.Reset
            }
            armed -> {
                if (hasData(dataDir)) {
                    throw ScriptedViolation("a scripted run met existing app data without a scripted marker")
                }
                marker.writeText("scripted\n")
                Outcome.Started
            }
            marker.exists() -> {
                wipe(dataDir)
                marker.delete()
                Outcome.Cleared
            }
            else -> Outcome.Untouched
        }
    }

    private fun hasData(dataDir: File): Boolean = wiped.any { name ->
        File(dataDir, name).list()?.isNotEmpty() == true
    }

    private fun wipe(dataDir: File) {
        wiped.forEach { name ->
            val dir = File(dataDir, name)
            if (dir.exists() && !dir.deleteRecursively()) {
                throw ScriptedViolation("could not clear $name from an earlier scripted session")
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
 * Runs before `Application.onCreate`, so before any plain launch could send an RPC: applies
 * [ScriptedSessionGuard] and installs the launch cross-check.
 */
class ScriptedSessionProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val app = context as? Application ?: return true
        ScriptedSessionGuard.apply(app.dataDir, armed = ScriptedMode.isArmed)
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
            val problem = scriptedLaunchProblem(
                armedId = ScriptedMode.armedScenarioId,
                uiTesting = extras?.getBoolean(ScriptedArming.EXTRA_UI_TESTING, false) ?: false,
                scenario = extras?.getString(ScriptedArming.EXTRA_SCENARIO),
            )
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
