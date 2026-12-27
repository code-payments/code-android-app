package com.flipcash.app.funding

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.getcode.manager.BottomBarAction
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonStyle

/**
 * A card row for a [com.getcode.manager.BottomBarManager] sheet: title, subtitle and a trailing
 * icon. The Add Money method picker is built from these, and so is any sheet that offers a choice
 * of money actions the same way.
 *
 * [darkIconRes] replaces [iconRes] when [CodeTheme.colors] is dark, for an untinted brand mark that
 * ships separate light- and dark-background variants.
 */
fun bottomBarCardAction(
    title: String,
    subtitle: String,
    @DrawableRes iconRes: Int,
    @DrawableRes darkIconRes: Int? = null,
    tintIcon: Boolean = true,
    testTag: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
): BottomBarAction = BottomBarAction(
    text = AnnotatedString(title),
    inlineContentMap = emptyMap(),
    testTag = testTag,
    enabled = enabled,
    onClick = onClick,
    content = {
        val disabled = if (enabled) null else FlipcashButtonDefaults.colors(FlipcashButtonStyle.Subtle).disabledContentColor
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = CodeTheme.typography.textMedium,
                color = disabled ?: CodeTheme.colors.textMain,
            )
            Text(
                text = subtitle,
                style = CodeTheme.typography.textSmall,
                color = disabled ?: CodeTheme.colors.textSecondary,
            )
        }
        if (tintIcon) {
            // Monochrome glyph (phantom, QR, reserves) — tint it the text colour and size it square.
            Icon(
                modifier = Modifier.size(32.dp),
                painter = painterResource(iconRes),
                tint = disabled ?: CodeTheme.colors.textMain,
                contentDescription = null,
            )
        } else {
            // Brand mark (Google Pay) — keep its own colours; constrain height, let width wrap.
            // The app's appearance comes from CodeTheme, not night resource qualifiers, so pick the
            // variant here.
            val markRes = darkIconRes?.takeIf { CodeTheme.colors.isDark } ?: iconRes
            Image(
                modifier = Modifier
                    .height(28.dp)
                    .semantics { drawableRes = markRes },
                painter = painterResource(markRes),
                contentDescription = null,
            )
        }
    },
)

/** The drawable a card's brand mark draws, so tests can tell the light and dark marks apart. */
internal val DrawableResKey = SemanticsPropertyKey<Int>("DrawableRes")
internal var SemanticsPropertyReceiver.drawableRes by DrawableResKey
