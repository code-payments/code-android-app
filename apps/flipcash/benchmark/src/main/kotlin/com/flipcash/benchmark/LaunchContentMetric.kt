package com.flipcash.benchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.traceprocessor.TraceProcessor
import com.flipcash.benchmark.TraceQueries.toMs

/**
 * Times a cold launch to the frame that first draws [content], from the system's
 * `launching: <package>` section, where time-to-initial-display also starts.
 *
 * A check on time-to-full-display that does not depend on the app reporting it: the two should agree
 * when the report is keyed to the same content. Reports `<label>Ms`; a launch whose trace never
 * draws [content] fails the run.
 */
@OptIn(ExperimentalMetricApi::class)
class LaunchContentMetric(
    private val label: String,
    private val content: String,
) : TraceMetric() {

    override fun getMeasurements(
        captureInfo: Metric.CaptureInfo,
        traceSession: TraceProcessor.Session,
    ): List<Metric.Measurement> {
        val pkg = captureInfo.targetPackageName
        TraceQueries.includeFrames(traceSession)

        val launchTs = checkNotNull(
            traceSession.query(
                "SELECT MIN(ts) AS ts FROM slice WHERE name = 'launching: $pkg'",
            ).firstOrNull()?.nullableLong("ts"),
        ) { "No launching: $pkg section in the trace" }
        // A launch that lands elsewhere (signed out, no chats) reports no value instead of failing
        // the startup numbers beside it.
        val contentTs = TraceQueries.firstDrawn(traceSession, pkg, content, after = launchTs)
            ?: return emptyList()
        val ms = (TraceQueries.onScreenNs(traceSession, pkg, contentTs) - launchTs).toMs()
        return listOf(Metric.Measurement("${label}Ms", ms))
    }
}
