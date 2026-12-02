package com.flipcash.services

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the event stream is connected right now: `true` from an attempt's first response until
 * that attempt drops, fails or is closed. Work that would rather hear from the stream than poll
 * (blob finalization) reads it to decide whether waiting on the stream is worth anything.
 */
interface EventStreamLiveness {
    val live: StateFlow<Boolean>

    companion object {
        /** No stream: whoever waits on one polls right away. */
        val Down: EventStreamLiveness = object : EventStreamLiveness {
            override val live: StateFlow<Boolean> = MutableStateFlow(false).asStateFlow()
        }
    }
}
