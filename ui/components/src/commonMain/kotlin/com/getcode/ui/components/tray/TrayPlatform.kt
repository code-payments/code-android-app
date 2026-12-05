package com.getcode.ui.components.tray

import androidx.compose.runtime.Composable

/** Runs [onBack] for system back and predictive back while [enabled]; nothing on desktop. */
@Composable
internal expect fun TrayBackHandler(enabled: Boolean, onBack: () -> Unit)

/** Whether motion is off (Android's animator duration scale at 0): the tray keeps its fades only. */
@Composable
internal expect fun rememberTrayReducesMotion(): Boolean

/** Whether a screen reader is exploring by touch (TalkBack on); never on desktop. */
@Composable
internal expect fun rememberTrayScreenReaderOn(): Boolean
