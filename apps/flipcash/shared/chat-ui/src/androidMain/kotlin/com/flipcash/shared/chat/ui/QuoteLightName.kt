package com.flipcash.shared.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.flipcash.shared.chat.models.ChatQuote
import com.getcode.theme.CodeTheme
import com.getcode.theme.accentRoles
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

/**
 * Every colour of a quote panel inside the viewer's own sent bubble: the accent roles for the inset
 * and the quoted text, and the author's own name and rule from [sentQuoteAuthorInk] on the panel's
 * real ground, `sentInset` over `sentFill` over the transcript.
 */
@Composable
internal fun ChatQuote.sentQuoteInks(): QuoteInks {
    val roles = CodeTheme.accentRoles
    val isDark = CodeTheme.colors.isDark
    val ground = roles.sentInset.compositeOver(roles.sentFill.compositeOver(CodeTheme.colors.backgroundMain))
    val fallback = CodeTheme.colors.tertiary
    val author = remember(nameAccent, accent, fallback, ground, isDark) {
        sentQuoteAuthorInk(nameStop = nameAccent, ruleStop = accent, fallback = fallback, ground = ground, isDark = isDark)
    }
    return QuoteInks(
        inset = roles.sentInset,
        snippet = roles.quoteSnippet,
        amount = roles.quoteAmount,
        token = roles.quoteToken,
        name = author.name,
        rule = author.rule,
    )
}

/** A quoted author's name and rule colours. */
internal data class QuoteAuthorInk(val name: Color, val rule: Color)

/**
 * A quoted author's name and rule in a sent bubble, from the author's palette stops: the name from the
 * middle stop [nameStop], the rule from the first stop [ruleStop], and [fallback] (the theme's
 * tertiary) for a stop the author has none of. Both keep their stop's hue.
 *
 * Light: the name stop darkened by [readableOnLightGround], and the rule takes the same colour, since
 * a raw stop all but vanishes on a pale inset (iOS). Dark: the name stop lifted to 4.5:1 against
 * [ground] and the rule stop lifted to 3:1, a stop that already holds its minimum staying as it is.
 * [ground] is the panel's opaque ground, which a caller composites first. In dark the minimum is held
 * by the colour as drawn: [readableOnDarkGround] stops on unrounded channels, and packing to 8-bit
 * sRGB can take a stop that just passed back under (4.502 to 4.482), so the lift runs again on the
 * packed colour until it holds.
 */
internal fun sentQuoteAuthorInk(
    nameStop: Color?,
    ruleStop: Color?,
    fallback: Color,
    ground: Color,
    isDark: Boolean,
): QuoteAuthorInk {
    val nameSource = nameStop ?: ruleStop ?: fallback
    return if (isDark) {
        QuoteAuthorInk(
            name = nameSource.heldOnDarkGround(ground, NAME_MINIMUM_CONTRAST),
            rule = (ruleStop ?: fallback).heldOnDarkGround(ground, RULE_MINIMUM_CONTRAST),
        )
    } else {
        val adapted = nameSource.readableOnLightGround()
        QuoteAuthorInk(name = adapted, rule = adapted)
    }
}

/**
 * [readableOnDarkGround] repeated on its own packed result until that result stops changing. A colour
 * that holds [minimum] as packed comes back from it unchanged, so a passing stop is drawn as it is;
 * a short one takes the same lift step again.
 */
private fun Color.heldOnDarkGround(ground: Color, minimum: Double): Color {
    var ink = readableOnDarkGround(ground, minimum)
    repeat(PACKED_LIFT_RETRIES) {
        val again = ink.readableOnDarkGround(ground, minimum)
        if (again == ink) return ink
        ink = again
    }
    return ink
}

/** WCAG's minimum for text, which the quoted name is. */
private const val NAME_MINIMUM_CONTRAST = 4.5

/** WCAG's minimum for a non-text mark, which the quote's rule is. */
private const val RULE_MINIMUM_CONTRAST = 3.0

/** Re-lifts after packing; one step has covered every two-byte ID on the spec's grounds. */
private const val PACKED_LIFT_RETRIES = 3
