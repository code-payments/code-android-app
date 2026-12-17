// kmp-audit: WalletScreenContent in commonMain takes this bar through its topBar slot.
package com.flipcash.app.balance.internal

import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import com.flipcash.app.core.AppRoute
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.accentRoles
import com.getcode.ui.components.CircularIconButtonDefaults
import com.getcode.ui.components.TabTopAppBar

/**
 * The Money tab's pinned bar (node 13729:744): the viewer's avatar at the end, which opens You. The
 * large "Money" title is the list's first row (WalletScreenContent), so it scrolls away while the
 * avatar stays. The Groups tab's bar is the same row, so switching tabs leaves the avatar centred
 * where Add was: a 44dp ring in the accent Add fills with, a gap, then the 36dp photo,
 * matching Add's 44dp solid circle and iOS's 44pt bar slot.
 *
 * @param profileBadge Drawn over the ring's bottom-end, outside its clip so it can overhang the
 * ring (node 13729:744 no-photo variant). It takes no taps: tap and hold stay on the avatar.
 * @param onProfileLongClick What a long press on the avatar does. The shell has no You tab, so the
 * avatar takes the You tab's long press, the account switcher. Null, which the app passes while the
 * switcher's gate is closed, makes a hold do nothing: no haptic, and it does not open You.
 */
@Composable
internal fun MoneyTitleBar(
    profileAvatar: @Composable () -> Unit,
    dispatchEvent: (WalletViewModel.Event) -> Unit,
    onProfileLongClick: (() -> Unit)? = null,
    profileBadge: @Composable () -> Unit = {},
) {
    // The Groups tab's + (ChatsAddAction) fills with this colour.
    val accent = CodeTheme.accentRoles.container
    val ring = CodeTheme.dimens.thickBorder
    TabTopAppBar(
        actions = {
            Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    // Add's 48dp target, so the avatar takes the place Add has on the Groups tab
                    // and takes taps across all of it.
                    .size(LocalMinimumInteractiveComponentSize.current)
                    .clip(CircleShape)
                    // A null onLongClick would turn a hold into a slow tap that opens You, so a
                    // closed gate still takes the long press and drops it, with the haptic
                    // combinedClickable would otherwise fire turned off.
                    .combinedClickable(
                        onLongClick = onProfileLongClick ?: {},
                        hapticFeedbackEnabled = onProfileLongClick != null,
                        onClick = { dispatchEvent(WalletViewModel.Event.OpenScreen(AppRoute.Menu.OwnProfile)) },
                    )
                    .testTag("money_profile")
                    // Matches Add's 44dp circle and iOS's 44pt slot: 44dp outer ring (2dp ring +
                    // 2dp gap + 36dp photo), centred in the 48dp target.
                    .wrapContentSize()
                    .size(CircularIconButtonDefaults.ButtonSize + ring + MoneyAvatarGap)
                    .border(ring, accent, CircleShape)
                    .padding(ring + MoneyAvatarGap)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                profileAvatar()
            }
            // The badge's 20dp disc sits 28dp into the 44dp ring from its top-start, so it
            // overhangs the ring by 4dp at the end and bottom (iOS ProfilePhotoBadge.money).
            Box(
                modifier = Modifier
                    .size(CircularIconButtonDefaults.ButtonSize + ring + MoneyAvatarGap),
                contentAlignment = Alignment.TopStart,
            ) {
                Box(Modifier.offset(x = MoneyBadgeInset, y = MoneyBadgeInset)) { profileBadge() }
            }
            }
        },
    )
}

// Between the ring and the photo. The 44dp outer circle holds ring, gap and photo
// (2 + 2 + 36 + 2 + 2), optically matching Add's 40dp solid fill.
// The theme has no 2dp spacing step, so this stays a literal.
private val MoneyAvatarGap = 2.dp

// Offset of the Money badge's top-start from the ring's top-start: 44 - 20 + 4 overhang.
private val MoneyBadgeInset = 28.dp
