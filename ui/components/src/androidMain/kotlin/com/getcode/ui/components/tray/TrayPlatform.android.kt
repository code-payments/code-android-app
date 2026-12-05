package com.getcode.ui.components.tray

import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.getcode.ui.core.rememberAnimationScale

@Composable
internal actual fun TrayBackHandler(enabled: Boolean, onBack: () -> Unit) {
    // A predictive back gesture commits through the same callback.
    BackHandler(enabled = enabled, onBack = onBack)
}

@Composable
internal actual fun rememberTrayReducesMotion(): Boolean = rememberAnimationScale().value == 0f

@Composable
internal actual fun rememberTrayScreenReaderOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager?.addTouchExplorationStateChangeListener(listener)
        onDispose { manager?.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}
