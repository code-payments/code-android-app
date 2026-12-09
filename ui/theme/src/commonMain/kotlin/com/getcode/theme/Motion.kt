package com.getcode.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing

/**
 * M3's predictive back easing: maps a back gesture's linear progress so the response leads the
 * finger, as M3's own surfaces do. The in-window sheet and a tray's step scrub both read it.
 */
val PredictiveBackEasing: Easing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)
