package com.flipcash.shared.chat.internal

/**
 * Milliseconds on a monotonic clock that keeps counting while the device sleeps. [ReceiveBillGate]
 * reads it to estimate server time, so a clock that stops in deep sleep (`System.nanoTime()`,
 * `SystemClock.uptimeMillis()`, `kotlin.time.TimeSource.Monotonic`) must not be used here: the
 * estimate would lag by the time asleep and a payment sent while the app was away would bill.
 * Only differences between readings are meaningful.
 */
internal expect fun deviceElapsedRealtimeMs(): Long
