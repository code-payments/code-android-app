package com.getcode.ui.components.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.autoSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * The steps of one tray flow, the trays queued after it, and which way it last moved. Drives the
 * tray's X (back a step, or close on the root), the back gesture and the page transition. Create
 * with [rememberTrayFlow].
 *
 * A queued tray takes the current one's place when the current one closes, as one person's invite
 * gives way to the next. In a tray host the sheet slides off with the finished tray and back up
 * with the next one ([TrayStack]).
 */
@Stable
class TrayFlow<Step : Any>(
    root: Step,
    upcoming: List<Step> = emptyList(),
) {

    /** Which way the flow last moved. */
    enum class Direction { Forward, Back }

    /** The steps from the root to the current one; never empty. */
    var path: List<Step> by mutableStateOf(listOf(root))
        private set

    /** The roots of the trays waiting to take this one's place, next first. */
    var upcoming: List<Step> by mutableStateOf(upcoming)
        private set

    /** Which way the flow last moved: forward for a push, back for a pop. */
    var direction: Direction by mutableStateOf(Direction.Forward)
        private set

    /**
     * Counts the times a new tray took the old one's place, so each tray's root has its own
     * identity even when two share a step.
     */
    var generation: Int by mutableIntStateOf(0)
        internal set

    /** The step on screen. */
    val current: Step get() = path.last()

    /** Whether there is a step to go back to. */
    val canGoBack: Boolean get() = path.size > 1

    /** Moves forward to [step]. */
    fun push(step: Step) {
        direction = Direction.Forward
        path = path + step
    }

    /** Returns to the previous step; does nothing on the root. */
    fun back() {
        if (!canGoBack) return
        direction = Direction.Back
        path = path.dropLast(1)
    }

    /** Queues a tray with [root] to show after the ones already waiting. */
    fun enqueue(root: Step) {
        upcoming = upcoming + root
    }

    /**
     * Replaces the whole tray with a new one at [root]. In a tray host the sheet dismisses and presents
     * it once no swipe send holds the tray it replaces: one still running, or one that failed, until
     * a retry succeeds or the X lets the tray go.
     */
    fun replace(root: Step) {
        direction = Direction.Forward
        generation += 1
        path = listOf(root)
    }

    /**
     * Closes the whole tray: the next queued tray takes its place, or [dismiss] runs when none
     * waits. A caller calls this once its tray is done, such as after a send's success check.
     */
    fun finish(dismiss: () -> Unit) {
        if (upcoming.isEmpty()) {
            dismiss()
        } else {
            val next = upcoming.first()
            upcoming = upcoming.drop(1)
            replace(next)
        }
    }

    /**
     * Does what the tray's X does: goes back a step, or on the root closes this tray as
     * [finish] does.
     */
    fun close(dismiss: () -> Unit) {
        if (canGoBack) back() else finish(dismiss)
    }

    companion object {
        /**
         * Saves a flow's path and upcoming queue, each step through [stepSaver], plus its
         * direction and generation. A flow with a step that can't go in a `Bundle` isn't saved, so
         * it starts again at its root after recreation.
         */
        fun <Step : Any> saver(stepSaver: Saver<Step, Any> = autoSaver()): Saver<TrayFlow<Step>, Any> =
            Saver(
                save = { flow ->
                    val savedPath = flow.path.map { step -> with(stepSaver) { save(step) } }
                    val savedUpcoming = flow.upcoming.map { step -> with(stepSaver) { save(step) } }
                    val allSaved = savedPath + savedUpcoming
                    if (allSaved.all { it != null && canBeSaved(it) }) {
                        listOf<Any>(
                            flow.direction.ordinal,
                            flow.generation,
                            savedPath.size,
                        ) + savedPath.map { it!! } + savedUpcoming.map { it!! }
                    } else {
                        null
                    }
                },
                restore = { saved ->
                    saved as List<*>
                    val directionOrdinal = saved[0] as Int
                    val generation = saved[1] as Int
                    val pathSize = saved[2] as Int
                    val path = saved.subList(3, 3 + pathSize).map { stepSaver.restore(it!!)!! }
                    val upcoming = saved.subList(3 + pathSize, saved.size).map { stepSaver.restore(it!!)!! }
                    TrayFlow(path.first(), upcoming).apply {
                        this.path = path
                        this.direction = Direction.entries[directionOrdinal]
                        this.generation = generation
                    }
                },
            )
    }
}

/**
 * A [TrayFlow] that starts at [root] (with optional [upcoming] trays queued after it) and keeps its
 * step across configuration changes and process death when every step can go in a `Bundle` (an
 * enum, or a `Parcelable`), or [stepSaver] makes it so. A flow with any other step starts again at
 * [root].
 */
@Composable
fun <Step : Any> rememberTrayFlow(
    root: Step,
    upcoming: List<Step> = emptyList(),
    stepSaver: Saver<Step, Any> = autoSaver(),
): TrayFlow<Step> = rememberSaveable(saver = TrayFlow.saver(stepSaver)) { TrayFlow(root, upcoming) }
