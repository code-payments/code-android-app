package com.getcode.ui.components.tray

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first

/**
 * Moves a tray in a sheet on to the next queued tray: the outgoing tray stays on screen while its
 * swipe send holds it, then the sheet slides off with it and back up with the next one. Mirrors iOS's
 * `TrayHandOff`.
 */
@Stable
internal class TrayHandOff(presentedGeneration: Int) {

    /** The generation of the tray on screen; behind the flow's while a hand-off waits or runs. */
    var presentedGeneration: Int by mutableIntStateOf(presentedGeneration)
        private set

    /**
     * Whether the presented tray's swipe send holds a hand-off back: while it runs, and from a
     * failure until a send succeeds. A tap button's action never holds.
     */
    var isHeldBySend: Boolean by mutableStateOf(false)

    /** Set when the X closes a tray its send holds, so the hand-off goes ahead regardless. */
    private var isHoldReleased: Boolean by mutableStateOf(false)

    /** Whether the sheet is sliding off, swapping or sliding back up. */
    var isCycling: Boolean by mutableStateOf(false)
        private set

    private fun canAdvance(flow: TrayFlow<*>): Boolean =
        !isCycling && (isHoldReleased || !isHeldBySend) && flow.generation != presentedGeneration

    /**
     * Hands off to the flow's tray through [cycle] once no send holds the presented tray and no
     * hand-off is under way; returns at once when the flow's tray is the presented one.
     */
    suspend fun advance(flow: TrayFlow<*>, cycle: suspend (swap: () -> Unit) -> Unit) {
        if (flow.generation == presentedGeneration) return
        snapshotFlow { canAdvance(flow) }.first { it }
        isCycling = true
        try {
            cycle {
                presentedGeneration = flow.generation
                isHoldReleased = false
            }
        } finally {
            // A newer tray cancels a hand-off under way and starts its own.
            isCycling = false
        }
    }

    /**
     * Does what the presented tray's X does: closes it through the flow, or, when a send holds it
     * after the flow has moved on, lets it go to the flow's tray without closing that one. Does
     * nothing while a hand-off runs.
     */
    fun close(flow: TrayFlow<*>, dismiss: () -> Unit) {
        if (isCycling) return
        if (flow.generation == presentedGeneration) {
            flow.close(dismiss)
            // The X moved a held tray on to the next queued one, so the hold lets it go.
            isHoldReleased = flow.generation != presentedGeneration
        } else {
            isHoldReleased = true
        }
    }
}
