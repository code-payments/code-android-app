package com.flipcash.app.menu.internal

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import com.getcode.ui.components.CircularIconButton
import com.getcode.ui.components.WithNotificationDot
import dev.chrisbanes.haze.HazeState

/**
 * The single trailing control the You tab and its profile card draw over their content: Settings on
 * the tab, Download on the card. It sits in an untitled [AppBarWithTitle] so it lands where every
 * other tab's trailing bar button does, and it frosts whatever is under it when given a [hazeState].
 * Given [onClose] (You drawn without the tab bar, under the Group Money shell), the bar leads with a
 * close, on the same glass when given a [hazeState]. [iconSize] overrides the button's own glyph size, for a Central glyph drawn at its iOS size.
 */
@Composable
internal fun ProfileBarButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    testTag: String? = null,
    showDot: Boolean = false,
    onClose: (() -> Unit)? = null,
    iconSize: Dp? = null,
) {
    AppBarWithTitle(
        modifier = modifier,
        onBackIconClicked = onClose,
        leadingDismiss = true,
        hazeState = hazeState,
        glassNavigation = true,
        endContent = {
            // A round button's corner is already empty, so the dot sits on it with no offset.
            WithNotificationDot(isShown = showDot, offset = DpOffset.Zero) {
                CircularIconButton(
                    modifier = AppBarDefaults.ControlFrame,
                    hazeState = hazeState,
                    onClick = onClick,
                    testTag = testTag,
                ) { size ->
                    Icon(
                        painter = painterResource(icon),
                        contentDescription = contentDescription,
                        tint = CodeTheme.colors.textMain,
                        modifier = Modifier.requiredSize(iconSize ?: size),
                    )
                }
            }
        },
    )
}
