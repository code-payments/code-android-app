package com.flipcash.app.internal.ui

import android.content.ComponentCallbacks
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.LocalActivity
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.children
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalAccentRoles
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.rememberAccentRoles

/**
 * Draws edge to edge behind transparent status and navigation bars, each bar's icons light when
 * its flag is true (for a dark backdrop) and dark otherwise.
 */
internal fun ComponentActivity.applySystemBarsAppearance(
    lightStatusBarIcons: Boolean,
    lightNavigationBarIcons: Boolean = lightStatusBarIcons,
) {
    val apply = {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { lightStatusBarIcons },
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { lightNavigationBarIcons },
        )
        // An auto style asks the system to keep the navigation bar legible, which in 3-button
        // navigation draws a translucent scrim over the app; the icon appearance already carries it.
        window.isNavigationBarContrastEnforced = false
    }
    apply()
    val decor = window.decorView as ViewGroup
    val keeper = decor.children.filterIsInstance<LastAppliedSystemBars>().firstOrNull()
        ?: LastAppliedSystemBars(this).also(decor::addView)
    keeper.reapply = apply
}

/**
 * On a configuration change, `enableEdgeToEdge` runs the styles of its first call again, which are
 * MainActivity's launch appearance, and turns navigation bar contrast back on. This view is added
 * after the library's, so it hears the change after it and puts back what was applied last.
 */
private class LastAppliedSystemBars(context: Context) : View(context) {
    var reapply: () -> Unit = {}

    init {
        visibility = GONE
        setWillNotDraw(true)
    }

    override fun onConfigurationChanged(newConfig: Configuration?) = reapply()
}

/**
 * Whether the activity's configuration is dark. That is the system's appearance, except on API 31+
 * under a stored Light or Dark, which is then the app's night mode.
 */
internal val ComponentActivity.systemIsDark: Boolean
    get() = resources.configuration.isNight

/**
 * Whether the system's appearance is dark, whatever night mode this app has set. Below API 31 the
 * app sets none, so this is [systemIsDark].
 */
internal val ComponentActivity.osIsDark: Boolean
    get() = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        systemIsDark
    } else {
        applicationContext.systemAppearanceContext().resources.configuration.isNight
    }

/**
 * [osIsDark] as composition state: a change of the system's appearance recomposes the reader, also
 * while the app's night mode keeps the activity's configuration from changing.
 */
@Composable
internal fun isOsInDarkTheme(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return isSystemInDarkTheme()
    val application = LocalContext.current.applicationContext
    val system = remember(application) { application.systemAppearanceContext() }
    var changes by remember(system) { mutableIntStateOf(0) }
    DisposableEffect(system) {
        val callbacks = object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                changes++
            }

            @Deprecated("Required by ComponentCallbacks")
            override fun onLowMemory() = Unit
        }
        system.registerComponentCallbacks(callbacks)
        onDispose { system.unregisterComponentCallbacks(callbacks) }
    }
    return remember(system, LocalConfiguration.current, changes) { system.resources.configuration.isNight }
}

/**
 * A context whose configuration carries the system's night mode. From API 31 the app's night mode
 * replaces the night bits of every activity's and the application's resources; a window context
 * made from the application context keeps the system's.
 */
@RequiresApi(Build.VERSION_CODES.R)
private fun Context.systemAppearanceContext(): Context {
    val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        ?: return this
    return createDisplayContext(display)
        .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION, null)
}

private val Configuration.isNight: Boolean
    get() = uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

/**
 * The app's root theme: [FlipcashTheme] in [darkTheme], with the activity's system bars and window
 * background kept in step with it as the appearance changes in place.
 *
 * [deviceColors] is the stored "Use device colors" preference, passed through unread: the accent
 * resolver alone decides between the wallpaper palette and the fixed blue set, and every screen
 * reads the result as `CodeTheme.accentRoles`.
 */
@Composable
internal fun AppTheme(darkTheme: Boolean, deviceColors: Boolean, content: @Composable () -> Unit) {
    SystemBarsAppearance(isDark = darkTheme)
    FlipcashTheme(darkTheme = darkTheme) {
        val accentRoles = rememberAccentRoles(useDeviceColors = deviceColors)
        CompositionLocalProvider(LocalAccentRoles provides accentRoles) {
            WindowBackground()
            content()
        }
    }
}

/**
 * Paints the activity's window in the theme's backgroundMain once the app draws. The window starts
 * on the launch splash in the launch configuration's appearance, and a `uiMode` change doesn't
 * recreate the activity, so without this a frame the app leaves transparent (an IME resize, a
 * transition) would show the launch appearance's colour, and the splash mark before API 31.
 */
@Composable
private fun WindowBackground() {
    val activity = LocalActivity.current ?: return
    val color = CodeTheme.colors.backgroundMain.toArgb()
    LaunchedEffect(activity, color) {
        activity.window.setBackgroundDrawable(ColorDrawable(color))
    }
}

/**
 * Keeps the activity's system bars in step with [LocalSystemBarIcons], which MainActivity provides:
 * a bar no screen asks about follows [isDark], the app's appearance, and a full-screen surface that
 * stays dark asks for light icons with `StayDarkSystemBars`. [AppTheme] calls it once.
 */
@Composable
internal fun SystemBarsAppearance(isDark: Boolean) {
    val state = LocalSystemBarIcons.current ?: return
    SideEffect { state.appIsDark = isDark }
    val activity = LocalActivity.current as? ComponentActivity ?: return
    val status = state.lightStatusBarIcons
    val navigation = state.lightNavigationBarIcons
    LaunchedEffect(activity, status, navigation) {
        activity.applySystemBarsAppearance(status, navigation)
    }
}
