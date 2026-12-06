package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Which way the system bars' icons draw: light over a dark backdrop, dark over a light one. Each bar
 * takes the newest composed request that names it ([SystemBarIcons]); a bar nobody names follows the
 * app's appearance, [appIsDark]. The app's root owns one, provides it as [LocalSystemBarIcons] and
 * applies [lightStatusBarIcons] and [lightNavigationBarIcons] to the window.
 */
@Stable
class SystemBarIconsState(appIsDark: Boolean) {

    /** Whether the app draws in the dark appearance, which a bar nobody names follows. */
    var appIsDark: Boolean by mutableStateOf(appIsDark)

    private val requests = mutableStateListOf<SystemBarIconsRequest>()

    /** Whether the status bar's icons draw light. */
    val lightStatusBarIcons: Boolean
        get() = requests.lastOrNull { it.statusBar != null }?.statusBar ?: appIsDark

    /** Whether the navigation bar's icons draw light. */
    val lightNavigationBarIcons: Boolean
        get() = requests.lastOrNull { it.navigationBar != null }?.navigationBar ?: appIsDark

    internal fun add(request: SystemBarIconsRequest) {
        requests += request
    }

    internal fun remove(request: SystemBarIconsRequest) {
        requests -= request
    }
}

/** One composed request; its place in the list is when it was composed, its values can change. */
internal class SystemBarIconsRequest {
    var statusBar: Boolean? by mutableStateOf(null)
    var navigationBar: Boolean? by mutableStateOf(null)
}

/** The app's system-bar icon state; null outside the app's root (previews, tests, desktop). */
val LocalSystemBarIcons = staticCompositionLocalOf<SystemBarIconsState?> { null }

/**
 * Asks for light (true) or dark (false) icons on the status bar and the navigation bar while this
 * is composed, for the backdrop the screen draws under them. Null leaves that bar to what is
 * composed beneath. A later request wins; leaving composition withdraws it.
 */
@Composable
fun SystemBarIcons(
    lightStatusBarIcons: Boolean?,
    lightNavigationBarIcons: Boolean? = lightStatusBarIcons,
) {
    val state = LocalSystemBarIcons.current ?: return
    val request = remember(state) { SystemBarIconsRequest() }
    DisposableEffect(state, request) {
        state.add(request)
        onDispose { state.remove(request) }
    }
    SideEffect {
        request.statusBar = lightStatusBarIcons
        request.navigationBar = lightNavigationBarIcons
    }
}

/**
 * Light icons on both bars, for a full-screen surface that stays dark in both appearances (the
 * scanner, the photo viewer, the group card), whose colours come from `ProvideColorScheme` with
 * the dark scheme but whose bars belong to the window.
 */
@Composable
fun StayDarkSystemBars() = SystemBarIcons(lightStatusBarIcons = true)
