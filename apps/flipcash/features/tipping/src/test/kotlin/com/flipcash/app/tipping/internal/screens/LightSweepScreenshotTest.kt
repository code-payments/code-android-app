package com.flipcash.app.tipping.internal.screens

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.tipping.internal.CreateGroupViewModel
import com.getcode.animation.LocalSharedTransitionScope
import com.getcode.theme.CodeTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders New Group, dark beside light, to `build/screenshots/light_sweep/`. Not an assertion test:
 * the dark half must match the dark render from before the light sweep.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w800dp-h2400dp-xhdpi")
class LightSweepScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /**
     * Draws [content] twice, dark on the left and light on the right, each on its own page ground,
     * and writes the pair to `build/screenshots/light_sweep/<name>.png`.
     */
    private fun shoot(name: String, width: Dp = 360.dp, content: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            Row {
                listOf(true, false).forEach { dark ->
                    FlipcashTheme(darkTheme = dark) {
                        SharedTransitionLayout {
                            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                                Box(
                                    Modifier
                                        .width(width)
                                        .background(CodeTheme.colors.backgroundMain)
                                        .padding(16.dp),
                                ) { content() }
                            }
                        }
                    }
                }
            }
        }
        repeat(20) { composeRule.mainClock.advanceTimeByFrame() }
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val out = File("build/screenshots/light_sweep").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { bitmap.trimmed().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun Bitmap.trimmed(): Bitmap {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        var right = -1
        var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (pixels[y * width + x] ushr 24 == 0) continue
            if (x > right) right = x
            if (y > bottom) bottom = y
        }
        if (right < 0 || bottom < 0) return this
        return Bitmap.createBitmap(this, 0, 0, right + 1, bottom + 1)
    }

    private fun form(name: String, shell: NavBarShell, state: CreateGroupViewModel.State) = shoot(name, width = 400.dp) {
        CompositionLocalProvider(LocalNavBarShell provides shell) {
            Box(Modifier.height(900.dp)) {
                NewGroupFormContent(state = state, onBack = {}, onCreate = {}, onPickPicture = {})
            }
        }
    }

    @Test
    fun publicForm() = form(
        "tipping__new_group_public",
        NavBarShell.GroupMoney,
        CreateGroupViewModel.State(isPrivate = false, titleFieldState = TextFieldState("Road Trip")),
    )

    @Test
    fun privateFormBlank() = form(
        "tipping__new_group_private_blank",
        NavBarShell.GroupMoney,
        CreateGroupViewModel.State(isPrivate = true, titleFieldState = TextFieldState()),
    )

    @Test
    fun groupMoneyNamed() = form(
        "tipping__new_group_money_named",
        NavBarShell.GroupMoney,
        CreateGroupViewModel.State(isPrivate = true, titleFieldState = TextFieldState("Road Trip")),
    )

}
