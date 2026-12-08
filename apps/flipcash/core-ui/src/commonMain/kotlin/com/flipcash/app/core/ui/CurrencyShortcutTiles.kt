package com.flipcash.app.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.flipcash.app.core.CurrencyShortcut
import com.getcode.theme.CodeTheme
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * One [TileButton] per [CurrencyShortcut], side by side in the order the entries list them: the
 * Create Your Own Currency and Currency Leaderboard tiles of the wallet's action grid and of the
 * Currencies screen. Each tile carries its [CurrencyShortcut.tileTag].
 */
@Composable
fun CurrencyShortcutTiles(
    onClick: (CurrencyShortcut) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        CurrencyShortcut.entries.forEach { shortcut ->
            TileButton(
                modifier = Modifier
                    .weight(1f)
                    .aspectRatio(1.45f)
                    .testTag(shortcut.tileTag),
                style = TileButtonStyle.Spread,
                text = stringResource(shortcut.title),
                icon = painterResource(shortcut.icon),
            ) {
                onClick(shortcut)
            }
        }
    }
}
