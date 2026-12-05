package com.getcode.ui.components.tray

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.autoSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * The steps of one tray flow, from the root to the step on screen, and which way it last moved.
 * Drives the tray's X (back a step, or close on the root), the back gesture and the page
 * transition. Create with [rememberTrayFlow].
 */
@Stable
class TrayFlow<Step : Any>(root: Step) {

    /** Which way the flow last moved. */
    enum class Direction { Forward, Back }

    /** The steps from the root to the current one; never empty. */
    var path: List<Step> by mutableStateOf(listOf(root))
        private set

    /** Which way the flow last moved: forward for a push, back for a pop. */
    var direction: Direction by mutableStateOf(Direction.Forward)
        private set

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

    /** Does what the tray's X does: goes back a step, or calls [dismiss] on the root. */
    fun close(dismiss: () -> Unit) {
        if (canGoBack) back() else dismiss()
    }

    companion object {
        /**
         * Saves a flow's path, each step through [stepSaver], and its direction. A flow with a step
         * that can't go in a `Bundle` isn't saved, so it starts again at its root after recreation.
         */
        fun <Step : Any> saver(stepSaver: Saver<Step, Any> = autoSaver()): Saver<TrayFlow<Step>, Any> =
            Saver(
                save = { flow ->
                    val steps = flow.path.map { step -> with(stepSaver) { save(step) } }
                    if (steps.all { it != null && canBeSaved(it) }) {
                        listOf<Any>(flow.direction.ordinal) + steps.map { it!! }
                    } else {
                        null
                    }
                },
                restore = { saved ->
                    saved as List<*>
                    val path = saved.drop(1).map { stepSaver.restore(it!!)!! }
                    TrayFlow(path.first()).apply {
                        this.path = path
                        direction = Direction.entries[saved.first() as Int]
                    }
                },
            )
    }
}

/**
 * A [TrayFlow] that starts at [root] and keeps its step across configuration changes and process
 * death when every step can go in a `Bundle` (an enum, or a `Parcelable`), or [stepSaver] makes it
 * so. A flow with any other step starts again at [root].
 */
@Composable
fun <Step : Any> rememberTrayFlow(root: Step, stepSaver: Saver<Step, Any> = autoSaver()): TrayFlow<Step> =
    rememberSaveable(saver = TrayFlow.saver(stepSaver)) { TrayFlow(root) }
