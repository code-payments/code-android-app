package com.flipcash.shared.chat.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.shared.chat.models.LinkCard
import com.getcode.theme.CodeTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the share-profile widget bubble to a PNG for comparison with the design (node
 * 10588:1979), written to `build/screenshots/`, and checks that an enabled (white) button's label is
 * drawn in a colour that shows against the button.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h340dp-xxhdpi")
class ShareProfileWidgetScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersOwnProfile() = render("share_profile_widget.png") {
        ShareProfileWidgetBubble(
            displayName = "Brad Burnham",
            username = "brad_burnham_2",
            profilePicture = null,
            userId = null,
            isFromSelf = false,
            position = BubblePosition.Solo,
            maxWidth = 290.dp,
            onShare = {},
        )
    }

    @Test
    fun rendersOtherUserResolved() = render("share_profile_widget_other.png") {
        PreviewShareProfileWidget(
            state = previewUserResolved(name = "Satoshi Nakamoto", handle = "@satoshi", blurHash = null),
            username = "satoshi",
        )
    }

    @Test
    // The failed lookup disables the button, which is no longer white, so there is no label check.
    fun rendersLookupFailed() = render("share_profile_widget_failed.png", whiteButton = false) {
        PreviewShareProfileWidget(state = LinkCard.User.State.NotFound, username = "satoshi")
    }

    /** The own card and the group-ready card in the light appearance (PR 15b). */
    @Test
    fun rendersOwnProfileLight() = render("share_profile_widget_light.png", whiteButton = false, dark = false) {
        ShareProfileWidgetBubble(
            displayName = "Brad Burnham",
            username = "brad_burnham_2",
            profilePicture = null,
            userId = null,
            isFromSelf = false,
            position = BubblePosition.Solo,
            maxWidth = 290.dp,
            onShare = {},
        )
        PreviewShareProfileWidget(
            state = previewUserResolved(name = "Satoshi Nakamoto", handle = "@satoshi", blurHash = null),
            username = "satoshi",
        )
        GroupReadyCardBubble(groupName = "Brothers", onInvite = {})
    }

    @Test
    fun rendersGroupReadyCard() = render("group_ready_card.png") {
        GroupReadyCardBubble(groupName = "Brothers", onInvite = {})
    }

    private fun render(name: String, whiteButton: Boolean = true, dark: Boolean = true, content: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CodeTheme.colors.backgroundMain)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    content()
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }

        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")

        if (whiteButton) assertButtonLabelVisible(bitmap, name)
    }

    /**
     * Finds the white button as the rows holding a long run of white pixels, and requires dark label
     * pixels inside it: a label drawn in the theme's white content colour leaves the button blank.
     */
    private fun assertButtonLabelVisible(bitmap: Bitmap, name: String) {
        val minRun = bitmap.width / 3
        var top = -1
        var bottom = -1
        var left = Int.MAX_VALUE
        var right = -1
        for (y in 0 until bitmap.height) {
            var runStart = -1
            for (x in 0..bitmap.width) {
                val white = x < bitmap.width && luminance(bitmap.getPixel(x, y)) >= 245
                if (white && runStart < 0) runStart = x
                if (!white && runStart >= 0) {
                    if (x - runStart >= minRun) {
                        if (top < 0) top = y
                        bottom = y
                        left = minOf(left, runStart)
                        right = maxOf(right, x - 1)
                    }
                    runStart = -1
                }
            }
        }
        assertTrue("$name: no white button found", top >= 0)

        // Inset past the rounded corners, which show the card behind the button.
        val inset = (bottom - top) / 4
        var dark = 0
        for (y in top + inset..bottom - inset) {
            for (x in left + inset..right - inset) {
                if (luminance(bitmap.getPixel(x, y)) < 100) dark++
            }
        }
        assertTrue("$name: the button label is not visible against the button ($dark dark pixels)", dark > 50)
    }

    private fun luminance(argb: Int): Int =
        (((argb shr 16) and 0xFF) * 299 + ((argb shr 8) and 0xFF) * 587 + (argb and 0xFF) * 114) / 1000
}
