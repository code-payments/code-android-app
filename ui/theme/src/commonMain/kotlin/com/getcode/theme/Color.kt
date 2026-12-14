package com.getcode.theme

import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

val Brand = Color(0xFF0F0C1F)
val BrandLight = Color(0xFF7379A0)
val BrandSubtle = Color(0xFF565C86)
val BrandMuted = Color(0xFF45464E)
val BrandDark = Color(0xFF1F1A34)
val BrandAction = Color(0xFF212121)
val BrandOverlay = Color(0xBF1E1E1E)
val BrandAccent = Color(0xFF443091)
val BrandIndicator = Color(0xFF31BB00)
// iOS unreadIndicator: the fill of a notification dot.
val UnreadDot = Color(0xFF0A84FF)
val BadgeFocus = Color(0xFF0A84FF)

// The fixed blue accent set (AccentRoles.Blue): drawn with device colours off, before API 31 and
// when a wallpaper palette can't be used. The corrected values sit beside the shipped `chat.*`
// tokens instead of replacing them.
/** The pinned light blue: glyph buttons, rings. */
internal val AccentBlueLight = Color(0xFF007AFF)
/** The pinned dark blue: glyph buttons, rings, the dark text button. */
internal val AccentBlueDark = Color(0xFF0A84FF)
/** The light text button's fill and the light own-pill count, deep enough for a white label. */
internal val AccentBlueLightDeep = Color(0xFF0062CC)
/** The dark own-pill count, lifted to read on its tint. */
internal val AccentBlueDarkPillCount = Color(0xFF409CFF)
/** The dark text button's label and the light sent-bubble ink. */
internal val AccentBlueInk = Color(0xFF001A40)
/** The dark sent-bubble ink. */
internal val AccentBlueDarkSentText = Color(0xFFE0F0FF)
val BrandSlideToConfirm = Color(0xFF11142A)
val BrandToggleUncheckedTrackColor = Color(0xFF201D2F)

val White = Color(0xffffffff)
val White50 = Color(0x80FFFFFF)
val White40 = Color(0x66FFFFFF)
val White10 = Color(0x1AFFFFFF)
val White20 = Color(0x33FFFFFF)
val White05 = Color(0x0CFFFFFF)
val White08 = Color(0x14FFFFFF)
val Black10 = Color(0x19000000)
val Black40 = Color(0x66000000)
val Black50 = Color(0x80000000)
val Transparent = Color(0x00FFFFFF)
val Gray50 = Color(0x803C3C3C)
val DashEffect = Color(0xFF303137)

val Alert = Color(0xFFFF8383)
val Info = Color(0xFF565C86)
val Warning = Color(0xFFf1ab1f)
val Success = Color(0xFF87D300)
val BannerSuccess = Color(0xFF0F5020)
val Error = Color(0xFFA42D2D)

val CashBill = Color(red = 44, green = 42, blue = 65)
val CashBillDecor = Color(0xFFA9A9B1)

val BetaIndicator = Color(0xFFFEF383)

val TextMain = White
val TextSecondary = White.copy(alpha = 0.5f)
val TextTertiary = BrandMuted
val TextError = Alert

val TopNotification = Color(0xFF4f49ce)
val TopNeutral = Color(0xFF747474)

/**
 * The text selection colours for [colors]: a handle in the main text colour, white in dark and black
 * in light, over the same lavender highlight in both, which reads behind either text colour.
 */
fun textSelectionColors(colors: ColorScheme): TextSelectionColors = TextSelectionColors(
    handleColor = colors.textMain,
    backgroundColor = BrandLight.copy(alpha = 0.4f)
)

val CodeAccessKey = GradientSpec(
    background = Brand,
    colors = listOf(
        Color(0xFF1A1A2E),
        Color(0xFF2D3748),
        Color(0xFF4A5568),
        Color(0xFF6B7A90),
    ),
    stops = listOf(0f, 0.3f, 0.6f, 1f)
)

val CodeContactAvatar = GradientSpec(
    background = Brand,
    colors = listOf(
        Color(0xFF4A5568),
        Color(0xFF6B7A90),
    ),
    stops = listOf(0f, 1f)
)

data class GradientSpec(
    val background: Color,
    val colors: List<Color>,
    val stops: List<Float>,
    val borderColor: Color? = null,
    val borderWidth: Float = 0f,
) {
    val colorsArray = colors.map { it.toArgb() }.toIntArray()
    val stopsArray = stops.toFloatArray()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GradientSpec) return false
        if (!colorsArray.contentEquals(other.colorsArray)) return false
        return stopsArray.contentEquals(other.stopsArray)
    }

    override fun hashCode(): Int {
        return 31 * colorsArray.contentHashCode() + stopsArray.contentHashCode()
    }
}

/** Gain and loss colours, iOS's `Sentiment` group. */
data class SentimentColors(
    /** A gain. */
    val positive: Color,
    /** A gain's ground. */
    val positiveSecondary: Color,
    /** A loss. */
    val negative: Color,
    /** A loss's ground. */
    val negativeSecondary: Color,
)

/**
 * The transcript's colours, iOS chat v2's `ChatStyle` palette. Each new role defaults to its dark
 * value from the shared tokens; the Flipcash schemes set both appearances.
 */
data class ChatColors(
    val incomingBubble: Bubble,
    val outgoingBubble: Bubble,
    val typingIndicator: TypingIndicator,
    /** Text on a sent bubble: the accent lifted most of the way to white (iOS `ChatStyle.sentText`). */
    val sentText: Color = Color(0xFFE0F0FF),
    /** Secondary transcript text: the money card's labels, a resting reaction count. */
    val secondaryText: Color = Color(0x99EBEBF5),
    /** The transcript's accent, for text and glyphs: the count of a reaction the viewer added. */
    val accent: Color = Color(0xFF0A84FF),
    /** The tint under a reaction the viewer added. */
    val accentTint: Color = Color(0x290A84FF),
    /** The ring around a reaction the viewer added. */
    val accentRing: Color = Color(0x800A84FF),
    /** Quiet transcript text and glyphs: the date separator, the add-reaction glyph. */
    val quiet: Color = Color(0x80FFFFFF),
    /** The hairline ring around a transcript avatar, so a dark photo still reads as a circle. */
    val avatarStroke: Color = Color(0x0DFFFFFF),
    /** The reply arrow a swiped row uncovers. */
    val replyIcon: Color = Color(0x66FFFFFF),
    /** An `@handle`'s text, the same on either sender's bubble. */
    val mentionText: Color = Color(0xC4FFFFFF),
    /** The money card's fill: neutral, so money reads the same under any accent. */
    val cardFill: Color = Color(0xFF1C1C1E),
    /** A reaction pill nobody here added. */
    val pillFill: Color = Color(0x17FFFFFF),
    /**
     * The base of a translucent chat fill, drawn at an alpha per appearance: white in dark, the
     * system grey #787880 in light. Read through `ChatStyle.wash`, never at full strength.
     */
    val wash: Color = Color.White,
    /**
     * The base of a recessed chat fill, a well cut into its surface: black in dark, the system grey
     * #747480 in light. Read through `ChatStyle.recess`, never at full strength.
     */
    val recess: Color = Color.Black,
    /** An opaque floating strip over the transcript: the quick-reaction strip, the skin-tone picker. */
    val stripSurface: Color = Color(0xFF303030),
    /** The attach panel's glass tint: a mid grey in dark, the raised grey in light. */
    val attachTint: Color = Color(0xFF48484A),
    /** The reaction alert's glass tint: a near-black grey in dark, white in light. */
    val alertTint: Color = Color(0xFF222224),
    /** The ring that parts overlapping alert avatars: black 60% in dark, white 80% in light. */
    val alertRing: Color = Color(0x99000000),
    /**
     * The tint of the chat's glass pills over the transcript (the read-only gate panel, the invite
     * sheet's composer): #1E1E1E at 46% in dark, the system grey at 12% in light.
     */
    val glassTint: Color = Color(0x751E1E1E),
)

data class TypingIndicator(
    val background: Color,
    val border: Color,
    val dots: Color,
)

data class Bubble(
    val background: Color,
    val border: Color,
) {
    val hasBorder: Boolean get() = border != Color.Transparent && border != Color.Unspecified
}