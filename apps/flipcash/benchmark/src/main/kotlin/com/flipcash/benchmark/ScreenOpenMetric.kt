package com.flipcash.benchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.traceprocessor.TraceProcessor
import com.flipcash.benchmark.TraceQueries.toMs

/**
 * Times a screen opened by a tap, from the tap to the frame that shows it.
 *
 * Every navigation entry draws a `Drawn:<route tag>` marker (`annotatedEntry`), and a screen's
 * content can draw one under a name of its own (`drawnMarker`). The tap is the last input event the
 * app received before the route's marker, so the measure block must tap once, then wait for the
 * content without further input.
 *
 * Reports `<label>FirstFrameMs` (tap to the route's first frame on screen) and, when [content] is
 * given, `<label>ContentMs` (tap to the first frame that drew the content). A missing marker or tap
 * fails the run rather than dropping a metric, so every iteration reports the same names.
 */
@OptIn(ExperimentalMetricApi::class)
class ScreenOpenMetric(
    private val label: String,
    private val root: String,
    private val content: String? = null,
) : TraceMetric() {

    override fun getMeasurements(
        captureInfo: Metric.CaptureInfo,
        traceSession: TraceProcessor.Session,
    ): List<Metric.Measurement> {
        val pkg = captureInfo.targetPackageName
        TraceQueries.includeFrames(traceSession)

        val rootTs = checkNotNull(TraceQueries.firstDrawn(traceSession, pkg, root, after = 0)) {
            "No Drawn:$root in the trace: the route did not open, or its tag is not $root"
        }
        val tapTs = checkNotNull(
            traceSession.query(
                """
                SELECT MAX(s.ts) AS ts FROM slice s
                JOIN process_track pt ON s.track_id = pt.id
                JOIN process p USING (upid)
                WHERE p.name = '$pkg' AND s.name LIKE 'deliverInputEvent%' AND s.ts < $rootTs
                """.trimIndent(),
            ).firstOrNull()?.nullableLong("ts"),
        ) { "No input event before Drawn:$root" }

        return buildList {
            add(Metric.Measurement("${label}FirstFrameMs", sinceTap(traceSession, pkg, rootTs, tapTs)))
            if (content != null) {
                val contentTs = checkNotNull(TraceQueries.firstDrawn(traceSession, pkg, content, after = tapTs)) {
                    "No Drawn:$content after the tap"
                }
                add(Metric.Measurement("${label}ContentMs", sinceTap(traceSession, pkg, contentTs, tapTs)))
            }
        }
    }

    private fun sinceTap(session: TraceProcessor.Session, pkg: String, markerTs: Long, tapTs: Long): Double =
        (TraceQueries.onScreenNs(session, pkg, markerTs) - tapTs).toMs()
}
