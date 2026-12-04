package com.flipcash.app.persistence.sources.mediator

import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

private val cookies = AtomicInteger()

internal actual fun beginPageLoadSection(name: String): Int {
    if (!Trace.isEnabled()) return NOT_TRACED
    return cookies.incrementAndGet().also { Trace.beginAsyncSection(name, it) }
}

internal actual fun endPageLoadSection(name: String, cookie: Int) {
    if (cookie != NOT_TRACED) Trace.endAsyncSection(name, cookie)
}

private const val NOT_TRACED = 0
