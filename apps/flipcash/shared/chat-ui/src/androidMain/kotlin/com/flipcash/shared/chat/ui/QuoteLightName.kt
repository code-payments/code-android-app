package com.flipcash.shared.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.flipcash.shared.chat.models.ChatQuote
import com.getcode.theme.CodeTheme
import com.getcode.ui.utils.readableOnDarkGround
import com.getcode.ui.utils.readableOnLightGround

/**
 * The quote's author colour darkened until it reads on a pale bubble, for [ChatQuotePanel]'s
 * `lightName`: iOS's `ComplementaryPalette.adaptiveNameColor` in the light appearance. Null in dark,
 * where [darkNameColor] is used.
 */
@Composable
internal fun ChatQuote.lightNameColor(): Color? {
    if (CodeTheme.colors.isDark) return null
    val stop = nameAccent ?: accent ?: return null
    return remember(stop) { stop.readableOnLightGround() }
}

/**
 * The quote's author colour lifted until it reads on the panel it is drawn on, for [ChatQuotePanel]'s
 * `darkName`. The panel's ground is its tonal fill in [ink] over [bubble] over the transcript, so a
 * dark sent bubble's blue is counted: the raw stop of a blue or purple author sits at under 2:1 there.
 * [bubble] is null for a panel with no bubble behind it. Null in light, where [lightNameColor] is used.
 */
@Composable
internal fun ChatQuote.darkNameColor(ink: Color, bubble: Color?): Color? {
    if (!CodeTheme.colors.isDark) return null
    val stop = nameAccent ?: accent ?: return null
    val transcript = CodeTheme.colors.backgroundMain
    val ground = MentionPill.fill(ink).compositeOver(bubble?.compositeOver(transcript) ?: transcript)
    return remember(stop, ground) { stop.readableOnDarkGround(ground) }
}
