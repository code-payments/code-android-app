package com.getcode.libs.emojis.reactions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

class ReactionEmojiCacheTest {

    private val catalogJson = """
        {"categories":["Smileys","Animals"],"emoji":[
          {"emoji":"😀","name":"grin","category":"Smileys","version":"1.0","skinTone":false,"keywords":[]},
          {"emoji":"🫩","name":"undrawable","category":"Smileys","version":"16.0","skinTone":false,"keywords":[]},
          {"emoji":"🐶","name":"dog","category":"Animals","version":"1.0","skinTone":false,"keywords":[]}
        ]}
    """.trimIndent()

    @Test
    fun `loads and filters the first category once across opens`() = runBlocking {
        val reads = AtomicInteger()
        val probes = AtomicInteger()
        val cache = ReactionEmojiCache(
            loader = EmojiCatalogLoader(resourceLoader = { reads.incrementAndGet(); catalogJson }),
            probe = { emoji -> probes.incrementAndGet(); emoji != "🫩" },
            dispatcher = Dispatchers.Default,
        )

        val opens = (1..5).map { async(Dispatchers.Default) { cache.strip() } }.awaitAll()

        val expected = ReactionEmojiCache.Strip(fill = listOf("😀", "🫩"), undrawable = setOf("🫩"))
        opens.forEach { assertEquals(expected, it) }
        assertEquals(expected, cache.strip())
        assertEquals(1, reads.get(), "catalog read more than once")
        assertEquals(2, probes.get(), "probe ran over the first category more than once")
    }
}
