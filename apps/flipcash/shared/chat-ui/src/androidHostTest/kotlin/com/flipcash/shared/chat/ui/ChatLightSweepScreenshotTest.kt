package com.flipcash.shared.chat.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.shared.chat.reactions.ReactionBoost
import com.flipcash.shared.chat.reactions.ReactionPill
import com.flipcash.shared.chat.reactions.ReactionStrip
import com.getcode.theme.CodeTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the chat pieces the light sweep (PR 15b) touched that no other screenshot covers, in both
 * appearances: the quick-reaction strip, the action capsule and the reaction pills. Not an
 * assertion test; the dark file must not change with the sweep.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], qualifiers = "w402dp-h520dp-xhdpi")
class ChatLightSweepScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersDark() = render(dark = true, fileName = "chat_light_sweep.png")

    @Test
    fun rendersLight() = render(dark = false, fileName = "chat_light_sweep_light.png")

    private fun render(dark: Boolean, fileName: String) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(CodeTheme.colors.backgroundMain)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Box(Modifier.width(260.dp)) {
                        QuickReactionStrip(
                            entries = listOf(
                                ReactionStrip.Entry(emoji = "❤️", highlighted = true),
                                ReactionStrip.Entry(emoji = "👍", highlighted = false),
                                ReactionStrip.Entry(emoji = "😂", highlighted = false),
                            ),
                            onToggle = {},
                            onOpenPicker = {},
                        )
                    }
                    ActionCapsule {
                        ActionCapsuleButton(icon = Icons.Filled.Share, description = "Share", onClick = {})
                        ActionCapsuleButton(icon = Icons.Filled.Delete, description = "Delete", onClick = {}, enabled = false)
                    }
                    Box(Modifier.width(360.dp)) {
                        ReactionPillRow(
                            pills = listOf(
                                ReactionPill(emoji = "🔥", count = 3, selfReacted = true, pending = false),
                                ReactionPill(emoji = "😀", count = 2, selfReacted = false, pending = false),
                                ReactionPill(
                                    emoji = "💸", count = 2, selfReacted = true, pending = false,
                                    boost = ReactionBoost(total = 500), selfBoosted = true,
                                ),
                                ReactionPill(
                                    emoji = "🎉", count = 1, selfReacted = false, pending = false,
                                    boost = ReactionBoost(total = 125),
                                ),
                            ),
                            canReact = true,
                            onToggle = {},
                            onPillLongClick = {},
                            onOpenPicker = {},
                            canBoost = true,
                        )
                    }
                }
            }
        }
        repeat(30) { composeRule.mainClock.advanceTimeByFrame() }

        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val file = File(File("build/screenshots").apply { mkdirs() }, fileName)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
