package com.getcode.theme

import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * The user's Material You (Monet) accent color, derived from their wallpaper / system theme.
 *
 * On Android 12+ (API 31) this reads the wallpaper-derived tonal palette and returns its
 * [accent] (`primary`) and [onAccent] (`onPrimary`), from the scheme that matches the app's
 * appearance (`CodeTheme.colors.isDark`): [dynamicLightColorScheme] in light, a deeper primary with a
 * light icon on it, and [dynamicDarkColorScheme] in dark, a pale primary with a dark icon.
 *
 * On API < 31 both fields fall back to [fallbackAccent] / [fallbackOnAccent].
 *
 * Usage:
 * ```
 * val (accent, onAccent) = rememberDynamicAccent(
 *     fallbackAccent = CodeTheme.colors.secondary,
 *     fallbackOnAccent = CodeTheme.colors.onAction,
 * )
 * Button(colors = ButtonDefaults.buttonColors(containerColor = accent)) {
 *     Text("Save", color = onAccent)
 * }
 * ```
 */
@Composable
fun rememberDynamicAccent(
    fallbackAccent: Color,
    fallbackOnAccent: Color = Color.White,
): DynamicAccent {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        return DynamicAccent(accent = fallbackAccent, onAccent = fallbackOnAccent)
    }
    val context = LocalContext.current
    val dark = CodeTheme.colors.isDark
    return remember(context, dark) {
        val scheme = if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        DynamicAccent(accent = scheme.primary, onAccent = scheme.onPrimary)
    }
}

/** A wallpaper-derived accent paired with the content color that reads on top of it. */
data class DynamicAccent(
    val accent: Color,
    val onAccent: Color,
)
