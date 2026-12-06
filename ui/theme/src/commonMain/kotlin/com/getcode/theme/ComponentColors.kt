package com.getcode.theme

import androidx.compose.ui.graphics.Color

// Colours one component draws that no slot carries, each keyed by appearance through
// [ColorScheme.isDark]. Most are iOS's private `Color(light:dark:)` extensions, under the iOS name.
// They live here because a literal may only live in `ui/theme`; a value two components share
// belongs in a slot and the shared tokens instead. Inside a stay-dark surface (a scheme from
// `LocalDarkColorScheme`) each resolves to its dark value.

/**
 * White in both appearances: a glyph or label on a saturated fill (the error red, a coloured
 * banner, an avatar's gradient) and a switch's thumb, which iOS draws `.white` in either.
 */
val ColorScheme.onAccent: Color
    get() = Color.White

/** The selected filter chip's fill: white 16% in dark, `#787880` 20% in light (iOS `chipSelectedFill`). */
val ColorScheme.chipSelectedFill: Color
    get() = if (isDark) Color.White.copy(alpha = 0.16f) else Color(0x33787880)

/** The chat composer's glass tint: white 3% in dark, black 3% in light (iOS `composerTint`). */
val ColorScheme.composerTint: Color
    get() = if (isDark) Color.White.copy(alpha = 0.03f) else Color.Black.copy(alpha = 0.03f)

/** The composer rim's top edge: white 18% in dark, black 18% in light (iOS `composerRimTop`). */
val ColorScheme.composerRimTop: Color
    get() = if (isDark) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.18f)

/** The composer rim's bottom edge: white 4% in dark, black 4% in light (iOS `composerRimBottom`). */
val ColorScheme.composerRimBottom: Color
    get() = if (isDark) Color.White.copy(alpha = 0.04f) else Color.Black.copy(alpha = 0.04f)

/**
 * What floating glass lifts the page colour toward: white in dark, the light fills' `#787880` in
 * light, so the glass reads as a raised grey rather than vanishing into a white page.
 */
val ColorScheme.glassLift: Color
    get() = if (isDark) Color.White else Color(0xFF787880)

/** The 1 dp rim around floating glass: white 8% in dark, the `#787880` 16% control fill in light. */
val ColorScheme.glassRim: Color
    get() = if (isDark) Color.White.copy(alpha = 0.08f) else Color(0x29787880)

/**
 * A hairline around a pill, such as a balance or a value-change label: white 20% in dark, Apple's
 * separator grey in light (iOS `appreciationOutline`).
 */
val ColorScheme.pillOutline: Color
    get() = if (isDark) Color.White.copy(alpha = 0.2f) else Color(0x4A3C3C43)

/** A loading placeholder's colour, drawn at a pulsing alpha: white in dark, `#787880` in light. */
val ColorScheme.shimmerBase: Color
    get() = if (isDark) Color.White else Color(0xFF787880)

/** The fill of onboarding's mock notification banner and switch row: `#2C2C2C` in dark, `#E9E9EB` in light. */
val ColorScheme.mockBannerFill: Color
    get() = if (isDark) Color(0xFF2C2C2C) else Color(0xFFE9E9EB)

/** The mock switch's dark parts (an unchecked track, a checked thumb): `#333333` in dark, `#E9E9EB` in light. */
val ColorScheme.mockSwitchTrack: Color
    get() = if (isDark) Color(0xFF333333) else Color(0xFFE9E9EB)

/** The mock switch's unchecked border: `#555555` in dark, `#AAAAAE` in light. */
val ColorScheme.mockSwitchBorder: Color
    get() = if (isDark) Color(0xFF555555) else Color(0xFFAAAAAE)

/** The mock switch's unchecked thumb: `#888888` in dark, `#8E8E93` in light. */
val ColorScheme.mockSwitchThumb: Color
    get() = if (isDark) Color(0xFF888888) else Color(0xFF8E8E93)

/** The mock banner's "now": white 50% in dark, black 55% in light, the least that reads at 4.5:1 (iOS `mockBannerTimestamp`). */
val ColorScheme.mockBannerTimestamp: Color
    get() = if (isDark) Color.White.copy(alpha = 0.5f) else Color.Black.copy(alpha = 0.55f)

/** A disabled switch's thumb: `#B2B9B5` 50% in dark, white in light. */
val ColorScheme.switchDisabledThumb: Color
    get() = if (isDark) Color(0x80B2B9B5) else Color.White

/** A disabled, checked switch's track and border: a dimmed success green for each ground. */
val ColorScheme.switchDisabledCheckedTrack: Color
    get() = if (isDark) Color(0xFF2A8A4B) else Color(0xFFA8EAC6)

/** An unchecked switch's border: white 15% in dark, the `#787880` 16% control fill in light. */
val ColorScheme.switchUncheckedBorder: Color
    get() = if (isDark) Color.White.copy(alpha = 0.15f) else Color(0x29787880)

/** Black 50% in both appearances: the ground of a pill laid over a photo or the bill. */
val ColorScheme.mediaOverlay: Color
    get() = Black50

/**
 * A pill's default ground on the page: black 50% in dark, the `#787880` 16% control fill in
 * light, where black 50% under white text would fall below 4.5:1. Over media, pass [mediaOverlay].
 */
val ColorScheme.pillGround: Color
    get() = if (isDark) Black50 else Color(0x29787880)

/** The text on [pillGround]: white in dark, black in light. */
val ColorScheme.onPillGround: Color
    get() = if (isDark) Color.White else Color.Black

/** The divider under a coloured top-bar banner's text: black 10% in both appearances. */
val ColorScheme.bannerDivider: Color
    get() = Black10

/** Black 50% in both appearances: a drop shadow under text drawn on an image. */
val TextDropShadow: Color = Color(0x80000000)

/** The pale disc behind an eight-bit anonymous avatar: art, the same in both appearances. */
val AnonymousAvatarDisc: Color = Color(0xFFE6F0FA)

/** The gold disc of the host badge on an avatar: art, the same in both appearances. */
val HostBadgeGold: Color = Color(0xFFE9C432)
