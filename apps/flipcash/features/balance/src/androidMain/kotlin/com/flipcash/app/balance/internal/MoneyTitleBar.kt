// kmp-audit: WalletScreenContent in commonMain takes this bar through its topBar slot.
package com.flipcash.app.balance.internal

import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import com.flipcash.app.core.AppRoute
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.rememberDynamicAccent
import com.getcode.ui.components.TabTopAppBar

/**
 * The Money tab's pinned bar (node 13729:744): the viewer's avatar at the end, which opens You. The
 * large "Money" title is the list's first row (WalletScreenContent), so it scrolls away while the
 * avatar stays. The Groups tab's bar is the same row, so switching tabs leaves the avatar where Add
 * was, at Add's 40dp: a ring in the wallpaper accent Add fills with, a gap, then the photo, so it
 * reads as a control.
 *
 * @param onProfileLongClick What a long press on the avatar does. The shell has no You tab, so the
 * avatar takes the You tab's long press, the account switcher. Null, which the app passes while the
 * switcher's gate is closed, makes a hold do nothing: no haptic, and it does not open You.
 */
@Composable
internal fun MoneyTitleBar(
    profileAvatar: @Composable () -> Unit,
    dispatchEvent: (WalletViewModel.Event) -> Unit,
    onProfileLongClick: (() -> Unit)? = null,
) {
    // The Groups tab's + (ChatsAddAction) fills with this accent and fallback.
    val (accent, _) = rememberDynamicAccent(
        fallbackAccent = CodeTheme.colors.badgeFocus,
        fallbackOnAccent = CodeTheme.colors.onAction,
    )
    TabTopAppBar(
        actions = {
            Box(
                modifier = Modifier
                    // Add's 48dp target, so the avatar takes the place Add has on the Groups tab
                    // and takes taps across all of it.
                    .size(MoneyAvatarTarget)
                    .clip(CircleShape)
                    // A null onLongClick would turn a hold into a slow tap that opens You, so a
                    // closed gate still takes the long press and drops it, with the haptic
                    // combinedClickable would otherwise fire turned off.
                    .combinedClickable(
                        onLongClick = onProfileLongClick ?: {},
                        hapticFeedbackEnabled = onProfileLongClick != null,
                        onClick = { dispatchEvent(WalletViewModel.Event.OpenScreen(AppRoute.Tabs.Menu)) },
                    )
                    .testTag("money_profile")
                    // The ring is drawn on Add's 40dp circle, inside the 48dp target.
                    .padding((MoneyAvatarTarget - MoneyAvatarOuter) / 2)
                    .border(MoneyAvatarRing, accent, CircleShape)
                    .padding(MoneyAvatarRing + MoneyAvatarGap)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                profileAvatar()
            }
        },
    )
}

private val MoneyAvatarTarget = 48.dp

// Add's circle: ring, gap and photo together (2 + 2 + 32 + 2 + 2).
private val MoneyAvatarOuter = 40.dp
private val MoneyAvatarRing = 2.dp
private val MoneyAvatarGap = 2.dp
