package com.flipcash.app.persistence.sources.mediator

import androidx.paging.LoadType

/**
 * Runs [block] inside an async trace section named `PageLoad:<source>:<loadType>`, so a benchmark
 * can time each page a remote mediator fetches and stores. Async because the load suspends and can
 * resume on another thread. Costs nothing unless the app is being traced.
 */
internal inline fun <T> tracePageLoad(source: String, loadType: LoadType, block: () -> T): T {
    val name = "PageLoad:$source:$loadType"
    val cookie = beginPageLoadSection(name)
    try {
        return block()
    } finally {
        endPageLoadSection(name, cookie)
    }
}

internal expect fun beginPageLoadSection(name: String): Int

internal expect fun endPageLoadSection(name: String, cookie: Int)
