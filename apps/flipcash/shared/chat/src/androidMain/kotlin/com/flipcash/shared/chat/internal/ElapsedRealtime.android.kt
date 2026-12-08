package com.flipcash.shared.chat.internal

import android.os.SystemClock

// Includes time in deep sleep, unlike uptimeMillis() and System.nanoTime().
internal actual fun deviceElapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()
