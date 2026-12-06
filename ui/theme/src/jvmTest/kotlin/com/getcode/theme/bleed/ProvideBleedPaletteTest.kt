package com.getcode.theme.bleed

import androidx.compose.runtime.Composable
import androidx.compose.ui.MotionDurationScale
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Density
import com.getcode.theme.CodeDefaultColorScheme
import com.getcode.theme.ColorScheme
import com.getcode.theme.LocalCodeColors
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.fail

/** [ProvideBleedPalette] in an off-screen scene, stepped frame by frame. */
class ProvideBleedPaletteTest {

    private val teal = BleedRgb(0.1, 0.5, 0.55)
    private val dark = CodeDefaultColorScheme.copy()
    private var seen: BleedPalette? = null

    @Test
    fun `outside a provider the palette is the scheme's placeholder`() {
        scene(dark) { seen = BleedPalette.current }.using { it.render(0) }
        assertEquals(BleedPalette.placeholder(dark), seen)
    }

    @Test
    fun `a cached colour paints on the first frame`() {
        val cache = testCache { teal }
        runBlocking { cache.resolve("blob", FakeImage) }
        provided(cache, dark).using { it.render(0) }
        assertEquals(cache.palette(teal, BleedSettings.Default, isDark = true), seen)
    }

    @Test
    fun `read now paints an uncached image's colour on the first frame`() {
        val cache = testCache(extractNow = { teal }) { CompletableDeferred<Unit>().await(); null }
        scene { CompositionLocalProvider(LocalCodeColors provides dark) { Probe(cache, readNow = true) } }.using { it.render(0) }
        assertEquals(cache.palette(teal, BleedSettings.Default, isDark = true), seen)
    }

    @Test
    fun `without read now an uncached image starts on the placeholder`() {
        val cache = testCache(extractNow = { teal }) { CompletableDeferred<Unit>().await(); null }
        provided(cache, dark).using { it.render(0) }
        assertEquals(BleedPalette.placeholder(dark), seen)
    }

    @Test
    fun `a resolve fades the palette in from the placeholder`() = assertResolveFades(animationScale = 1f)

    @Test
    fun `a resolve still fades with animations off`() = assertResolveFades(animationScale = 0f)

    @Test
    fun `a switch to a cached colour cuts, as on iOS`() {
        val images = mapOf("teal" to Swatch(teal), "pink" to Swatch(BleedRgb(0.9, 0.1, 0.6)))
        val pink = images.getValue("pink").rgb
        val cache = swatchCache()
        runBlocking { images.forEach { (key, image) -> cache.resolve(key, image) } }
        var key by mutableStateOf("teal")

        scene { CompositionLocalProvider(LocalCodeColors provides dark) { Probe(cache, key, images.getValue(key)) } }.using { scene ->
            scene.render(0)
            assertEquals(cache.palette(teal, BleedSettings.Default, isDark = true), seen)
            key = "pink"
            scene.render(16 * MS)
            assertEquals(cache.palette(pink, BleedSettings.Default, isDark = true), seen)
            scene.render(125 * MS)
            assertEquals(cache.palette(pink, BleedSettings.Default, isDark = true), seen)
        }
    }

    @Test
    fun `a switch to an uncached key holds the colour, then fades when it resolves`() {
        val images = mapOf("teal" to Swatch(teal), "pink" to Swatch(BleedRgb(0.9, 0.1, 0.6)))
        val pink = images.getValue("pink").rgb
        val gate = CompletableDeferred<Unit>()
        val cache = swatchCache(gate)
        runBlocking { cache.resolve("teal", images.getValue("teal")) }
        val held = cache.palette(teal, BleedSettings.Default, isDark = true)
        val resolved = cache.palette(pink, BleedSettings.Default, isDark = true)
        var key by mutableStateOf("teal")

        scene { CompositionLocalProvider(LocalCodeColors provides dark) { Probe(cache, key, images.getValue(key)) } }.using { scene ->
            scene.render(0)
            key = "pink"
            scene.render(16 * MS)
            assertEquals(held, seen)

            gate.complete(Unit)
            val start = scene.renderUntil(16 * MS) { seen != held }
            scene.render(start + 125 * MS)
            assertNotEquals(held.background, seen!!.background)
            assertNotEquals(resolved.background, seen!!.background, "halfway through the fade")
            scene.render(start + 300 * MS)
            assertEquals(resolved, seen)
        }
    }

    /** Under an ambient [MotionDurationScale] of [animationScale], a resolve fades over 0.25 s. */
    private fun assertResolveFades(animationScale: Float) {
        val gate = CompletableDeferred<Unit>()
        val cache = testCache { gate.await(); teal }
        val placeholder = BleedPalette.placeholder(dark)
        val resolved = cache.palette(teal, BleedSettings.Default, isDark = true)
        val scale = object : MotionDurationScale { override val scaleFactor = animationScale }

        scene(scale) { CompositionLocalProvider(LocalCodeColors provides dark) { Probe(cache) } }.using { scene ->
            scene.render(0)
            assertEquals(placeholder, seen)

            gate.complete(Unit)
            val start = scene.renderUntil(0) { seen != placeholder }
            scene.render(start + 125 * MS)
            assertNotEquals(placeholder.background, seen!!.background)
            assertNotEquals(resolved.background, seen!!.background, "halfway through the fade")
            scene.render(start + 300 * MS)
            assertEquals(resolved, seen)
        }
    }

    @Composable
    private fun Probe(cache: BleedColorCache, key: String = "blob", image: ImageBitmap? = FakeImage, readNow: Boolean = false) {
        ProvideBleedPalette(key = key, image = image, cache = cache, readNow = readNow) { seen = BleedPalette.current }
    }

    private fun provided(cache: BleedColorCache, scheme: ColorScheme) =
        scene { CompositionLocalProvider(LocalCodeColors provides scheme) { Probe(cache) } }

    private fun scene(scheme: ColorScheme, content: @Composable () -> Unit) =
        scene { CompositionLocalProvider(LocalCodeColors provides scheme, content = content) }

    private fun scene(context: CoroutineContext = EmptyCoroutineContext, content: @Composable () -> Unit) =
        ImageComposeScene(width = 10, height = 10, density = Density(1f), coroutineContext = Dispatchers.Unconfined + context, content = content)

    /** Renders a frame each 16 ms from [from] until [done], and returns that frame's time. */
    private fun ImageComposeScene.renderUntil(from: Long, done: () -> Boolean): Long {
        var time = from
        repeat(300) {
            time += 16 * MS
            render(time)
            if (done()) return time
            Thread.sleep(5)
        }
        fail("never settled")
    }

    /** An image whose faked extraction gives [rgb]. */
    private class Swatch(val rgb: BleedRgb) : ImageBitmap by FakeImage

    private fun swatchCache(gate: CompletableDeferred<Unit>? = null) =
        testCache { image -> (image as Swatch).rgb.also { if (it != teal) gate?.await() } }

    private inline fun <T> ImageComposeScene.using(block: (ImageComposeScene) -> T): T =
        try { block(this) } finally { close() }

    private companion object {
        const val MS = 1_000_000L
    }
}
