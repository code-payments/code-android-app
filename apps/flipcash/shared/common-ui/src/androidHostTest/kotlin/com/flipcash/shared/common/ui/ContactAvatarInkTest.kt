package com.flipcash.shared.common.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.math.hypot
import kotlin.test.assertTrue

/**
 * The avatar's gradient stays dark in both appearances, so its initials draw white and the
 * unknown-person glyph white at 60% in both, as iOS draws them.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactAvatarInkTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `initials draw white in the light appearance`() {
        assertTrue(brightestInk(dark = false, unknown = false) > 0.95f, "the initials are not white")
    }

    @Test
    fun `initials draw white in the dark appearance`() {
        assertTrue(brightestInk(dark = true, unknown = false) > 0.95f, "the initials are not white")
    }

    @Test
    fun `the unknown glyph draws white at 60 percent in the light appearance`() {
        val ink = brightestInk(dark = false, unknown = true)
        assertTrue(ink in 0.6f..0.8f, "the glyph's brightest channel is $ink")
    }

    /** The brightest red channel inside the avatar's circle: its ink over the dark gradient. */
    private fun brightestInk(dark: Boolean, unknown: Boolean): Float {
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                val modifier = Modifier.size(64.dp).clip(CircleShape).testTag(AVATAR)
                if (unknown) {
                    ContactAvatar(contact = null, modifier = modifier, includeBorder = false)
                } else {
                    ContactAvatar(photoUri = null, displayName = "Ada Lovelace", modifier = modifier)
                }
            }
        }
        composeRule.waitForIdle()
        val pixels = composeRule.onNodeWithTag(AVATAR).captureToImage().toPixelMap()
        // Inside the circle only: the corners outside it show the window behind.
        val radius = pixels.width * 0.45f
        val centre = pixels.width / 2f
        var brightest = 0f
        for (x in 0 until pixels.width) for (y in 0 until pixels.height) {
            if (hypot(x - centre, y - centre) > radius) continue
            val c = pixels[x, y]
            if (c.red > brightest) brightest = c.red
        }
        return brightest
    }

    private companion object {
        const val AVATAR = "avatar"
    }
}
