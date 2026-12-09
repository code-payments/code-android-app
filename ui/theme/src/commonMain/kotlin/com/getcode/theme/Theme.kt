package com.getcode.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.material.Colors
import androidx.compose.material.LocalContentAlpha
import androidx.compose.material.LocalContentColor
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Shapes
import androidx.compose.material.TextFieldDefaults
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.material3.ColorScheme as Material3ColorScheme
import androidx.compose.material3.LocalContentColor as Material3LocalContentColor
import androidx.compose.material3.LocalTextStyle as Material3LocalTextStyle
import androidx.compose.material3.MaterialTheme as Material3Theme

internal const val LEGACY_BRAND =
    "The legacy purple brand palette has no iOS role. Use an iOS role, such as backgroundMain or fillControl."

/**
 * The scheme [DesignSystem] falls back to, for previews in modules that can't see the Flipcash
 * theme. The app draws with `FlipcashDarkColors`/`FlipcashLightColors`. The legacy Code values stay
 * where a slot had one; the slots added for the iOS roles carry their dark values.
 */
internal val CodeDefaultColorScheme = ColorScheme(
    isDark = true,
    backgroundMain = Brand,
    backgroundSecondary = Color(0xFF252526),
    backgroundRow = Color(0x0DFFFFFF),
    coverPlaceholder = Color(0xFF323234),
    fillSubtle = Color(0x14FFFFFF),
    fillControl = Color(0x1AFFFFFF),
    fillSelected = Color(0x33FFFFFF),
    surfaceContainerLow = Color(0x0DFFFFFF).compositeOver(Brand),
    surfaceContainer = Color(0x14FFFFFF).compositeOver(Brand),
    surfaceContainerHigh = Color(0x1AFFFFFF).compositeOver(Brand),
    surfaceContainerHighest = Color(0x33FFFFFF).compositeOver(Brand),
    action = White,
    textAction = Color.Black,
    actionDisabled = Color(0xFF1E1E1E),
    textActionDisabled = Color(0xFF4E4E4E),
    actionSecondary = Color(0x1AFFFFFF),
    textActionSecondaryDisabled = Color(0xFF181818),
    billPill = Gray50,
    onAction = White,
    unreadIndicator = BrandIndicator,
    indicatorSecondary = BrandIndicator.copy(alpha = 0.1f).compositeOver(Brand),
    badgeFocus = BadgeFocus,
    warning = Warning,
    warningSecondary = Color(0xFF30271D),
    textWarning = Warning,
    error = Error,
    textError = TextError,
    success = Success,
    textSuccess = Success,
    textMain = TextMain,
    textSecondary = TextSecondary,
    textTertiary = TextTertiary,
    textPlaceholder = TextTertiary,
    rowSeparator = White10,
    dividerVariant = White05,
    border = BrandLight,
    trackColor = BrandSlideToConfirm,
    toggleUncheckedTrackColor = BrandToggleUncheckedTrackColor,
    bannerSuccess = Brand,
    bannerInfo = Color(0xFF252526),
    bannerError = Error,
    bannerWarning = Warning,
    checkmarkBackground = White,
    reactionBoost = Color(0xFFFFC828),
    scrim = Black40,
    onBackground = White,
    surface = Brand,
    surfaceVariant = BrandDark,
    surfaceError = Error,
    onSurface = White,
    cashBill = CashBill,
    cashBillDecorColor = CashBillDecor,
    tipCard = Color.Black,
    betaIndicator = BetaIndicator,
    sentiment = SentimentColors(
        positive = Color(0xFF319C58),
        positiveSecondary = Color(0xFF113522),
        negative = Color(0xFFE42A2A),
        negativeSecondary = Color(0xFF3C2525),
    ),
    accessKey = CodeAccessKey,
    contactAvatar = CodeContactAvatar,
    chat = ChatColors(
        incomingBubble = Bubble(background = White10, border = Color.Transparent),
        outgoingBubble = Bubble(background = BrandDark, border = Color.Transparent),
        typingIndicator = TypingIndicator(
            background = White05,
            border = White05,
            dots = White20
        )
    ),
    brand = Brand,
    brandLight = BrandLight,
    brandSubtle = BrandSubtle,
    brandMuted = BrandMuted,
    brandDark = BrandDark,
    brandOverlay = BrandOverlay,
    brandContainer = Brand,
    secondary = BrandAccent,
    tertiary = BrandAccent,
)

/**
 * The root of the design system: provides [colorScheme] to [CodeTheme.colors] and, through the
 * Material 3 bridge, to every M3 component; [darkColorScheme] to [LocalDarkColorScheme];
 * [typography] and the dimensions to [CodeTheme].
 */
@Composable
fun DesignSystem(
    colorScheme: ColorScheme = CodeDefaultColorScheme,
    darkColorScheme: ColorScheme = if (colorScheme.isDark) colorScheme else CodeDefaultColorScheme,
    typography: CodeTypography = codeTypography,
    content: @Composable () -> Unit
) {
    val dimensions = calculateDimensions()

    ProvideColorScheme(colorScheme) {
        ProvideTypography(typography = typography) {
            ProvideDimens(dimensions = dimensions) {
                MaterialTheme(
                    colors = debugColors(darkTheme = colorScheme.isDark),
                    shapes = shapes,
                    typography = LocalCodeTypography.current.toMaterial()
                ) {
                    // setup after MDC theme to override defaults in theme
                    CompositionLocalProvider(
                        LocalTextSelectionColors provides textSelectionColors(CodeTheme.colors),
                        LocalContentColor provides CodeTheme.colors.textMain,
                        // Full opacity in both appearances, matching iOS; M2 would otherwise pick
                        // 0.87 from the content colour.
                        LocalContentAlpha provides 1f,
                        LocalDarkColorScheme provides darkColorScheme,
                    ) {
                        content()
                    }
                }
            }
        }
    }
}

object CodeTheme {
    val colors: ColorScheme
        @Composable get() = LocalCodeColors.current
    val dimens: Dimensions
        @Composable get() = LocalDimens.current
    val typography: CodeTypography
        @Composable get() = LocalCodeTypography.current
    val shapes: Shapes
        @Composable get() = MaterialTheme.shapes
}

/**
 * Every colour role the app draws with, for one appearance. Slot names follow iOS's roles; the
 * Android-only slots say so. Read through [CodeTheme.colors].
 */
@Stable
class ColorScheme(
    /** True for the dark appearance; picks the Material 3 base scheme the bridge starts from. */
    isDark: Boolean,
    backgroundMain: Color,
    backgroundSecondary: Color,
    backgroundRow: Color,
    coverPlaceholder: Color,
    fillSubtle: Color,
    fillControl: Color,
    fillSelected: Color,
    surfaceContainerLow: Color,
    surfaceContainer: Color,
    surfaceContainerHigh: Color,
    surfaceContainerHighest: Color,
    action: Color,
    textAction: Color,
    actionDisabled: Color,
    textActionDisabled: Color,
    actionSecondary: Color,
    textActionSecondaryDisabled: Color,
    billPill: Color,
    onAction: Color,
    unreadIndicator: Color,
    indicatorSecondary: Color,
    badgeFocus: Color,
    warning: Color,
    warningSecondary: Color,
    textWarning: Color,
    error: Color,
    textError: Color,
    success: Color,
    textSuccess: Color,
    textMain: Color,
    textSecondary: Color,
    textTertiary: Color,
    textPlaceholder: Color,
    rowSeparator: Color,
    dividerVariant: Color,
    border: Color,
    trackColor: Color,
    toggleUncheckedTrackColor: Color,
    bannerSuccess: Color,
    bannerInfo: Color,
    bannerError: Color,
    bannerWarning: Color,
    checkmarkBackground: Color,
    reactionBoost: Color,
    scrim: Color,
    onBackground: Color,
    surface: Color,
    surfaceVariant: Color,
    surfaceError: Color,
    onSurface: Color,
    cashBill: Color,
    cashBillDecorColor: Color,
    tipCard: Color,
    betaIndicator: Color,
    sentiment: SentimentColors,
    accessKey: GradientSpec,
    contactAvatar: GradientSpec,
    chat: ChatColors,
    brand: Color,
    brandLight: Color,
    brandSubtle: Color,
    brandMuted: Color,
    brandDark: Color,
    brandOverlay: Color,
    brandContainer: Color,
    secondary: Color,
    tertiary: Color,
) {
    /** True for the dark appearance. */
    var isDark by mutableStateOf(isDark)
        private set
    /** The screen background (iOS backgroundMain). */
    var backgroundMain by mutableStateOf(backgroundMain)
        private set
    /** A raised ground, such as a card or a dialog (iOS backgroundSecondary). */
    var backgroundSecondary by mutableStateOf(backgroundSecondary)
        private set
    /** A grouped row's or a card's translucent fill (iOS backgroundRow). */
    var backgroundRow by mutableStateOf(backgroundRow)
        private set
    /** The stand-in behind a cover image that has not loaded (iOS coverPlaceholder). */
    var coverPlaceholder by mutableStateOf(coverPlaceholder)
        private set
    /** The faintest translucent fill, such as a track (iOS fillSubtle). */
    var fillSubtle by mutableStateOf(fillSubtle)
        private set
    /** A control's translucent fill (iOS fillControl). */
    var fillControl by mutableStateOf(fillControl)
        private set
    /** A selected control's translucent fill (iOS fillSelected). */
    var fillSelected by mutableStateOf(fillSelected)
        private set
    /** [backgroundRow] flattened over [backgroundMain]: an opaque tonal surface, and M3's surfaceContainerLow. */
    var surfaceContainerLow by mutableStateOf(surfaceContainerLow)
        private set
    /** [fillSubtle] flattened over [backgroundMain]: an opaque tonal surface, and M3's surfaceContainer. */
    var surfaceContainer by mutableStateOf(surfaceContainer)
        private set
    /** [fillControl] flattened over [backgroundMain]: an opaque tonal surface, and M3's surfaceContainerHigh. */
    var surfaceContainerHigh by mutableStateOf(surfaceContainerHigh)
        private set
    /** [fillSelected] flattened over [backgroundMain]: an opaque tonal surface, and M3's surfaceContainerHighest. */
    var surfaceContainerHighest by mutableStateOf(surfaceContainerHighest)
        private set
    /** The primary button's fill (iOS action). Not the bill's pill gray, which is [billPill]. */
    var action by mutableStateOf(action)
        private set
    /** Text and icons on [action] (iOS textAction). */
    var textAction by mutableStateOf(textAction)
        private set
    /** A disabled dialog button's fill (iOS actionDisabled). */
    var actionDisabled by mutableStateOf(actionDisabled)
        private set
    /** Text on a disabled dialog button (iOS textActionDisabled). */
    var textActionDisabled by mutableStateOf(textActionDisabled)
        private set
    /** The subtle button's capsule (iOS actionSecondary). */
    var actionSecondary by mutableStateOf(actionSecondary)
        private set
    /** Text on a disabled subtle button (iOS textActionSecondaryDisabled). */
    var textActionSecondaryDisabled by mutableStateOf(textActionSecondaryDisabled)
        private set
    /** The gray behind the bill's pill buttons. Android-only; was `action` before the iOS names. */
    var billPill by mutableStateOf(billPill)
        private set
    /** Text and icons on [billPill]. Android-only: the text on [action] is [textAction]. */
    var onAction by mutableStateOf(onAction)
        private set
    /** The fill of an unread dot or count (iOS unreadIndicator). */
    var unreadIndicator by mutableStateOf(unreadIndicator)
        private set
    /** The ground of the chat row's Mark as Read/Unread swipe (iOS unreadIndicatorSecondary). One baked value in both appearances, as iOS ships it. */
    var indicatorSecondary by mutableStateOf(indicatorSecondary)
        private set
    /** Fill of a count badge that asks for attention, e.g. the unread count on jump-to-bottom (iOS badgeFocus). */
    var badgeFocus by mutableStateOf(badgeFocus)
        private set
    /** The warning accent (iOS warning). */
    var warning by mutableStateOf(warning)
        private set
    /** A warning's ground (iOS warningSecondary). */
    var warningSecondary by mutableStateOf(warningSecondary)
        private set
    /** Text and icons for a status that needs a look but isn't broken (iOS textWarning). */
    var textWarning by mutableStateOf(textWarning)
        private set
    /** The error accent. Android-only. */
    var error by mutableStateOf(error)
        private set
    /** Error text (iOS textError). */
    var textError by mutableStateOf(textError)
        private set
    /** The success accent (iOS success). */
    var success by mutableStateOf(success)
        private set
    /** Success text (iOS textSuccess). */
    var textSuccess by mutableStateOf(textSuccess)
        private set
    /** Primary text (iOS textMain). */
    var textMain by mutableStateOf(textMain)
        private set
    /** Secondary text (iOS textSecondary). */
    var textSecondary by mutableStateOf(textSecondary)
        private set
    /** A text field's placeholder. Android-only, and not iOS's textTertiary, which is [textPlaceholder]. */
    var textTertiary by mutableStateOf(textTertiary)
        private set
    /** Dimmed stand-in text, e.g. the untouched "$0" in amount entry (iOS textTertiary). */
    var textPlaceholder by mutableStateOf(textPlaceholder)
        private set
    /** The hairline between rows (iOS rowSeparator). */
    var rowSeparator by mutableStateOf(rowSeparator)
        private set
    /** A faint line. Android-only; carries [backgroundRow]'s value. */
    var dividerVariant by mutableStateOf(dividerVariant)
        private set
    /** An outline. Android-only; carries [rowSeparator]'s value. */
    var border by mutableStateOf(border)
        private set
    /** A track behind a thumb or a selection. Android-only; carries [fillSubtle]'s value. */
    var trackColor by mutableStateOf(trackColor)
        private set
    /** An unchecked toggle's track. Android-only. */
    var toggleUncheckedTrackColor by mutableStateOf(toggleUncheckedTrackColor)
        private set
    /** The success banner's ground (iOS bannerSuccess). */
    var bannerSuccess by mutableStateOf(bannerSuccess)
        private set
    /** The info banner's ground (iOS bannerInfo). */
    var bannerInfo by mutableStateOf(bannerInfo)
        private set
    /** The error banner's ground (iOS bannerError). */
    var bannerError by mutableStateOf(bannerError)
        private set
    /** The warning banner's ground. Android-only; carries [warning]'s value. */
    var bannerWarning by mutableStateOf(bannerWarning)
        private set
    /** The disc behind a checkmark (iOS checkmarkBackground). */
    var checkmarkBackground by mutableStateOf(checkmarkBackground)
        private set
    /** A boost reaction's accent (iOS reactionBoost). */
    var reactionBoost by mutableStateOf(reactionBoost)
        private set
    /** The dim behind a sheet or over the bill (iOS scrim). */
    var scrim by mutableStateOf(scrim)
        private set
    /** Content on [backgroundMain]. Android-only; carries [textMain]'s value. */
    var onBackground by mutableStateOf(onBackground)
        private set
    /** A surface. Android-only; carries [backgroundMain]'s value. */
    var surface by mutableStateOf(surface)
        private set
    /** A translucent surface. Android-only. */
    var surfaceVariant by mutableStateOf(surfaceVariant)
        private set
    /** An error surface. Android-only. */
    var surfaceError by mutableStateOf(surfaceError)
        private set
    /** Content on [surface]. Android-only; carries [textMain]'s value. */
    var onSurface by mutableStateOf(onSurface)
        private set
    /** The cash bill's body. Stays dark in both appearances. */
    var cashBillColor by mutableStateOf(cashBill)
        private set
    /** The cash bill's decoration. Stays dark in both appearances. */
    var cashBillDecorColor by mutableStateOf(cashBillDecorColor)
        private set
    /** The tip card's body. Stays dark in both appearances. */
    var tipCardColor by mutableStateOf(tipCard)
        private set
    /** The beta label. Android-only. */
    var betaIndicator by mutableStateOf(betaIndicator)
        private set
    /** Gain and loss colours (iOS Sentiment). */
    var sentiment by mutableStateOf(sentiment)
        private set
    /** The access key's gradient. */
    var accessKey by mutableStateOf(accessKey)
        private set
    /** A contact avatar's gradient. */
    var contactAvatar by mutableStateOf(contactAvatar)
        private set
    /** The chat transcript's colours. */
    var chat by mutableStateOf(chat)
        private set
    @Deprecated(LEGACY_BRAND)
    var brand by mutableStateOf(brand)
        private set
    @Deprecated(LEGACY_BRAND)
    var brandLight by mutableStateOf(brandLight)
        private set
    @Deprecated(LEGACY_BRAND)
    var brandSubtle by mutableStateOf(brandSubtle)
        private set
    @Deprecated(LEGACY_BRAND)
    var brandMuted by mutableStateOf(brandMuted)
        private set
    @Deprecated(LEGACY_BRAND)
    var brandDark by mutableStateOf(brandDark)
        private set
    @Deprecated(LEGACY_BRAND)
    var brandOverlay by mutableStateOf(brandOverlay)
        private set
    @Deprecated(LEGACY_BRAND)
    var brandContainer by mutableStateOf(brandContainer)
        private set
    @Deprecated(LEGACY_BRAND)
    var secondary by mutableStateOf(secondary)
        private set
    @Deprecated(LEGACY_BRAND)
    var tertiary by mutableStateOf(tertiary)
        private set

    /** Copies every slot of [other] into this scheme, so readers recompose only where a value changed. */
    @Suppress("DEPRECATION")
    fun update(other: ColorScheme) {
        isDark = other.isDark
        backgroundMain = other.backgroundMain
        backgroundSecondary = other.backgroundSecondary
        backgroundRow = other.backgroundRow
        coverPlaceholder = other.coverPlaceholder
        fillSubtle = other.fillSubtle
        fillControl = other.fillControl
        fillSelected = other.fillSelected
        surfaceContainerLow = other.surfaceContainerLow
        surfaceContainer = other.surfaceContainer
        surfaceContainerHigh = other.surfaceContainerHigh
        surfaceContainerHighest = other.surfaceContainerHighest
        action = other.action
        textAction = other.textAction
        actionDisabled = other.actionDisabled
        textActionDisabled = other.textActionDisabled
        actionSecondary = other.actionSecondary
        textActionSecondaryDisabled = other.textActionSecondaryDisabled
        billPill = other.billPill
        onAction = other.onAction
        unreadIndicator = other.unreadIndicator
        indicatorSecondary = other.indicatorSecondary
        badgeFocus = other.badgeFocus
        warning = other.warning
        warningSecondary = other.warningSecondary
        textWarning = other.textWarning
        error = other.error
        textError = other.textError
        success = other.success
        textSuccess = other.textSuccess
        textMain = other.textMain
        textSecondary = other.textSecondary
        textTertiary = other.textTertiary
        textPlaceholder = other.textPlaceholder
        rowSeparator = other.rowSeparator
        dividerVariant = other.dividerVariant
        border = other.border
        trackColor = other.trackColor
        toggleUncheckedTrackColor = other.toggleUncheckedTrackColor
        bannerSuccess = other.bannerSuccess
        bannerInfo = other.bannerInfo
        bannerError = other.bannerError
        bannerWarning = other.bannerWarning
        checkmarkBackground = other.checkmarkBackground
        reactionBoost = other.reactionBoost
        scrim = other.scrim
        onBackground = other.onBackground
        surface = other.surface
        surfaceVariant = other.surfaceVariant
        surfaceError = other.surfaceError
        onSurface = other.onSurface
        cashBillColor = other.cashBillColor
        cashBillDecorColor = other.cashBillDecorColor
        tipCardColor = other.tipCardColor
        betaIndicator = other.betaIndicator
        sentiment = other.sentiment
        accessKey = other.accessKey
        contactAvatar = other.contactAvatar
        chat = other.chat
        brand = other.brand
        brandLight = other.brandLight
        brandSubtle = other.brandSubtle
        brandMuted = other.brandMuted
        brandDark = other.brandDark
        brandOverlay = other.brandOverlay
        brandContainer = other.brandContainer
        secondary = other.secondary
        tertiary = other.tertiary
    }

    /** A new scheme holding the same values. */
    @Suppress("DEPRECATION")
    fun copy(): ColorScheme = ColorScheme(
        isDark = isDark,
        backgroundMain = backgroundMain,
        backgroundSecondary = backgroundSecondary,
        backgroundRow = backgroundRow,
        coverPlaceholder = coverPlaceholder,
        fillSubtle = fillSubtle,
        fillControl = fillControl,
        fillSelected = fillSelected,
        surfaceContainerLow = surfaceContainerLow,
        surfaceContainer = surfaceContainer,
        surfaceContainerHigh = surfaceContainerHigh,
        surfaceContainerHighest = surfaceContainerHighest,
        action = action,
        textAction = textAction,
        actionDisabled = actionDisabled,
        textActionDisabled = textActionDisabled,
        actionSecondary = actionSecondary,
        textActionSecondaryDisabled = textActionSecondaryDisabled,
        billPill = billPill,
        onAction = onAction,
        unreadIndicator = unreadIndicator,
        indicatorSecondary = indicatorSecondary,
        badgeFocus = badgeFocus,
        warning = warning,
        warningSecondary = warningSecondary,
        textWarning = textWarning,
        error = error,
        textError = textError,
        success = success,
        textSuccess = textSuccess,
        textMain = textMain,
        textSecondary = textSecondary,
        textTertiary = textTertiary,
        textPlaceholder = textPlaceholder,
        rowSeparator = rowSeparator,
        dividerVariant = dividerVariant,
        border = border,
        trackColor = trackColor,
        toggleUncheckedTrackColor = toggleUncheckedTrackColor,
        bannerSuccess = bannerSuccess,
        bannerInfo = bannerInfo,
        bannerError = bannerError,
        bannerWarning = bannerWarning,
        checkmarkBackground = checkmarkBackground,
        reactionBoost = reactionBoost,
        scrim = scrim,
        onBackground = onBackground,
        surface = surface,
        surfaceVariant = surfaceVariant,
        surfaceError = surfaceError,
        onSurface = onSurface,
        cashBill = cashBillColor,
        cashBillDecorColor = cashBillDecorColor,
        tipCard = tipCardColor,
        betaIndicator = betaIndicator,
        sentiment = sentiment,
        accessKey = accessKey,
        contactAvatar = contactAvatar,
        chat = chat,
        brand = brand,
        brandLight = brandLight,
        brandSubtle = brandSubtle,
        brandMuted = brandMuted,
        brandDark = brandDark,
        brandOverlay = brandOverlay,
        brandContainer = brandContainer,
        secondary = secondary,
        tertiary = tertiary,
    )
}


/**
 * Provides [colors] to [CodeTheme.colors] and, through the Material 3 bridge, to the M3 components
 * inside [content]. Wrapping a surface in it with the dark scheme keeps that surface dark in both
 * appearances.
 */
@Composable
fun ProvideColorScheme(
    colors: ColorScheme,
    content: @Composable () -> Unit
) {
    val colorPalette = remember { colors.copy() }
    colorPalette.update(colors)
    CompositionLocalProvider(LocalCodeColors provides colorPalette) {
        ProvideMaterial3Colors(colorPalette, content)
    }
}

/**
 * The Material 3 bridge: an M3 Expressive theme whose colour scheme comes from [colors], so M3
 * components never fall back to the baseline purple, and whose typography is the M3 type scale in
 * the bundled Roboto, so chrome takes M3 sizes. Its motion is [MotionScheme.expressive], which M3
 * components and [Material3Theme.motionScheme] readers animate with, and its shapes are
 * [material3Shapes]. The content colour of both Material libraries is
 * [ColorScheme.textMain], and the text selection colours are [textSelectionColors] for [colors]. The
 * indication and M3's text style are the ones from outside, which M3's theme would otherwise replace
 * with its ripple and `bodyLarge`; a text style that names no family takes the bundled Roboto.
 */
@Composable
private fun ProvideMaterial3Colors(
    colors: ColorScheme,
    content: @Composable () -> Unit,
) {
    val indication = LocalIndication.current
    val textStyle = withRobotoFallback(Material3LocalTextStyle.current)
    // M3's ColorScheme has no equals and LocalColorScheme is static, so a fresh instance on every
    // pass would recompose the whole subtree; rebuild it only when a slot it reads changes.
    val material3Colors by remember(colors) { derivedStateOf { colors.toMaterial3() } }
    MaterialExpressiveTheme(
        colorScheme = material3Colors,
        motionScheme = MotionScheme.expressive(),
        shapes = material3Shapes,
        typography = material3Typography,
    ) {
        CompositionLocalProvider(
            LocalIndication provides indication,
            // From this scheme, so a surface wrapped in the dark scheme gets a handle that shows on it.
            LocalTextSelectionColors provides textSelectionColors(colors),
            Material3LocalTextStyle provides textStyle,
            Material3LocalContentColor provides colors.textMain,
            LocalContentColor provides colors.textMain,
            content = content,
        )
    }
}

/**
 * The Material 3 colour scheme for this scheme, as the shared tokens' `m3Roles` map it. The
 * surfaceContainer roles take the opaque surfaceContainer slots. secondaryContainer, the selected
 * segment's, chip's and slider track's fill, takes [ColorScheme.fillSelected] (not yet in the
 * tokens). Roles nothing maps keep the M3 baseline for the appearance.
 */
fun ColorScheme.toMaterial3(): Material3ColorScheme {
    val ground = backgroundMain
    return if (isDark) {
        darkColorScheme(
            primary = action,
            onPrimary = textAction,
            background = ground,
            onBackground = textMain,
            surface = ground,
            onSurface = textMain,
            onSurfaceVariant = textSecondary,
            surfaceTint = Color.Transparent,
            outlineVariant = rowSeparator,
            secondaryContainer = fillSelected,
            onSecondaryContainer = textMain,
            scrim = scrim,
            surfaceContainerLow = surfaceContainerLow,
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceContainerHigh,
            surfaceContainerHighest = surfaceContainerHighest,
        )
    } else {
        lightColorScheme(
            primary = action,
            onPrimary = textAction,
            background = ground,
            onBackground = textMain,
            surface = ground,
            onSurface = textMain,
            onSurfaceVariant = textSecondary,
            surfaceTint = Color.Transparent,
            outlineVariant = rowSeparator,
            secondaryContainer = fillSelected,
            onSecondaryContainer = textMain,
            scrim = scrim,
            surfaceContainerLow = surfaceContainerLow,
            surfaceContainer = surfaceContainer,
            surfaceContainerHigh = surfaceContainerHigh,
            surfaceContainerHighest = surfaceContainerHighest,
        )
    }
}

val LocalCodeColors = staticCompositionLocalOf<ColorScheme> {
    error("No ColorPalette provided")
}

/**
 * The dark appearance's scheme, whichever appearance is showing. A surface in a module that can't
 * see the app's schemes and that stays dark in both appearances passes it to [ProvideColorScheme].
 */
val LocalDarkColorScheme = staticCompositionLocalOf { CodeDefaultColorScheme }

/**
 * A Material [Colors] implementation which sets all colors to [debugColor] to discourage usage of
 * [MaterialTheme.colors] in preference to [DesignSystem.colors].
 */
fun debugColors(
    darkTheme: Boolean = true,
    debugColor: Color = Color.Magenta
) = Colors(
    primary = debugColor,
    primaryVariant = debugColor,
    secondary = debugColor,
    secondaryVariant = debugColor,
    background = debugColor,
    surface = debugColor,
    error = debugColor,
    onPrimary = debugColor,
    onSecondary = debugColor,
    onBackground = debugColor,
    onSurface = debugColor,
    onError = debugColor,
    isLight = !darkTheme
)

/**
 * A text field's colours from the theme's slots: text and cursor in the main text colour, a
 * [ColorScheme.backgroundRow] fill and a [ColorScheme.border] outline.
 */
@Composable
fun inputColors(
    textColor: Color = CodeTheme.colors.textMain,
    disabledTextColor: Color = CodeTheme.colors.textMain,
    borderColor: Color = CodeTheme.colors.border,
    unfocusedBorderColor: Color = borderColor,
    backgroundColor: Color = CodeTheme.colors.backgroundRow,
    placeholderColor: Color = CodeTheme.colors.textSecondary,
    cursorColor: Color = CodeTheme.colors.textMain,
    errorBorderColor: Color = CodeTheme.colors.error,
) = TextFieldDefaults.outlinedTextFieldColors(
    textColor = textColor,
    disabledTextColor = disabledTextColor,
    backgroundColor = backgroundColor,
    placeholderColor = placeholderColor,
    focusedBorderColor = borderColor,
    unfocusedBorderColor = unfocusedBorderColor,
    cursorColor = cursorColor,
    errorBorderColor = errorBorderColor
)