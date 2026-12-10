package com.flipcash.shared.chat.ui.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import coil3.EventListener
import coil3.ImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.SingletonImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.key.Keyer
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.crossfade
import com.flipcash.app.theme.FlipcashTheme
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A photo already in the memory cache is drawn opaque on its first frame. Re-entering a chat, or
 * scrolling a row back into view, composes its bubble again; the fade-in that covers a network
 * load showed the blurhash under a photo that was ready at once.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xxhdpi")
class ChatPhotoCachedFadeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private data class Photo(val id: String)

    // Written on Coil's fetch thread, read on the test thread.
    private val fetches = AtomicInteger()
    private val loaded = AtomicBoolean()

    /**
     * [production] builds the loader as the app does (FlipcashApp.newImageLoader): Coil's own
     * dispatchers and its crossfade, so a hit that lands a frame late fails here as it would on a
     * device. Otherwise the load runs on the calling thread with no crossfade, so the bubble's own
     * fade is what the pixels show.
     */
    private fun useLoader(production: Boolean) {
        SingletonImageLoader.setUnsafe(
            ImageLoader.Builder(composeRule.activity)
                .apply { if (!production) coroutineContext(Dispatchers.Unconfined) }
                .crossfade(production)
                .memoryCache { MemoryCache.Builder().maxSizeBytes(16L * 1024 * 1024).build() }
                .eventListener(
                    object : EventListener() {
                        override fun onSuccess(request: ImageRequest, result: SuccessResult) = loaded.set(true)
                    },
                )
                .components {
                    add(Keyer<Photo> { data, _ -> "photo-${data.id}" })
                    add(
                        Fetcher.Factory<Photo> { _, _, _ ->
                            Fetcher {
                                fetches.incrementAndGet()
                                val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                                    .apply { eraseColor(PHOTO_COLOR) }
                                ImageFetchResult(bitmap.asImage(), isSampled = false, dataSource = DataSource.NETWORK) as FetchResult
                            }
                        },
                    )
                }
                .build(),
        )
    }

    @OptIn(DelicateCoilApi::class)
    @After
    fun tearDown() = SingletonImageLoader.reset()

    @Test
    fun aPhotoInTheMemoryCacheIsOpaqueOnItsFirstFrame() {
        useLoader(production = true)
        var shown by mutableStateOf(true)
        setBubble { shown }
        composeRule.waitUntil(LOAD_TIMEOUT_MILLIS) { fetches.get() == 1 && centerPixel() == PHOTO_COLOR }

        // Leaves composition, as a row scrolled off screen or a chat closed does.
        shown = false
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        shown = true
        Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()

        assertEquals(1, fetches.get(), "the second composition is a memory-cache hit")
        assertEquals(PHOTO_COLOR, centerPixel(), "drawn opaque on the frame it appears")
    }

    @Test
    fun aPhotoLoadedFromTheNetworkStillFadesIn() {
        useLoader(production = false)
        composeRule.mainClock.autoAdvance = false
        setBubble { true }
        composeRule.mainClock.advanceTimeByFrame()
        assertTrue(loaded.get(), "the load finished in the frame that started it")

        val first = centerPixel()
        assertNotEquals(PHOTO_COLOR, first, "not opaque on the frame it loaded")
        composeRule.mainClock.advanceTimeBy(FADE_IN_MILLIS / 2)
        val middle = centerPixel()
        assertNotEquals(PHOTO_COLOR, middle, "still fading halfway through")
        assertNotEquals(first, middle, "the photo's alpha moved")

        composeRule.mainClock.advanceTimeBy(FADE_IN_MILLIS)
        assertEquals(PHOTO_COLOR, centerPixel(), "opaque once the fade ends")
    }

    private fun setBubble(shown: () -> Boolean) {
        composeRule.setContent {
            FlipcashTheme(darkTheme = true) {
                Box(Modifier.fillMaxSize()) {
                    if (shown()) {
                        ChatPhotoBubble(
                            isFromSelf = false,
                            maxWidth = 280.dp,
                            imageWidth = 640,
                            imageHeight = 480,
                            blurHash = BLUR_HASH,
                            model = Photo("a"),
                        )
                    }
                }
            }
        }
    }

    private fun centerPixel(): Int {
        val bounds = composeRule.onNodeWithTag(PHOTO_BUBBLE_TAG).fetchSemanticsNode().boundsInRoot
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        return bitmap.getPixel(bounds.center.x.toInt(), bounds.center.y.toInt())
    }

    private companion object {
        val PHOTO_COLOR = android.graphics.Color.rgb(255, 40, 40)
        const val BLUR_HASH = "LEHV6nWB2yk8pyo0adR*.7kCMdnj"
        const val LOAD_TIMEOUT_MILLIS = 5_000L
        const val FADE_IN_MILLIS = 250L
    }
}
