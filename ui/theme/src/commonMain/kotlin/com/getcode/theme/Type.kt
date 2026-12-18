package com.getcode.theme

import androidx.compose.material.Typography
import androidx.compose.material3.Typography as Material3Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

private val Roboto: FontFamily get() = PlatformFonts.roboto

private val RobotoMono: FontFamily get() = PlatformFonts.robotoMono

/** Tabular figures, so the digits of an amount hold still while it updates. */
private const val TabularFigures = "tnum"

/**
 * The content type roles, named and sized like iOS `AppFonts` and drawn in the bundled Roboto at
 * 400, 500 or 600. Android chrome (top app bars, sheets, menus, snackbars, M3 buttons) takes the
 * M3 type scale instead, which the Material 3 bridge provides.
 */
data class CodeTypography(
    val displayExtraLarge: TextStyle,
    val displayLarge: TextStyle,
    val displayMedium: TextStyle,
    val displayCompact: TextStyle,
    val displaySmall: TextStyle,
    val displayExtraSmall: TextStyle,
    val keyboard: TextStyle,
    val screenTitle: TextStyle,
    val screenTitleLarge: TextStyle,
    val textXL: TextStyle,
    val textMenu: TextStyle,
    val textLarge: TextStyle,
    val textMedium: TextStyle,
    val textSmall: TextStyle,
    val textMessage: TextStyle,
    val textBody: TextStyle,
    val textHeading: TextStyle,
    val caption: TextStyle,
    val accessKey: TextStyle,
    val linkMedium: TextStyle,
    val linkSmall: TextStyle,
)

/** Every role by its name, in declaration order. */
fun CodeTypography.roles(): List<Pair<String, TextStyle>> = listOf(
    "displayExtraLarge" to displayExtraLarge,
    "displayLarge" to displayLarge,
    "displayMedium" to displayMedium,
    "displayCompact" to displayCompact,
    "displaySmall" to displaySmall,
    "displayExtraSmall" to displayExtraSmall,
    "keyboard" to keyboard,
    "screenTitle" to screenTitle,
    "screenTitleLarge" to screenTitleLarge,
    "textXL" to textXL,
    "textMenu" to textMenu,
    "textLarge" to textLarge,
    "textMedium" to textMedium,
    "textSmall" to textSmall,
    "textMessage" to textMessage,
    "textBody" to textBody,
    "textHeading" to textHeading,
    "caption" to caption,
    "accessKey" to accessKey,
    "linkMedium" to linkMedium,
    "linkSmall" to linkSmall,
)

val LocalCodeTypography = staticCompositionLocalOf<CodeTypography> {
    error("No Type system provided")
}

@Composable
fun ProvideTypography(
    typography: CodeTypography,
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalCodeTypography provides typography, content = content)
}

// Line heights are about 1.25-1.3x the size; Roboto's own line is 1.17x. The four amount displays
// give theirs in em so a style shrunk to fit (AmountText, TextAutoSize) keeps the same ratio.
val codeTypography = CodeTypography(
    // iOS appDisplayExtraLarge.
    displayExtraLarge = TextStyle(
        fontFamily = Roboto,
        fontSize = 74.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 1.25.em,
        fontFeatureSettings = TabularFigures,
    ),
    // iOS appDisplayLarge.
    displayLarge = TextStyle(
        fontFamily = Roboto,
        fontSize = 55.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 1.25.em,
        fontFeatureSettings = TabularFigures,
    ),
    // iOS appDisplayMedium.
    displayMedium = TextStyle(
        fontFamily = Roboto,
        fontSize = 40.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 1.25.em,
        fontFeatureSettings = TabularFigures,
    ),
    // iOS appDisplayCompact.
    displayCompact = TextStyle(
        fontFamily = Roboto,
        fontSize = 30.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 1.25.em,
        fontFeatureSettings = TabularFigures,
    ),
    // iOS appDisplaySmall.
    displaySmall = TextStyle(
        fontFamily = Roboto,
        fontSize = 24.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 30.sp,
        fontFeatureSettings = TabularFigures,
    ),
    // iOS appDisplayXS.
    displayExtraSmall = TextStyle(
        fontFamily = Roboto,
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 26.sp,
        fontFeatureSettings = TabularFigures,
    ),
    // iOS appTitle.
    screenTitle = TextStyle(
        fontFamily = Roboto,
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 26.sp,
    ),
    // iOS appTitleLarge.
    screenTitleLarge = TextStyle(
        fontFamily = Roboto,
        fontSize = 33.05.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 41.sp,
    ),
    // iOS appTextXL.
    textXL = TextStyle(
        fontFamily = Roboto,
        fontSize = 22.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 28.sp,
    ),
    // iOS appTextMenu.
    textMenu = TextStyle(
        fontFamily = Roboto,
        fontSize = 22.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 28.sp,
    ),
    // iOS appTextLarge.
    textLarge = TextStyle(
        fontFamily = Roboto,
        fontSize = 20.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 26.sp,
    ),
    // iOS appTextMedium. Also M2's body1, the style unstyled M2 Text (the keypad digits) inherits.
    textMedium = TextStyle(
        fontFamily = Roboto,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 20.sp,
    ),
    // iOS appTextSmall.
    textSmall = TextStyle(
        fontFamily = Roboto,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 18.sp,
    ),
    // iOS appTextMessage.
    textMessage = TextStyle(
        fontFamily = Roboto,
        fontSize = 16.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 20.sp,
    ),
    // iOS appTextBody.
    textBody = TextStyle(
        fontFamily = Roboto,
        fontSize = 16.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 21.sp,
    ),
    // iOS appTextHeading.
    textHeading = TextStyle(
        fontFamily = Roboto,
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 16.sp,
    ),
    // iOS appTextCaption.
    caption = TextStyle(
        fontFamily = Roboto,
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium,
        lineHeight = 16.sp,
    ),
    // iOS appTextAccessKey.
    accessKey = TextStyle(
        fontFamily = Roboto,
        fontSize = 9.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 12.sp,
    ),
    // Android only.
    linkMedium = TextStyle(
        fontFamily = Roboto,
        fontSize = 16.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp,
        textDecoration = TextDecoration.Underline,
    ),
    // Android only.
    linkSmall = TextStyle(
        fontFamily = Roboto,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = 18.sp,
        textDecoration = TextDecoration.Underline,
    ),
    // iOS appKeyboard. Roboto's own line: the keys have a fixed height.
    keyboard = TextStyle(
        fontFamily = Roboto,
        fontSize = 30.sp,
        fontWeight = FontWeight.Normal,
        textAlign = TextAlign.Center,
    ),
)

internal fun CodeTypography.toMaterial(): Typography = Typography(
    h1 = displayMedium.bolded(),
    h3 = displaySmall,
    body1 = textMedium,
    body2 = textSmall,
    button = textMedium,
    subtitle1 = textLarge,
    subtitle2 = screenTitle,
    caption = caption
)

/**
 * The Material 3 type scale (sizes, weights and line heights unchanged) in the bundled Roboto, for
 * the chrome the Material 3 bridge themes. Content keeps reading [CodeTheme.typography].
 */
internal val material3Typography: Material3Typography by lazy {
    val baseline = Material3Typography()
    fun TextStyle.roboto() = copy(fontFamily = Roboto)
    baseline.copy(
        displayLarge = baseline.displayLarge.roboto(),
        displayMedium = baseline.displayMedium.roboto(),
        displaySmall = baseline.displaySmall.roboto(),
        headlineLarge = baseline.headlineLarge.roboto(),
        headlineMedium = baseline.headlineMedium.roboto(),
        headlineSmall = baseline.headlineSmall.roboto(),
        titleLarge = baseline.titleLarge.roboto(),
        titleMedium = baseline.titleMedium.roboto(),
        titleSmall = baseline.titleSmall.roboto(),
        bodyLarge = baseline.bodyLarge.roboto(),
        bodyMedium = baseline.bodyMedium.roboto(),
        bodySmall = baseline.bodySmall.roboto(),
        labelLarge = baseline.labelLarge.roboto(),
        labelMedium = baseline.labelMedium.roboto(),
        labelSmall = baseline.labelSmall.roboto(),
    )
}

/** [style] in the bundled Roboto when it names no family, so it never falls to the OEM's default. */
internal fun withRobotoFallback(style: TextStyle): TextStyle =
    if (style.fontFamily == null) style.copy(fontFamily = Roboto) else style

fun TextStyle.with(fontFamily: FontFamily? = this.fontFamily, weight: FontWeight? = this.fontWeight): TextStyle =
    copy(fontFamily = fontFamily, fontWeight = weight)

fun TextStyle.monospace(weight: FontWeight? = this.fontWeight) = with(RobotoMono, weight)

/** This style at 600, the heaviest weight the type system draws (iOS maps bold to semibold too). */
fun TextStyle.bolded() = with(weight = FontWeight.SemiBold)
