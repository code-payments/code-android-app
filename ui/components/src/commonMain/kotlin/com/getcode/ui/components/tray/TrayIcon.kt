package com.getcode.ui.components.tray

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import com.getcode.util.resources.icons.CentralIcon
import org.jetbrains.compose.resources.painterResource

/** The large mark at a tray's top left. */
@Immutable
sealed interface TrayIcon {

    /**
     * A Central icon, drawn bare at [TrayMetrics.IconSize] in the tray's tint, from the 1.5 px set
     * where the glyph has one (iOS's `Image.trayIcon`): the 2 px set reads heavy at 64 dp.
     */
    data class Central(val icon: CentralIcon) : TrayIcon

    /** An image drawn as it is, such as a brand mark; [tinted] takes the tray's tint instead. */
    data class Image(val painter: Painter, val tinted: Boolean = false) : TrayIcon

    companion object {
        /** The mark a destructive or error tray shows: the exclamation circle. */
        val Destructive: TrayIcon = Central(CentralIcon.exclamationCircle)

        /** The mark a success tray shows: the circled check. */
        val Success: TrayIcon = Central(CentralIcon.circleCheck)
    }
}

/** [icon] at the icon size in [color], decorative: the title says what the tray is. */
@Composable
internal fun TrayIconView(icon: TrayIcon, color: Color, modifier: Modifier = Modifier) {
    when (icon) {
        is TrayIcon.Central -> Image(
            painter = painterResource(icon.icon.light ?: icon.icon.res),
            contentDescription = null,
            modifier = modifier.size(TrayMetrics.IconSize),
            colorFilter = ColorFilter.tint(color),
        )

        is TrayIcon.Image -> Image(
            painter = icon.painter,
            contentDescription = null,
            modifier = modifier.size(TrayMetrics.IconSize),
            colorFilter = if (icon.tinted) ColorFilter.tint(color) else null,
        )
    }
}
