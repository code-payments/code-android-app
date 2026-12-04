package com.getcode.theme.bleed

import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertTrue

/** The desktop path: a Skia-backed `ImageBitmap` extracts the colour iOS extracts from a `UIImage`. */
class BleedImageBitmapTest {

    @Test
    fun `a desktop bitmap extracts the colour iOS extracts`() {
        val mismatches = BleedFixtureCovers.imageBitmapFixtures.mapNotNull { fixture ->
            val image = BufferedImage(fixture.width, fixture.height, BufferedImage.TYPE_INT_ARGB)
            image.setRGB(0, 0, fixture.width, fixture.height, fixture.pixels, 0, fixture.width)
            fixture.mismatch(BleedColorExtractor.extractBlocking(image.toComposeImageBitmap()))
        }
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }
}
