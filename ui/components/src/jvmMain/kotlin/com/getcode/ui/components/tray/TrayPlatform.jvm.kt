package com.getcode.ui.components.tray

import androidx.compose.runtime.Composable

@Composable
internal actual fun TrayBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit

@Composable
internal actual fun rememberTrayReducesMotion(): Boolean = false

@Composable
internal actual fun rememberTrayScreenReaderOn(): Boolean = false
