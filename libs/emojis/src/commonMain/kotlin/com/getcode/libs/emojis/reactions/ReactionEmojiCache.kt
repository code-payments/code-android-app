package com.getcode.libs.emojis.reactions

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The quick-reaction strip's catalog fill and the part of it this device can't draw, worked out
 * once per process rather than on every chat open. Matches iOS's `ReactionEmojiCache`.
 */
class ReactionEmojiCache(
    private val loader: EmojiCatalogLoader,
    private val probe: EmojiDrawability.GlyphProbe = deviceGlyphProbe(),
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** The first catalog category in order, and which of those emoji the device can't draw. */
    data class Strip(val fill: List<String>, val undrawable: Set<String>)

    private val mutex = Mutex()
    private var cached: Strip? = null

    /** Returns the strip, probing the device's fonts on the first call only. */
    suspend fun strip(): Strip = mutex.withLock {
        cached ?: withContext(dispatcher) {
            val fill = loader.load().firstCategoryEntries.map { it.emoji }
            Strip(fill, fill.filterNot { EmojiDrawability.isDrawable(it, probe) }.toSet())
        }.also { cached = it }
    }
}
