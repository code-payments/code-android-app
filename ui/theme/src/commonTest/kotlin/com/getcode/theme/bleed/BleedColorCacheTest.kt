package com.getcode.theme.bleed

import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class BleedColorCacheTest {

    private val teal = BleedRgb(0.1, 0.5, 0.55)

    @Test
    fun `concurrent resolves for one id share one extraction`() = runBlocking {
        val calls = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val cache = cache { calls.incrementAndGet(); started.complete(Unit); gate.await(); teal }

        // The second call starts while the first's extraction is held open, so it has to join it.
        val first = async { cache.resolve("blob", FakeImage) }
        started.await()
        val second = async { cache.resolve("blob", FakeImage) }
        yield()
        assertNull(cache.color("blob"))
        gate.complete(Unit)

        assertEquals(teal, first.await())
        assertEquals(teal, second.await())
        assertEquals(teal, cache.resolve("blob", FakeImage))
        assertEquals(1, calls.get())
        assertEquals(teal, cache.color("blob"))
    }

    @Test
    fun `an extraction finishes and caches after its caller is cancelled`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val cache = cache { started.complete(Unit); gate.await(); teal }

        val caller = launch(Dispatchers.Default) { cache.resolve("blob", FakeImage) }
        started.await()
        caller.cancelAndJoin()
        gate.complete(Unit)

        withTimeout(5_000) { while (cache.color("blob") == null) delay(10) }
        assertEquals(teal, cache.color("blob"))
    }

    @Test
    fun `a failed extraction leaves no colour and the next resolve retries`() = runBlocking {
        val calls = AtomicInteger()
        val cache = cache { if (calls.incrementAndGet() == 1) error("unreadable") else teal }

        assertNull(cache.resolve("blob", FakeImage))
        assertNull(cache.color("blob"))
        assertEquals(teal, cache.resolve("blob", FakeImage))
        assertEquals(2, calls.get())
    }

    @Test
    fun `an extraction that runs out of memory leaves no colour and the next resolve retries`() = runBlocking {
        val calls = AtomicInteger()
        val cache = cache { if (calls.incrementAndGet() == 1) throw OutOfMemoryError("cover") else teal }

        assertNull(cache.resolve("blob", FakeImage))
        assertNull(cache.color("blob"))
        assertEquals(teal, cache.resolve("blob", FakeImage))
        assertEquals(2, calls.get())
    }

    @Test
    fun `a palette is built once per colour, settings and appearance`() {
        val cache = cache { teal }
        val dark = cache.palette(teal, BleedSettings.Default, isDark = true)
        assertSame(dark, cache.palette(teal, BleedSettings(), isDark = true))
        assertEquals(false, cache.palette(teal, BleedSettings.Default, isDark = false).isDark)
        assertEquals(BleedPalette.of(teal, BleedSettings.Default, isDark = true), dark)
    }

    @Test
    fun `a seed reads the colour now, caches it, and a later resolve reuses it`() = runBlocking {
        val now = AtomicInteger()
        val later = AtomicInteger()
        val cache = testCache(extractNow = { now.incrementAndGet(); teal }) { later.incrementAndGet(); null }

        assertEquals(teal, cache.seed("hash", FakeImage))
        assertEquals(teal, cache.color("hash"))
        assertEquals(teal, cache.seed("hash", FakeImage))
        assertEquals(teal, cache.resolve("hash", FakeImage))
        assertEquals(1, now.get())
        assertEquals(0, later.get())
    }

    @Test
    fun `a seed that cannot read the image leaves no colour`() {
        val cache = testCache(extractNow = { error("unreadable") }) { teal }
        assertNull(cache.seed("hash", FakeImage))
        assertNull(cache.color("hash"))
    }

    private fun cache(extract: suspend (ImageBitmap) -> BleedRgb?) = testCache(extract = extract)
}
