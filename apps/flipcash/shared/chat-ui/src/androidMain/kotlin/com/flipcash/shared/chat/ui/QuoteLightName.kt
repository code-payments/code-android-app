package com.flipcash.shared.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import com.flipcash.shared.chat.models.ChatQuote
import com.getcode.theme.CodeTheme
import com.getcode.ui.utils.readableOnLightGround

/**
 * The quote's author colour darkened until it reads on a pale bubble, for [ChatQuotePanel]'s
 * `lightName`: iOS's `ComplementaryPalette.adaptiveNameColor` in the light appearance. Null in dark,
 * where the palette's own stop is used.
 */
@Composable
internal fun ChatQuote.lightNameColor(): Color? {
    if (CodeTheme.colors.isDark) return null
    val stop = nameAccent ?: accent ?: return null
    return remember(stop) { stop.readableOnLightGround() }
}
