package com.flipcash.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingLegacyMetric
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalMetricApi::class)
@RunWith(AndroidJUnit4::class)
@LargeTest
class StartupBenchmark {

    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startupNoCompilation() = benchmark(CompilationMode.None())

    @Test
    fun startupPartialCompilation() = benchmark(
        CompilationMode.Partial(
            baselineProfileMode = BaselineProfileMode.Disable,
            warmupIterations = 3,
        )
    )

    @Test
    fun startupBaselineProfile() = benchmark(
        CompilationMode.Partial(baselineProfileMode = BaselineProfileMode.Require)
    )

    @Test
    fun startupFullCompilation() = benchmark(CompilationMode.Full())

    private fun benchmark(compilationMode: CompilationMode) {
        rule.measureRepeated(
            packageName = "com.flipcash.app.android",
            // Legacy reads the ActivityManager logcat lines; StartupTimingMetric reads the
            // trace and reports timeToFullDisplayMs when the app calls reportFullyDrawn.
            // LaunchContentMetric times launch to the first Groups row from its draw marker.
            metrics = listOf(
                StartupTimingMetric(),
                StartupTimingLegacyMetric(),
                LaunchContentMetric("launchToChatList", content = "chat_list_row"),
            ),
            compilationMode = compilationMode,
            iterations = 5,
            startupMode = StartupMode.COLD,
        ) {
            pressHome()
            startActivityAndWait()
            // startActivityAndWait returns at first display. A signed-in cold launch opens on
            // Groups, so wait for its chat rows; without this the trace can stop before the list
            // draws. Bounded, so a launch that lands somewhere else (logged out) costs one timeout
            // rather than hanging.
            device.wait(Until.hasObject(By.res("send_contact_row")), FULL_DISPLAY_TIMEOUT)
        }
    }

    private companion object {
        const val FULL_DISPLAY_TIMEOUT = 10_000L
    }
}
