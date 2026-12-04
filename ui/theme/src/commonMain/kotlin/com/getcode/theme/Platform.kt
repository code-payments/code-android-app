package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/** The current window's size in dp, as Android's `Configuration.screenWidthDp`/`screenHeightDp` report it. */
data class ScreenSizeDp(val widthDp: Int, val heightDp: Int)

@Composable
expect fun currentScreenSizeDp(): ScreenSizeDp

internal expect object PlatformFonts {
    /** The bundled variable Roboto, as true wght instances at 400, 500 and 600, upright and italic. */
    val roboto: FontFamily
    val robotoMono: FontFamily
}

/** The weights [PlatformFonts.roboto] carries; a request for any other weight resolves to the nearest. */
internal val RobotoWeights = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold)

/** The variation settings that make [weight] and [style] a real instance of the variable Roboto. */
internal fun robotoVariation(weight: FontWeight, style: FontStyle): FontVariation.Settings =
    when (style) {
        FontStyle.Italic -> FontVariation.Settings(
            FontVariation.weight(weight.weight),
            FontVariation.italic(1f),
        )
        else -> FontVariation.Settings(FontVariation.weight(weight.weight))
    }
