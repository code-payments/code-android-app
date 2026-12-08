package com.flipcash.shared.chat.internal

// The JVM has no clock that is guaranteed to count through sleep; this target backs desktop and the
// tests, which inject their own clock. System.nanoTime() is the monotonic source it has.
internal actual fun deviceElapsedRealtimeMs(): Long = System.nanoTime() / 1_000_000
