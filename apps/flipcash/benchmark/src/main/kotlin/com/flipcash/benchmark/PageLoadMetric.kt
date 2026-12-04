package com.flipcash.benchmark

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.TraceMetric
import androidx.benchmark.traceprocessor.TraceProcessor

/**
 * Times the older pages a remote mediator loads, from the app's `PageLoad:<source>:APPEND`
 * async sections (`tracePageLoad`): the fetch and the write to the database, not the redraw.
 *
 * Reports `<source>AppendCount` and `<source>AppendTotalMs` every iteration, both zero when the
 * scroll stayed inside pages already stored, so every iteration reports the same names.
 */
@OptIn(ExperimentalMetricApi::class)
class PageLoadMetric(private val source: String) : TraceMetric() {

    override fun getMeasurements(
        captureInfo: Metric.CaptureInfo,
        traceSession: TraceProcessor.Session,
    ): List<Metric.Measurement> {
        val durations = traceSession.query(
            """
            SELECT s.dur AS dur FROM slice s
            JOIN process_track pt ON s.track_id = pt.id
            JOIN process p USING (upid)
            WHERE p.name = '${captureInfo.targetPackageName}'
              AND s.name = 'PageLoad:$source:APPEND' AND s.dur > 0
            """.trimIndent(),
        ).map { it.long("dur") / 1_000_000.0 }.toList()

        return listOf(
            Metric.Measurement("${source}AppendCount", durations.size.toDouble()),
            Metric.Measurement("${source}AppendTotalMs", durations.sum()),
        )
    }
}
