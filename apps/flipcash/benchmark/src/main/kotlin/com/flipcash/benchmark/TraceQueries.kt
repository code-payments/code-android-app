package com.flipcash.benchmark

import androidx.benchmark.traceprocessor.TraceProcessor

/**
 * Trace queries shared by the screen-open and launch-content metrics.
 *
 * The app writes an empty `Drawn:<name>` section the first time a marked node draws (`drawnMarker`
 * in `ui:core`), from inside the frame that draws it. These find that section and the frame.
 */
internal object TraceQueries {

    /** Loads the module behind `android_frames`. Run once per session, before [onScreenNs]. */
    fun includeFrames(session: TraceProcessor.Session) {
        session.query("INCLUDE PERFETTO MODULE android.frames.timeline").toList()
    }

    /** Timestamp of the first `Drawn:<name>` section in [pkg] at or after [after], or null. */
    fun firstDrawn(session: TraceProcessor.Session, pkg: String, name: String, after: Long): Long? =
        session.query(
            """
            SELECT s.ts AS ts FROM slice s
            JOIN thread_track tt ON s.track_id = tt.id
            JOIN thread USING (utid)
            JOIN process p USING (upid)
            WHERE p.name = '$pkg' AND s.name = 'Drawn:$name' AND s.ts >= $after
            ORDER BY s.ts LIMIT 1
            """.trimIndent(),
        ).firstOrNull()?.nullableLong("ts")

    /**
     * When the frame that wrote the marker at [markerTs] reached the screen: the end of its actual
     * frame timeline. Falls back to the marker itself, which reads a little early, when the trace
     * has no frame for it.
     */
    fun onScreenNs(session: TraceProcessor.Session, pkg: String, markerTs: Long): Long =
        session.query(
            """
            SELECT f.ts + f.dur AS end_ts FROM android_frames f
            JOIN slice d ON d.id = f.do_frame_id
            JOIN process p ON p.upid = f.upid
            WHERE p.name = '$pkg' AND d.ts <= $markerTs AND $markerTs < d.ts + d.dur
            ORDER BY f.ts LIMIT 1
            """.trimIndent(),
        ).firstOrNull()?.nullableLong("end_ts") ?: markerTs

    fun Long.toMs(): Double = this / 1_000_000.0
}
