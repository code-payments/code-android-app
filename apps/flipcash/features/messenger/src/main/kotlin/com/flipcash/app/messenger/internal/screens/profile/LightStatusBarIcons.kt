package com.flipcash.app.messenger.internal.screens.profile

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

/**
 * Keeps the status bar icons light inside a Material3 `ModalBottomSheet`.
 *
 * The sheet draws in its own dialog window, which does not inherit the activity's status bar
 * appearance and falls back to dark icons, near-invisible on the dark-only UI. Call from the
 * sheet's content so [LocalView] is the dialog's view. Mirrors what `ModalBottomSheetScene` does
 * for navigation-hosted sheets. Through `WindowInsetsControllerCompat`, so it holds on API 29 too.
 */
@Composable
internal fun LightStatusBarIcons() {
    val view = LocalView.current
    SideEffect {
        view.window()?.let { WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = false }
    }
}

/**
 * Draws the status bar's icons [light] (for a dark backdrop, such as a cover photo) or dark while
 * this is composed, and puts back what the window had when it leaves. Through
 * `WindowInsetsControllerCompat`, so it holds on API 29 too.
 */
@Composable
internal fun StatusBarIcons(light: Boolean) {
    val view = LocalView.current
    val window = remember(view) { view.window() } ?: return
    val controller = remember(window, view) { WindowCompat.getInsetsController(window, view) }
    DisposableEffect(controller) {
        val before = controller.isAppearanceLightStatusBars
        onDispose { controller.isAppearanceLightStatusBars = before }
    }
    SideEffect {
        // `isAppearanceLightStatusBars` asks for dark icons, for a light backdrop.
        controller.isAppearanceLightStatusBars = !light
    }
}

/** The window [this] view draws in: the nearest dialog's, else the activity's. */
private fun View.window(): Window? {
    var current: Any? = this
    while (current is View) {
        if (current is DialogWindowProvider) return current.window
        current = current.parent
    }
    return context.findActivity()?.window
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
