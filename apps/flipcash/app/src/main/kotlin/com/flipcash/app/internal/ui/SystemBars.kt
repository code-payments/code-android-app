package com.flipcash.app.internal.ui

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Draws edge to edge behind transparent status and navigation bars whose icons read on an app drawn
 * in the dark appearance when [isDark] is true, and in the light one otherwise.
 */
internal fun ComponentActivity.applySystemBarsAppearance(isDark: Boolean) {
    val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { isDark }
    enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    // An auto style asks the system to keep the navigation bar legible, which in 3-button
    // navigation draws a translucent scrim over the app; the icon appearance already carries it.
    window.isNavigationBarContrastEnforced = false
}

/**
 * Keeps the activity's system bars in step with the app's appearance. Call it once, at the root of
 * the app's theme: a nested call inside a stay-dark surface would fight the root's.
 *
 * Known gap: in the light appearance (today only the debug Labs override) the full-screen stay-dark
 * surfaces (scanner, photo viewer, chat camera, group card) get dark bar icons. Following the system
 * appearance (redesign PR 16) needs a way for those surfaces to request light icons first.
 */
@Composable
internal fun SystemBarsAppearance(isDark: Boolean) {
    val activity = LocalActivity.current as? ComponentActivity ?: return
    LaunchedEffect(activity, isDark) {
        activity.applySystemBarsAppearance(isDark)
    }
}
