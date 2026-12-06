package com.flipcash.app.theme.internal

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.getcode.theme.BetaIndicator
import com.getcode.theme.BrandAccent
import com.getcode.theme.BrandDark
import com.getcode.theme.BrandMuted
import com.getcode.theme.BrandOverlay
import com.getcode.theme.Bubble
import com.getcode.theme.ChatColors
import com.getcode.theme.CodeTypography
import com.getcode.theme.ColorScheme
import com.getcode.theme.DesignSystem
import com.getcode.theme.Error
import com.getcode.theme.GradientSpec
import com.getcode.theme.Gray50
import com.getcode.theme.SentimentColors
import com.getcode.theme.TypingIndicator
import com.getcode.theme.White10
import com.getcode.theme.codeTypography

/**
 * Flipcash values that are not a role in either appearance: the legacy palette, the gradients and
 * the bill. The roles themselves live in [FlipcashDarkColors] and [FlipcashLightColors], whose
 * values come from flipcash-design's `tokens/design-tokens.json` (pinned in this module's tests).
 */
object Flipcash2ColorSpec {
    /** The dark appearance's ground, backgroundMain. */
    val primary = Color(0xFF121212)
    val primaryLight = Color(0xFF303031)
    val secondary = Color(115, 129, 121)
    val cashBill = Color(0xFF06450F)
    val accessKey = GradientSpec(
        background = Color.Black,
        colors = listOf(
            Color(0xFF1E1E1E),
            Color(0xFF2A2A2A),
            Color(0xFF3C3C3C),
            Color(0xFF5A5A5A),
            Color(0xFF808080),
            Color(0xFF959595),
            Color(0xFF4A4A4A),
            Color(0xFF303030),
        ),
        stops = listOf(0f, 0.15f, 0.30f, 0.45f, 0.60f, 0.72f, 0.85f, 1f),
        borderColor = null,
        borderWidth = 0f,
    )
    val contactAvatar = GradientSpec(
        background = Color.Black,
        colors = listOf(
            Color(0xFF414141),
            Color(0xFF202020)
        ),
        stops = listOf(0f, 1f)
    )

    /**
     * The transcript in the dark appearance: iOS chat v2's opaque received gray and blue sent tint,
     * with no bubble borders, and the rest of its `ChatStyle` palette from the shared tokens.
     */
    val chatColors = ChatColors(
        incomingBubble = Bubble(background = Color(0xFF232325), border = Color.Transparent),
        outgoingBubble = Bubble(background = Color(0x520A84FF), border = Color.Transparent),
        typingIndicator = TypingIndicator(
            background = Color(0xFF232325),
            border = Color.Transparent,
            dots = Color.White.copy(alpha = 0.30f),
        ),
        sentText = Color(0xFFE0F0FF),
        secondaryText = Color(0x99EBEBF5),
        accent = Color(0xFF0A84FF),
        accentTint = Color(0x290A84FF),
        accentRing = Color(0x800A84FF),
        quiet = Color(0x80FFFFFF),
        avatarStroke = Color(0x0DFFFFFF),
        replyIcon = Color(0x66FFFFFF),
        mentionText = Color(0xC4FFFFFF),
        cardFill = Color(0xFF1C1C1E),
        pillFill = Color(0x17FFFFFF),
    )

    /**
     * The transcript in the light appearance: iOS chat v2's opaque received gray and blue sent
     * tint, with no bubble borders. The typing row reads the received fill, and its dots are the
     * received text at 30%, as iOS draws them. The translucent fills take the system grey, and the
     * floating strips turn white. The app draws them from PR 16 on.
     */
    val lightChatColors = ChatColors(
        incomingBubble = Bubble(background = Color(0xFFE9E9EB), border = Color.Transparent),
        outgoingBubble = Bubble(background = Color(0x29007AFF), border = Color.Transparent),
        typingIndicator = TypingIndicator(
            background = Color(0xFFE9E9EB),
            border = Color.Transparent,
            dots = Color.Black.copy(alpha = 0.30f),
        ),
        sentText = Color(0xFF001A40),
        secondaryText = Color(0xCC3C3C43),
        accent = Color(0xFF0062CC),
        accentTint = Color(0x1A007AFF),
        accentRing = Color(0x80007AFF),
        quiet = Color(0x99000000),
        avatarStroke = Color(0x0D000000),
        replyIcon = Color(0x80000000),
        mentionText = Color(0xC4000000),
        cardFill = Color(0xFFF2F2F7),
        pillFill = Color(0x1F767680),
        wash = Color(0xFF787880),
        recess = Color(0xFF747480),
        stripSurface = Color.White,
        attachTint = Color(0xFFF2F2F7),
        alertTint = Color.White,
        alertRing = Color(0xCCFFFFFF),
        glassTint = Color(0x1F767680),
    )
}

/** Every Flipcash role in the dark appearance. Wrap a surface in it to keep the surface dark. */
val FlipcashDarkColors: ColorScheme = run {
    val ground = Color(0xFF121212)
    val textMain = Color.White
    val backgroundRow = Color(0x0DFFFFFF)
    val fillSubtle = Color(0x14FFFFFF)
    val rowSeparator = Color(0x1AFFFFFF)
    val warning = Color(0xFFFFA939)
    ColorScheme(
        isDark = true,
        backgroundMain = ground,
        backgroundSecondary = Color(0xFF252526),
        backgroundRow = backgroundRow,
        coverPlaceholder = Color(0xFF323234),
        fillSubtle = fillSubtle,
        fillControl = Color(0x1AFFFFFF),
        fillSelected = Color(0x33FFFFFF),
        surfaceContainerLow = Color(0xFF1E1E1E),
        surfaceContainer = Color(0xFF252525),
        surfaceContainerHigh = Color(0xFF2A2A2A),
        surfaceContainerHighest = Color(0xFF414141),
        action = Color.White,
        textAction = Color.Black,
        actionDisabled = Color(0xFF1E1E1E),
        textActionDisabled = Color(0xFF4E4E4E),
        actionSecondary = Color(0x1AFFFFFF),
        textActionSecondaryDisabled = Color(0xFF181818),
        billPill = Gray50,
        onAction = Color.White,
        unreadIndicator = Color(0xFF0A84FF),
        indicatorSecondary = Color(0xFF182431),
        badgeFocus = Color(0xFF0A84FF),
        warning = warning,
        warningSecondary = Color(0xFF30271D),
        textWarning = Color(0xFFFFF383),
        error = Error,
        textError = Color(0xFFFF8383),
        success = Color(0xFF1AC86A),
        textSuccess = Color(0xFF73EAA4),
        textMain = textMain,
        textSecondary = Color(0xFF7B7B7B),
        textTertiary = White10,
        textPlaceholder = Color(0xFF4E4E4E),
        rowSeparator = rowSeparator,
        dividerVariant = backgroundRow,
        border = rowSeparator,
        trackColor = fillSubtle,
        toggleUncheckedTrackColor = Color(0xFF666666),
        bannerSuccess = Color(0xFF252526),
        bannerInfo = Color(0xFF252526),
        bannerError = Color(0xFFBC3434),
        bannerWarning = warning,
        checkmarkBackground = Color.White,
        reactionBoost = Color(0xFFFFC828),
        scrim = Color(0x99000000),
        onBackground = textMain,
        surface = ground,
        surfaceVariant = Color.White.copy(alpha = 0.12f),
        surfaceError = Color(0x4AE75454),
        onSurface = textMain,
        cashBill = Flipcash2ColorSpec.cashBill,
        cashBillDecorColor = Color.White.copy(0.60f),
        tipCard = Color(0xFF2A2620),
        betaIndicator = BetaIndicator,
        sentiment = SentimentColors(
            positive = Color(0xFF319C58),
            positiveSecondary = Color(0xFF113522),
            negative = Color(0xFFE42A2A),
            negativeSecondary = Color(0xFF3C2525),
        ),
        accessKey = Flipcash2ColorSpec.accessKey,
        contactAvatar = Flipcash2ColorSpec.contactAvatar,
        chat = Flipcash2ColorSpec.chatColors,
        brand = ground,
        brandLight = Flipcash2ColorSpec.primaryLight,
        brandSubtle = Flipcash2ColorSpec.secondary,
        brandMuted = BrandMuted,
        brandDark = BrandDark,
        brandOverlay = BrandOverlay,
        brandContainer = ground,
        secondary = Flipcash2ColorSpec.secondary,
        tertiary = BrandAccent,
    )
}

/**
 * Every Flipcash role in the light appearance. The surfaces that stay dark (the bill, the tip card,
 * the access key) keep their dark values here too.
 */
val FlipcashLightColors: ColorScheme = run {
    val ground = Color.White
    val textMain = Color.Black
    val backgroundRow = Color(0x14747480)
    val fillSubtle = Color(0x1F767680)
    val fillControl = Color(0x29787880)
    val rowSeparator = Color(0x4A3C3C43)
    val textPlaceholder = Color(0xFFAAAAAE)
    val warning = Color(0xFFC26A00)
    ColorScheme(
        isDark = false,
        backgroundMain = ground,
        backgroundSecondary = Color(0xFFF2F2F7),
        backgroundRow = backgroundRow,
        coverPlaceholder = Color(0xFFE5E5EA),
        fillSubtle = fillSubtle,
        fillControl = fillControl,
        fillSelected = Color(0x33787880),
        surfaceContainerLow = Color(0xFFF4F4F5),
        surfaceContainer = Color(0xFFEFEFF0),
        surfaceContainerHigh = Color(0xFFE9E9EB),
        surfaceContainerHighest = Color(0xFFE4E4E6),
        action = Color.Black,
        textAction = Color.White,
        actionDisabled = Color(0xFFEFEFF0),
        textActionDisabled = Color(0xFFAAAAAE),
        actionSecondary = Color(0x29787880),
        textActionSecondaryDisabled = Color(0xFFF7F7F8),
        billPill = Gray50,
        onAction = Color.White,
        unreadIndicator = Color(0xFF007AFF),
        indicatorSecondary = Color(0xFF182431),
        badgeFocus = Color(0xFF007AFF),
        warning = warning,
        warningSecondary = Color(0xFFF8EDE0),
        textWarning = Color(0xFF826300),
        error = Error,
        textError = Color(0xFFC92A2A),
        success = Color(0xFF1AC86A),
        textSuccess = Color(0xFF0E7842),
        textMain = textMain,
        textSecondary = Color(0xFF606065),
        textTertiary = textPlaceholder,
        textPlaceholder = textPlaceholder,
        rowSeparator = rowSeparator,
        dividerVariant = backgroundRow,
        border = rowSeparator,
        trackColor = fillSubtle,
        toggleUncheckedTrackColor = Color(0xFF666666),
        bannerSuccess = Color(0xFFF2F2F7),
        bannerInfo = Color(0xFFF2F2F7),
        bannerError = Color(0xFFBC3434),
        bannerWarning = warning,
        checkmarkBackground = Color.Black,
        reactionBoost = Color(0xFF8F6200),
        scrim = Color(0x4D000000),
        onBackground = textMain,
        surface = ground,
        surfaceVariant = fillControl,
        surfaceError = Color(0x4AE75454),
        onSurface = textMain,
        cashBill = Flipcash2ColorSpec.cashBill,
        cashBillDecorColor = Color.White.copy(0.60f),
        tipCard = Color(0xFF2A2620),
        betaIndicator = BetaIndicator,
        sentiment = SentimentColors(
            positive = Color(0xFF0E7842),
            positiveSecondary = Color(0xFFE3EFE8),
            negative = Color(0xFFCC2424),
            negativeSecondary = Color(0xFFFAE9E9),
        ),
        accessKey = Flipcash2ColorSpec.accessKey,
        contactAvatar = Flipcash2ColorSpec.contactAvatar,
        chat = Flipcash2ColorSpec.lightChatColors,
        brand = ground,
        brandLight = Flipcash2ColorSpec.primaryLight,
        brandSubtle = Flipcash2ColorSpec.secondary,
        brandMuted = BrandMuted,
        brandDark = BrandDark,
        brandOverlay = BrandOverlay,
        brandContainer = ground,
        secondary = Flipcash2ColorSpec.secondary,
        tertiary = BrandAccent,
    )
}

/** Flipcash's content type roles: the design system's, which match iOS `AppFonts`. */
internal val FlipcashTypography: CodeTypography = codeTypography

/** The Flipcash design system in the dark or the light appearance. */
@Composable
internal fun Flipcash2DesignSystem(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    DesignSystem(
        colorScheme = if (darkTheme) FlipcashDarkColors else FlipcashLightColors,
        darkColorScheme = FlipcashDarkColors,
        typography = FlipcashTypography,
        content = content
    )
}
