package com.flipcash.app.internal.ui.navigation

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.runtime.DisposableEffect
import com.flipcash.app.internal.toast.LocalAndroidSystemToastController
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import com.flipcash.app.core.backup.AccessKeyBackupBarOwner
import com.flipcash.app.core.extensions.returnToGroupsRoot
import com.flipcash.app.internal.ui.AppNavigationBarVisibility
import com.flipcash.app.internal.ui.accessKeyBackupSurface
import com.flipcash.app.internal.ui.rememberAppNavigationBarVisibility
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.toast.FloatingToastHost
import com.getcode.ui.components.toast.FloatingToastHostState
import com.getcode.ui.components.toast.LocalFloatingToastHost
import dev.chrisbanes.haze.HazeState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.Scene
import androidx.navigation3.scene.SinglePaneSceneStrategy
import com.flipcash.app.cardexpand.CardExpansionController
import com.flipcash.app.cardexpand.LocalCardExpansion
import com.flipcash.app.backupkey.AccessKeyBackupPrompt
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.LocalAccessKeyBackup
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.shared.chat.alerts.LocalReactionAlerts
import com.flipcash.shared.chat.alerts.ReactionAlertAction
import com.flipcash.shared.chat.alerts.ReactionAlertController
import com.flipcash.shared.chat.ui.ReactionAlertHost
import kotlinx.coroutines.flow.filterIsInstance
import com.flipcash.app.core.navigation.DeeplinkAction
import com.flipcash.app.core.navigation.LocalTabBarVisibility
import com.flipcash.app.core.navigation.NavBarButton
import com.flipcash.app.core.navigation.TabBarVisibilityController
import com.flipcash.app.core.navigation.destinationRoute
import com.flipcash.app.core.ui.transitions.CardExpandTransition
import com.flipcash.app.core.tokens.TokenInfoEntry
import com.flipcash.app.core.tokens.TokenInfoPresentation
import com.flipcash.app.internal.ui.AppBottomScrollEdge
import com.flipcash.app.internal.ui.AppNavigationBar
import com.flipcash.app.internal.ui.SearchMorph
import com.flipcash.app.search.PreloadSearch
import com.flipcash.app.internal.ui.navigation.decorators.rememberNavBillOverlayEntryDecorator
import com.flipcash.app.internal.ui.navigation.decorators.isBiometricsLocked
import com.flipcash.app.internal.ui.navigation.decorators.rememberNavBlockingOverlayEntryDecorator
import com.flipcash.app.internal.ui.navigation.decorators.rememberNavMessagingEntryDecorator
import com.flipcash.app.internal.ui.navigation.decorators.rememberNavTabBarInsetEntryDecorator
import com.getcode.navigation.AppNavHost
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.decorators.rememberRetainedEntryState
import com.getcode.navigation.results.NavResultStateRegistry
import com.getcode.navigation.scenes.FullscreenOverlaySceneStrategy
import com.getcode.navigation.scenes.ModalBottomSheetSceneStrategy
import com.getcode.ui.components.bars.BarManager
import com.getcode.ui.components.bars.BottomBarContainer
import com.getcode.ui.core.measured
import dev.theolm.rinku.DeepLink

/**
 * True when a scene key belongs to [AppRoute.Token.Info]. The transition scope only exposes the
 * scene's stringified content key (the [NavEntry] route itself is private), so match on its
 * `toString()` — the `Info(mint=…)` data-class form is unique to the currency-info route.
 */
private fun isTokenInfoKey(key: Any?): Boolean {
    val s = key?.toString() ?: return false
    // The bespoke fade-in-place card-expand transition is only for the wallet/balance presentation.
    // A drill-in push (TokenInfoPresentation.Push, e.g. from token discovery) is an ordinary stack push,
    // so let it fall through to the default horizontal slide (and slide-back on pop / predictive-pop).
    return s.startsWith("Info(") && s.contains("mint=") && pushedTokenInfoEntries.none { s.contains(it) }
}

/** The `entry=…` fragments of an [AppRoute.Token.Info] key whose entry is presented as a push. */
private val pushedTokenInfoEntries: List<String> =
    TokenInfoEntry.all
        .filter { it.presentation == TokenInfoPresentation.Push }
        .map { "entry=$it" }

/**
 * True when a scene key belongs to [AppRoute.Sheets.Give] (the give/cash screen, which is pushed
 * rather than presented as a sheet). Same stringified-key match as [isTokenInfoKey].
 */
private fun isGiveKey(key: Any?): Boolean =
    key?.toString()?.startsWith("Give(") == true

/**
 * Search, which fades over the screen it opens from while its field grows out of the nav bar's
 * search button (see SearchMorph), rather than sliding in. Same stringified-key match as
 * [isTokenInfoKey].
 */
private fun isSearchKey(key: Any?): Boolean =
    key?.toString() == AppRoute.Messaging.Search.toString()

@Composable
internal fun AppContent(
    codeNavigator: CodeNavigator,
    resultStateRegistry: NavResultStateRegistry,
    barManager: BarManager,
    cardExpansion: CardExpansionController,
    reactionAlerts: ReactionAlertController,
    accessKeyBackup: AccessKeyBackupCoordinator,
    deepLink: () -> DeepLink?,
    onPendingAction: (DeeplinkAction) -> Unit = {},
    canSwitchAccounts: Boolean = false,
) {
    val backupState by accessKeyBackup.state.collectAsStateWithLifecycle()
    val isBackupPresenting = backupState.isPresenting

    // The nav bar is a single persistent overlay at the app root (below), so tab switches stay
    // seamless — one instance, sliding selection pill, one haze source. It's a bottom OVERLAY over the
    // full-height nav content, so hiding it for a modal/bill never resizes the content. Space for it is
    // reserved PER ENTRY by NavTabBarInsetEntryDecorator (tab homes only), which keeps the inset stable
    // through a push instead of collapsing a global value mid-transition (which jumped the outgoing
    // screen).
    val hazeState = rememberHazeState()
    val tabBarHeight = remember { mutableStateOf(0.dp) }

    // Lets a tab home hide the bar without leaving its route — the You tab's tip card expands to
    // full screen in place, so there's no route change for the visibility rule below to notice.
    val tabBarVisibility = remember { TabBarVisibilityController() }
    val barVisibility = rememberAppNavigationBarVisibility(codeNavigator, tabBarVisibility, cardExpansion)
    val searchMorph = remember(codeNavigator) { SearchMorph(codeNavigator) }

    // The backup prompt reads the route and the modal state separately (spec A2, A3): in use it
    // waits for the Groups tab root with nothing drawn over it, while a foreground presents over any
    // restored route and waits only for a modal to close. The bill and bars are not routes, so the
    // visibility model, which already watches both, supplies them.
    LaunchedEffect(accessKeyBackup, codeNavigator.backStack, barVisibility) {
        snapshotFlow { accessKeyBackupSurface(codeNavigator.backStack, barVisibility.isOverlayUp) }
            .collect { surface ->
                accessKeyBackup.updateSurface(
                    isGroupsRootIdle = surface.isGroupsRootIdle,
                    hasOpenPresentation = surface.hasOpenPresentation,
                )
            }
    }
    // Where Scanner and You close back to under the Group Money shell, which has no tab for either.
    val offBarTabs = rememberOffBarTabs(codeNavigator)
    // Read through a State by the Money entry, which takes the You tab's long press under the
    // Group Money shell. The gate starts closed and opens once the flags load.
    val switchAccountsGate = rememberUpdatedState(canSwitchAccounts)
    // Loads what Search fetches over the network while Home is up, so Search, which the bar opens
    // from any tab, starts on loaded results rather than a spinner.
    PreloadSearch()

    // Toasts float with the bar, so they are hosted here rather than per screen: outside the haze
    // source, so their glass has the nav content to blur, and under the bar in z, so a toast can grow
    // out from behind it.
    val toasts = remember { FloatingToastHostState() }
    // The host draws above the nav content, so it must stand down while a sheet, the bill or a
    // bottom-bar prompt is up there rather than float over it and take its taps.
    LaunchedEffect(toasts, barVisibility) {
        snapshotFlow { barVisibility.coversToast }.collect { toasts.isCovered = it }
    }
    UpdateAvailableToast(navigator = codeNavigator, barVisibility = barVisibility, toasts = toasts)
    // Toasts raised from view models land on this host too, rather than as system toasts.
    val systemToasts = LocalAndroidSystemToastController.current
    DisposableEffect(systemToasts, toasts) {
        systemToasts?.attach(toasts)
        onDispose { systemToasts?.detach(toasts) }
    }

    // A reaction pill tapped outside its chat opens the chat at the message. One tapped inside the
    // open chat is handled by the chat screen, which scrolls and pulses instead.
    LaunchedEffect(reactionAlerts, codeNavigator) {
        reactionAlerts.actions
            .filterIsInstance<ReactionAlertAction.OpenChat>()
            .collect { action ->
                codeNavigator.push(
                    AppRoute.Messaging.Chat(
                        identifier = ChatIdentifier.ByChatId(action.chatId),
                        jumpToMessageId = action.messageId,
                    )
                )
            }
    }

    // A tab press replaces the whole back stack (tab-bar semantics — see AppNavigationBar), so every
    // tab home was destroyed and rebuilt on each switch: the wallet re-fetched its balances and the
    // chat list scrolled back to the top. Hold each tab home's ViewModels and scroll state outside the
    // back stack so a switch shows what the tab last had.
    val tabHomeKeys = remember {
        NavBarButton.entries.map { it.destinationRoute().toString() }.toSet()
    }
    val entryState = rememberRetainedEntryState { it in tabHomeKeys }

    // Leaving the tabs altogether — signing out — is where held state stops being the user's own. A
    // push keeps its tab home on the stack, so this fires on a replaceAll away from the tabs.
    LaunchedEffect(entryState, codeNavigator.backStack) {
        snapshotFlow {
            codeNavigator.backStack.any { it is AppRoute.Tabs }
        }.collect { onTabs -> if (!onTabs) entryState.releaseAll() }
    }

    // Card-expand (iOS #587): the wallet requests an expansion (via LocalCardExpansion); the detail is
    // drawn by CardExpandHost inside the wallet entry, driven by one progress scalar, so the deck stays
    // composed and reorganises behind it. See CardExpansionController / CurrencyInfoExpansion.
    // [cardExpansion] is owned by App so a `/token` deeplink — which is handled there, outside this
    // shell — can open a token as its expanded card instead of pushing a screen.
    CompositionLocalProvider(
        LocalCardExpansion provides cardExpansion,
        LocalTabBarVisibility provides tabBarVisibility,
        LocalFloatingToastHost provides toasts,
        LocalReactionAlerts provides reactionAlerts,
        LocalAccessKeyBackup provides accessKeyBackup,
    ) {
    Box(modifier = Modifier.fillMaxSize()) {
        // Mark the nav content as the haze source so the frosted bar blurs whatever scrolls beneath it.
        Box(modifier = Modifier.hazeSource(hazeState)) {
            AppNavHost(
                navigator = codeNavigator,
                resultStateRegistry = resultStateRegistry,
                entryState = entryState,
                decorators = listOf(
                    // First = outermost, and outermost draws last: a bottom bar message is a prompt
                    // that has to be answered, so it sits above everything the entry draws — the
                    // bill overlay and its scrim included (the tip card's own modal would otherwise
                    // cover the insufficient-balance prompt raised from it).
                    rememberNavMessagingEntryDecorator(codeNavigator.backStack, barManager),
                    // The bill draws above screen content but is skipped for sheet entries, so
                    // NavDisplay paints the sheet scene above the bill-bearing base entry — sheets
                    // open OVER the bill. See NavBillOverlayEntryDecorator.
                    rememberNavBillOverlayEntryDecorator(),
                    rememberNavBlockingOverlayEntryDecorator(),
                    // Inset-only: reserves LocalTabBarPadding per tab-home entry for the hoisted bar,
                    // so pushed/detail screens are not inset and the inset never collapses mid-push.
                    rememberNavTabBarInsetEntryDecorator(codeNavigator, tabBarHeight),
                ),
                sceneStrategies = listOf(
                    // The profile card is drawn over the share sheet it is opened from, which
                    // stays open beneath it.
                    FullscreenOverlaySceneStrategy(),
                    ModalBottomSheetSceneStrategy(
                        codeNavigator.resultStore
                    ) {
                        codeNavigator.backStack.getOrNull(
                            codeNavigator.backStack.lastIndex - 1
                        )
                    },
                    SinglePaneSceneStrategy(),
                ),
                // Navigation is tab-centric: a forward move that LANDS on a tab home is a tab switch
                // (replaceAll between tab homes) and crossfades; any other forward move is a push
                // into a detail screen and slides in. Pops always slide back out (a pop is always
                // leaving a detail). Sheets/overlays keep their own (no) transition.
                transitionSpec = {
                    val landsOnTab = codeNavigator.currentRouteKey is AppRoute.Tabs
                    when {
                        targetState is OverlayScene<*> || initialState is OverlayScene<*> ->
                            EnterTransition.None togetherWith ExitTransition.None
                        // Wallet card-expand: the wallet holds and fades in place (no slide) while the
                        // tapped card flies to the currency-info hero and the deck reorganises. See
                        // CardExpandTransition + TokenCardStack.
                        isTokenInfoKey(targetState.key) ->
                            CardExpandTransition.openEnter togetherWith CardExpandTransition.openExit
                        landsOnTab ->
                            // Outgoing tab stays at alpha 1 while the incoming opaque tab fades
                            // over it: SrcOver yields `t * incoming + (1 - t) * outgoing` (a true
                            // symmetric crossfade of both the Groups/Money title and +/avatar,
                            // matching iOS ShellTabSwitch's 300ms easeInOut without the (1 - t)^2
                            // washout of simultaneous fadeIn + fadeOut).
                            fadeIn(tween(300, easing = EaseInOut)) togetherWith
                                ExitTransition.KeepUntilTransitionsFinished
                        isSearchKey(targetState.key) ->
                            fadeIn(tween(300)) togetherWith fadeOut(tween(300))
                        else ->
                            slideInHorizontally(initialOffsetX = { it }) togetherWith
                                    slideOutHorizontally(targetOffsetX = { -it })
                    }
                },
                popTransitionSpec = {
                    when {
                        targetState is OverlayScene<*> || initialState is OverlayScene<*> ->
                            EnterTransition.None togetherWith ExitTransition.None
                        isTokenInfoKey(initialState.key) ->
                            CardExpandTransition.closeEnter togetherWith CardExpandTransition.closeExit
                        // Leaving the give screen is untransitioned. It pops once a bill has been
                        // presented, and the bill overlay + its scrim are drawn PER nav entry — so an
                        // animated pop would slide the outgoing entry's copy away while the incoming
                        // currency-info entry composes its own, reading as a flash behind the bill.
                        // Swapping in a single frame keeps the scrim continuously up.
                        isGiveKey(initialState.key) ->
                            EnterTransition.None togetherWith ExitTransition.None
                        isSearchKey(initialState.key) ->
                            fadeIn(tween(300)) togetherWith fadeOut(tween(300))
                        else ->
                            slideInHorizontally(initialOffsetX = { -it }) togetherWith
                                    slideOutHorizontally(targetOffsetX = { it })
                    }
                },
                predictivePopTransitionSpec = {
                    when {
                        targetState is OverlayScene<*> || initialState is OverlayScene<*> ->
                            EnterTransition.None togetherWith ExitTransition.None
                        // Seeked by the drag: gradual specs so the deck reassembles + card returns in step.
                        isTokenInfoKey(initialState.key) ->
                            CardExpandTransition.predictiveCloseEnter togetherWith
                                    CardExpandTransition.predictiveCloseExit
                        // Seeked by the drag, so the field shrinks back into the search button.
                        isSearchKey(initialState.key) ->
                            fadeIn() togetherWith fadeOut()
                        else ->
                            slideInHorizontally(initialOffsetX = { -it }) togetherWith
                                    slideOutHorizontally(targetOffsetX = { it })
                    }
                },
                onBack = { codeNavigator.navigateBack() },
                entryProvider = appEntryProvider(
                    resultStateRegistry = resultStateRegistry,
                    barManager = barManager,
                    deepLink = deepLink,
                    onPendingAction = onPendingAction,
                    searchMorph = searchMorph,
                    offBarTabs = offBarTabs,
                    canSwitchAccounts = { switchAccountsGate.value },
                ),
            )
        }

        // Over the nav content and under the toasts and the bar, which float above it. Left out with
        // the bar while the biometrics overlay is up.
        if (!isBiometricsLocked()) AppBottomScrollEdge(
            visibility = barVisibility,
            hazeState = hazeState,
            barHeight = { tabBarHeight.value },
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        // Composed before the bar, so the bar draws over a toast rising out of it.
        AppToastHost(
            hostState = toasts,
            barVisibility = barVisibility,
            barHeight = { tabBarHeight.value },
            hazeState = hazeState,
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        // Single persistent bottom overlay. Latch the tallest measured height so the reserved inset
        // stays stable when the bar hides for a modal/bill. Left out while the biometrics overlay is
        // up, which covers only the nav entries.
        if (!isBiometricsLocked()) AppNavigationBar(
            navigator = codeNavigator,
            // The bar fades itself out with the wallet's card expansion — and drops out of the tree at
            // the end of the fade, so an invisible bar can't be tapped. See AppNavigationBar.
            visibility = barVisibility,
            searchMorph = searchMorph,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .measured { if (it.height > tabBarHeight.value) tabBarHeight.value = it.height },
        )

        // The search button's glass growing into Search's field, over everything below it.
        searchMorph.Overlay()

        // Top of the app, over the status bar and the camera cutout, so it shows on any screen.
        ReactionAlertHost(controller = reactionAlerts, hazeState = hazeState)

        // The blocking Access Key backup prompt, over everything: it has no route, so nothing can
        // navigate past it, and it leaves only when the backup is recorded (spec A3). It hosts its
        // own bars (the save error, the screenshot confirmation) above itself. While it is up the
        // ordinary hosts, on every entry and nested sheet, show nothing: other bars wait in the
        // queue and show once it leaves.
        val showsBackupPrompt = isBackupPresenting && !isBiometricsLocked()
        DisposableEffect(showsBackupPrompt, barManager) {
            barManager.hold(if (showsBackupPrompt) AccessKeyBackupBarOwner else null)
            onDispose { barManager.hold(null) }
        }
        if (showsBackupPrompt) {
            // Completion lands on the Groups root before the overlay lifts, so the screen it
            // reveals is the root and not the chat it covered (spec A6).
            AccessKeyBackupPrompt(onCompleted = { codeNavigator.returnToGroupsRoot() })
            BottomBarContainer(remember(barManager) { barManager.scoped(AccessKeyBackupBarOwner) }) { }
        }

        // The expanded currency-info overlay is hosted INSIDE the wallet nav entry (see CardExpandHost),
        // not here — so a pushed Give/Convert/Withdraw naturally covers it (correct z-order) and the deck
        // reorganises behind it. The controller is provided app-root (above) so its fly-state survives the
        // wallet entry's own composition churn on push/pop.
    }
    }
}

/**
 * The root toast host. Over a visible navigation bar a toast rests a little above it; with no bar it
 * sits where the bar would, above the system navigation bar.
 */
@Composable
private fun AppToastHost(
    hostState: FloatingToastHostState,
    barVisibility: AppNavigationBarVisibility,
    barHeight: () -> Dp,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    val gap = CodeTheme.dimens.grid.x2
    val systemBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottom by animateDpAsState(
        targetValue = maxOf(
            if (barVisibility.isVisible) barHeight() + gap else systemBottom + CodeTheme.dimens.grid.x3,
            // A screen with a button pinned to the bottom asks for the toast to rest above it.
            hostState.bottomClearance.let { if (it > 0.dp) it + gap else 0.dp },
        ),
        label = "toastBottom",
    )
    FloatingToastHost(
        hostState = hostState,
        hazeState = hazeState,
        modifier = modifier.offset { IntOffset(0, -bottom.roundToPx()) },
    )
}
