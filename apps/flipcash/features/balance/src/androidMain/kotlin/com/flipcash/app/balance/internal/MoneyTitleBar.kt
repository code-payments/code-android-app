// kmp-audit: WalletScreenContent in commonMain takes this bar through its topBar slot.
package com.flipcash.app.balance.internal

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
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.title_tabMoney
import androidx.compose.ui.unit.dp
import com.getcode.ui.components.LargeTitleTopAppBar
import androidx.compose.material3.TopAppBarScrollBehavior
import org.jetbrains.compose.resources.stringResource

/**
 * The Money tab's title bar (node 13729:744): a large "Money" that collapses as the tab scrolls
 * ([scrollBehavior], from WalletScreenContent), with the viewer's avatar at the end, which opens
 * You. The Groups tab draws its title through the same bar, so switching between the two tabs
 * leaves the title where it is.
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
    scrollBehavior: TopAppBarScrollBehavior? = null,
) {
    LargeTitleTopAppBar(
        title = stringResource(Res.string.title_tabMoney),
        scrollBehavior = scrollBehavior,
        titleTestTag = "money_title",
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
                    // The photo inside the target is M3's 32dp trailing avatar.
                    .padding((MoneyAvatarTarget - MoneyAvatarSize) / 2)
                    .clip(CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                profileAvatar()
            }
        },
    )
}

private val MoneyAvatarTarget = 48.dp
private val MoneyAvatarSize = 32.dp
