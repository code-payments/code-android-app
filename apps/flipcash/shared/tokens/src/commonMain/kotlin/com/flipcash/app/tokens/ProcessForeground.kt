package com.flipcash.app.tokens

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.flipcash.app.core.lifecycle.AppProcessLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the app is in the foreground: the process lifecycle is STARTED or later. Built on first
 * use and kept for the life of the process, so a collector can pause while the app is hidden and
 * go on when it comes back.
 */
internal val processForeground: StateFlow<Boolean> by lazy {
    val state = MutableStateFlow(
        AppProcessLifecycle.owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
    )
    AppProcessLifecycle.addObserver(
        object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                state.value = true
            }

            override fun onStop(owner: LifecycleOwner) {
                state.value = false
            }
        },
    )
    state.asStateFlow()
}
