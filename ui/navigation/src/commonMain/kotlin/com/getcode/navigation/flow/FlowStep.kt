package com.getcode.navigation.flow

import androidx.navigation3.runtime.NavKey

/**
 * Marker for types that represent a single step inside a [FlowRoute]'s inner back stack.
 *
 * Per-flow sealed hierarchies should live in the feature module that owns the flow, not in
 * `ui/navigation`.
 */
interface FlowStep : NavKey

/**
 * A step a previous build saved and this one no longer shows.
 *
 * A flow's back stack is saved as the step objects themselves, and a task can come back from a
 * saved state after an update. A step class that is deleted cannot be unmarshalled, so the restore
 * fails before any code of ours runs. The class stays, as decode-only: it has no entry and is never
 * pushed, and [FlowHost] swaps it for [migrated] while restoring.
 */
interface LegacyFlowStep : FlowStep {
    /** The step that stands in for this one, or `null` to drop it from the restored stack. */
    fun migrated(): FlowStep?
}

/** [saved] with each [LegacyFlowStep] replaced by its [LegacyFlowStep.migrated], or dropped. */
fun migrateRestoredStack(saved: List<NavKey>): List<NavKey> = saved.mapNotNull { key ->
    if (key is LegacyFlowStep) key.migrated() else key
}
