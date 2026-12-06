package com.getcode.ui.utils

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import com.getcode.theme.TextDropShadow

fun TextStyle.withDropShadow(
    color: Color = TextDropShadow,
    offset: Offset = Offset(4f, 4f),
    blurRadius: Float = 4f,
): TextStyle = copy(
    shadow = Shadow(
        color = color,
        offset = offset,
        blurRadius = blurRadius
    )
)