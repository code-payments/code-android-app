package com.flipcash.app.messenger.internal

import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.animation.LocalSharedTransitionScope
import com.getcode.theme.CodeTheme

/**
 * The app theme in the dark or the light appearance, on the screen's ground: what
 * `FlipcashPreview(showBackground = true)` draws, with the appearance chosen, so a screenshot test
 * can render both.
 */
@Composable
internal fun ScreenshotTheme(dark: Boolean, content: @Composable () -> Unit) {
    FlipcashTheme(darkTheme = dark) {
        SharedTransitionLayout {
            CompositionLocalProvider(LocalSharedTransitionScope provides this) {
                Box(Modifier.wrapContentSize().background(CodeTheme.colors.backgroundMain)) {
                    content()
                }
            }
        }
    }
}

/** [name] as it is, or with `_light` before its extension for the light appearance. */
internal fun appearanceName(name: String, dark: Boolean): String =
    if (dark) name else name.replace(".png", "_light.png")
