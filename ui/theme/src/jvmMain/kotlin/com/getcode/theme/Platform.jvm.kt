package com.getcode.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.skiaPaint
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import org.jetbrains.skia.FilterBlurMode
import org.jetbrains.skia.MaskFilter

@Composable
actual fun currentScreenSizeDp(): ScreenSizeDp {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current.density
    return ScreenSizeDp((size.width / density).toInt(), (size.height / density).toInt())
}

actual fun Paint.makeBlur(shadowBlurRadius: Float) {
    // Skia's own radius-to-sigma conversion, which Android's BlurMaskFilter applies internally.
    val sigma = if (shadowBlurRadius > 0f) 0.57735f * shadowBlurRadius + 0.5f else 0f
    skiaPaint.maskFilter = MaskFilter.makeBlur(FilterBlurMode.NORMAL, sigma)
}

// The same font files Android packages from res/font, put on the classpath by this module's build.
private fun fontData(name: String): ByteArray =
    PlatformFonts::class.java.getResourceAsStream("/font/$name")!!.use { it.readBytes() }

private fun font(name: String, weight: FontWeight) = Font(
    identity = "$name-${weight.weight}",
    data = fontData(name),
    weight = weight,
)

internal actual object PlatformFonts {
    // Read once: every instance below is a variation of the same file.
    private val robotoData = fontData("roboto_variable.ttf")

    actual val roboto = FontFamily(
        listOf(FontStyle.Normal, FontStyle.Italic).flatMap { style ->
            RobotoWeights.map { weight ->
                Font(
                    identity = "roboto_variable.ttf-${weight.weight}-$style",
                    data = robotoData,
                    weight = weight,
                    style = style,
                    variationSettings = robotoVariation(weight, style),
                )
            }
        }
    )

    actual val robotoMono = FontFamily(
        font("roboto_mono_variable.ttf", FontWeight.Light),
        font("roboto_mono_variable.ttf", FontWeight.Normal),
        font("roboto_mono_variable.ttf", FontWeight.Medium),
        font("roboto_mono_variable.ttf", FontWeight.SemiBold),
    )
}
