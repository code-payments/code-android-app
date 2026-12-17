package com.flipcash.app.menu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import dev.chrisbanes.haze.HazeState
import androidx.hilt.navigation.compose.hiltViewModel
import com.flipcash.app.menu.internal.MenuScreenContent
import com.flipcash.app.menu.internal.MenuScreenViewModel
import com.getcode.navigation.core.LocalCodeNavigator
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * The version card's slot on You. The app fills it, since the card and its update and unlock
 * behaviour live in Settings' module. You calls it twice: inline as the page's last item
 * ([pinned] false) and floating over the page's foot ([pinned] true). The card draws in whichever
 * call matches its state and draws nothing in the other.
 */
typealias OwnProfileVersionCardSlot = @Composable (pinned: Boolean, hazeState: HazeState) -> Unit

/**
 * You, the viewer's own profile and the way into Settings.
 *
 * @param onClose Back's action, for You pushed over Money or opened from a link. Null draws no
 * Back, as the classic shell's You tab does.
 * @param versionCard the version card, filled by the app (see [OwnProfileVersionCardSlot]).
 */
@Composable
fun MenuScreen(
    onClose: (() -> Unit)? = null,
    versionCard: OwnProfileVersionCardSlot = { _, _ -> },
) {
    val viewModel = hiltViewModel<MenuScreenViewModel>()
    MenuScreenContent(viewModel, onBack = onClose, versionCard = versionCard)

    val navigator = LocalCodeNavigator.current

    LaunchedEffect(viewModel) {
        viewModel.eventFlow
            .filterIsInstance<MenuScreenViewModel.Event.OpenScreen>()
            .map { it.screen }
            .onEach { navigator.push(it) }
            .launchIn(this)
    }
}
