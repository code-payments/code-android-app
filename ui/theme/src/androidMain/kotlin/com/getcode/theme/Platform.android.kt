package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.nativePaint
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

@Composable
actual fun currentScreenSizeDp(): ScreenSizeDp {
    val configuration = LocalConfiguration.current
    return ScreenSizeDp(configuration.screenWidthDp, configuration.screenHeightDp)
}

actual fun Paint.makeBlur(shadowBlurRadius: Float) {
    nativePaint.apply {
        maskFilter =
            android.graphics.BlurMaskFilter(
                shadowBlurRadius, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
}

internal actual object PlatformFonts {
    // One variable file; each entry pins its wght (and ital) so Android draws a true instance
    // rather than the file's default 400 or a fake bold.
    actual val roboto = FontFamily(
        listOf(FontStyle.Normal, FontStyle.Italic).flatMap { style ->
            RobotoWeights.map { weight ->
                Font(
                    resId = R.font.roboto_variable,
                    weight = weight,
                    style = style,
                    variationSettings = robotoVariation(weight, style),
                )
            }
        }
    )

    actual val robotoMono = FontFamily(
        Font(R.font.roboto_mono_variable, FontWeight.Light),
        Font(R.font.roboto_mono_variable, FontWeight.Normal),
        Font(R.font.roboto_mono_variable, FontWeight.Medium),
        Font(R.font.roboto_mono_variable, FontWeight.SemiBold)
    )
}
