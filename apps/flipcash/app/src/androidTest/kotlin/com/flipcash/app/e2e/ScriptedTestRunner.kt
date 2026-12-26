package com.flipcash.app.e2e

import android.app.Application
import android.content.Context
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import java.io.File

/**
 * Arms the scripted scenario before `Application.onCreate`, so no plain launch can race the
 * armed state. `newApplication` runs before any content provider or `Application.onCreate`;
 * `onCreate(arguments)` runs after providers but still before `Application.onCreate`.
 *
 * The runner arguments:
 * - `e2e_scenario`: `<id>` or `<id>:record`. Overrides the default id. A record run answers
 *   unlisted methods UNIMPLEMENTED and logs them `unscripted`, for measuring the allowlist.
 *   The run after [ScriptedMode.prepareRestart] has to name the scenario it continues.
 * - `additionalTestOutputDir`: where the call log is copied for the harness (AGP sets it).
 */
class ScriptedTestRunner : AndroidJUnitRunner() {
    override fun newApplication(cl: ClassLoader?, className: String?, context: Context?): Application {
        ScriptedMode.beginRun(requireNotNull(context), DEFAULT_SCENARIO)
        return super.newApplication(cl, className, context)
    }

    override fun onCreate(arguments: Bundle?) {
        arguments?.getString(OUTPUT_DIR_ARG)?.let { ScriptedMode.exportDir = File(it) }
        ScriptedMode.confirmRun(targetContext, arguments?.getString(ScriptedArming.EXTRA_SCENARIO))
        super.onCreate(arguments)
    }

    private companion object {
        const val DEFAULT_SCENARIO = "chat-send-retry"
        const val OUTPUT_DIR_ARG = "additionalTestOutputDir"
    }
}
