package com.flipcash.app.internal.ui.navigation

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.android.R
import com.flipcash.app.core.LocalUserManager
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.DisplayNameSource
import com.flipcash.app.core.userprofile.UpdateProfileStep
import com.flipcash.app.core.navigation.DeeplinkAction
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.core.navigation.homeRoute
import com.flipcash.app.core.navigation.launchRoute
import com.flipcash.app.core.extensions.navigateAll
import com.flipcash.app.core.extensions.resolveBackStack
import com.flipcash.app.router.LocalRouter
import com.flipcash.app.router.Router
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.featureflags.LocalFeatureFlags
import com.flipcash.app.login.groupMoneyNameRoute
import com.flipcash.services.user.AuthState
import com.flipcash.shared.chat.share.LocalPendingChatShares
import com.flipcash.shared.chat.share.PendingChatShares
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.utils.trace
import dev.theolm.rinku.DeepLink
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Composable
internal fun MainRoot(
    deepLink: () -> DeepLink?,
    onPendingAction: (DeeplinkAction) -> Unit = {},
) {
    val navigator = LocalCodeNavigator.current
    val userManager = LocalUserManager.current!!
    var showLoading by remember { mutableStateOf(false) }
    val router = LocalRouter.current!!
    var showLogo by remember { mutableStateOf(true) }
    val pendingShares = LocalPendingChatShares.current
    val featureFlags = LocalFeatureFlags.current
    val composedShell by rememberUpdatedState(LocalNavBarShell.current)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CodeTheme.colors.brand),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.65f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (showLogo) {
                    Image(
                        painter = painterResource(R.drawable.ic_flipcash_logo_w_name),
                        contentDescription = null,
                    )
                }
            }

            Spacer(modifier = Modifier.requiredHeight(CodeTheme.dimens.inset))
            val loadingAlpha by animateFloatAsState(
                if (showLoading) 1f else 0f,
                label = "loading visibility"
            )
            CodeCircularProgressIndicator(
                modifier = Modifier.graphicsLayer { alpha = loadingAlpha }
            )
        }
    }


    LaunchedEffect(userManager) {
        handleLaunchAuthStates(
            authStates = userManager.state.map { it.authState },
            onReady = { state ->
                // A launch by a share opens on the picker, so the share has to be known
                // before the first real route is chosen; waiting here keeps the Loading
                // screen up meanwhile.
                val shareRoute = pendingShares?.let { claimShareRoute(it) }
                // The bar's shell starts on Classic until the flag, override and staff
                // flows load, so the route also waits for the shell the stored values give:
                // a returning user never sees the other shell's tabs before their own.
                navigator.routeReadyLaunch(
                    expectedShell = { featureFlags.launchShell(userManager) },
                    composedShell = snapshotFlow { composedShell },
                    graph = {
                        buildNavGraphForLaunch(
                            state = state,
                            router = router,
                            deepLink = deepLink,
                            shareRoute = shareRoute,
                        )
                    },
                    onPendingAction = onPendingAction,
                )
                showLogo = false
            },
            onShowLoading = { showLoading = true },
            onOther = { state ->
                val graph = buildNavGraphForLaunch(state = state, router = router, deepLink = deepLink)
                graph?.let { navigator.applyLaunch(it, onPendingAction) }
                graph != null
            },
        )
    }
}

/** How long Authenticating lasts before the Loading screen shows its spinner. */
internal val LaunchLoadingDelay = 0.5.seconds

/**
 * Handles the auth states a launch passes through, one at a time. Authenticating shows the spinner
 * after [LaunchLoadingDelay] in its own coroutine, so a Ready that follows within that time is
 * routed at once instead of after the delay. The spinner can still show while Ready waits for the
 * shell, and is cancelled once a state has been routed. [onOther] returns whether it routed.
 */
internal suspend fun handleLaunchAuthStates(
    authStates: Flow<AuthState>,
    onReady: suspend (AuthState) -> Unit,
    onShowLoading: () -> Unit,
    onOther: suspend (AuthState) -> Boolean,
) = coroutineScope {
    var spinner: Job? = null
    authStates
        .distinctUntilChanged()
        .collect { state ->
            trace(
                tag = "AuthStateRouter",
                message = "Handling auth state change during app launch => $state",
                metadata = {
                    "state" to state
                }
            )
            when (state) {
                AuthState.Ready -> {
                    onReady(state)
                    spinner?.cancel()
                }
                AuthState.Authenticating -> {
                    spinner?.cancel()
                    spinner = launch {
                        delay(LaunchLoadingDelay)
                        onShowLoading()
                    }
                }
                else -> {
                    if (onOther(state)) spinner?.cancel()
                }
            }
        }
}

/**
 * Result of building the initial nav graph.
 *
 * [baseRoutes] are set via replaceAll (root backstack).
 * [deeplinkRoutes] are applied via navigateTo, which handles sheet wrapping
 * so deeplinks targeting screens inside sheets render correctly.
 */
internal data class LaunchNavGraph(
    val baseRoutes: List<NavKey>,
    val deeplinkRoutes: List<AppRoute> = emptyList(),
    val pendingAction: DeeplinkAction? = null,
) {
    /**
     * Predict the final backstack that [baseRoutes] + `navigateAll(deeplinkRoutes)` will produce.
     * Uses the shared [resolveBackStack] so it applies the same tab-switch resolution as
     * `navigateAll`, letting us compare against the current backstack and skip redundant
     * navigation.
     */
    fun resolvedBackStack(): List<NavKey> =
        resolveBackStack(baseRoutes, deeplinkRoutes)
}

/**
 * Returns true if [this] list starts with [prefix] (element-wise structural equality).
 * An exact match also returns true (prefix == full list).
 *
 * This lets us detect when the user has navigated *deeper* than the launch target
 * (e.g. opened a sheet, pushed a verification screen) so we don't blow away their
 * backstack on a harmless auth/flags re-emission.
 */
private fun List<NavKey>.startsWith(prefix: List<NavKey>): Boolean {
    if (size < prefix.size) return false
    return prefix.indices.all { i -> this[i]::class == prefix[i]::class }
}

/**
 * Routes a launch that reached [AuthState.Ready]: holds the Loading route until the bar draws the
 * shell [expectedShell] reads (see [awaitLaunchShell]), then builds the launch [graph] and applies it.
 */
internal suspend fun CodeNavigator.routeReadyLaunch(
    expectedShell: suspend () -> NavBarShell,
    composedShell: Flow<NavBarShell>,
    graph: () -> LaunchNavGraph?,
    onPendingAction: (DeeplinkAction) -> Unit,
    timeout: Duration = LaunchShellTimeout,
) {
    awaitLaunchShell(expectedShell(), composedShell, timeout)
    graph()?.let { applyLaunch(it, onPendingAction) }
}

/**
 * Puts [launch] on the backstack, unless the stack already matches or extends it: a harmless
 * auth/flags re-emission must not blow away screens the user has navigated into (e.g. a
 * verification code screen).
 */
internal fun CodeNavigator.applyLaunch(
    launch: LaunchNavGraph,
    onPendingAction: (DeeplinkAction) -> Unit,
) {
    if (!backStack.toList().startsWith(launch.resolvedBackStack())) {
        replaceAll(launch.baseRoutes)
        if (launch.deeplinkRoutes.isNotEmpty()) {
            navigateAll(launch.deeplinkRoutes)
        }
    }

    // Fire eagerly so the claim/login starts in parallel with the nav transition instead of
    // waiting for App.kt's LaunchedEffect to see a non-Loading route.
    if (launch.pendingAction != null) {
        onPendingAction(launch.pendingAction)
    }
}

/**
 * The screen a share from another app opens on, once it has finished arriving, or null when this
 * launch carries no share. Claims the share, so the root's own share handling doesn't push the
 * same screen a second time.
 */
private suspend fun claimShareRoute(shares: PendingChatShares): AppRoute? {
    // Bounded: a copy that never finishes must not leave the app on its splash screen.
    withTimeoutOrNull(ShareArrivalTimeout) { shares.incoming.first { !it } }
    shares.beginPresenting() ?: return null
    return AppRoute.Messaging.SharePicker
}

private val ShareArrivalTimeout = 3.seconds

/**
 * @param shareRoute the screen a share from another app opens on, which goes straight on top of the
 * start screen so it is the first one shown. Wins over a deeplink: the launch is the share.
 */
internal fun buildNavGraphForLaunch(
    state: AuthState,
    router: Router,
    deepLink: () -> DeepLink?,
    shareRoute: AppRoute? = null,
): LaunchNavGraph? {
    return when (state) {
        is AuthState.Onboarding -> when (state.resumePoint) {
            // An account created in the Group Money onboarding resumes at its name step, which
            // goes home with no permission steps.
            AuthState.ResumePoint.DisplayName if state.groupMoney ->
                LaunchNavGraph(listOf(groupMoneyNameRoute()))

            // Access key already seen; resume into display-name entry. On success it replaces
            // the stack with the permissions phase (see UpdateUserProfileFlowScreen target).
            AuthState.ResumePoint.DisplayName -> LaunchNavGraph(
                listOf(
                    AppRoute.UpdateUserProfile(
                        origin = AppRoute.OnboardingFlow(),
                        steps = listOf(UpdateProfileStep.Name(DisplayNameSource.Onboarding)),
                        target = AppRoute.OnboardingFlow(
                            phase = AppRoute.OnboardingFlow.Phase.Permissions,
                            skipContacts = true,
                        ),
                        allowBack = false,
                    )
                )
            )

            AuthState.ResumePoint.AccessKey ->
                LaunchNavGraph(listOf(AppRoute.OnboardingFlow(resumeAt = AppRoute.OnboardingFlow.ResumePoint.AccessKey)))
            AuthState.ResumePoint.AccessKeyThenPurchase ->
                LaunchNavGraph(listOf(AppRoute.OnboardingFlow(resumeAt = AppRoute.OnboardingFlow.ResumePoint.AccessKeyThenPurchase)))
            AuthState.ResumePoint.PostAccessKey ->
                LaunchNavGraph(listOf(AppRoute.OnboardingFlow(resumeAt = AppRoute.OnboardingFlow.ResumePoint.PostAccessKey)))
        }

        AuthState.Ready -> {
            val home = homeRoute
            val link = deepLink()
            if (shareRoute != null) {
                LaunchNavGraph(listOf(launchRoute, shareRoute))
            } else if (link != null) {
                when (val action = router.dispatch(link)) {
                    is DeeplinkAction.Navigate -> LaunchNavGraph(
                        baseRoutes = listOf(home),
                        deeplinkRoutes = action.routes,
                    )

                    // A token link opens as the wallet's expanded card — a pending action applied on
                    // top of the wallet home, which is already the launch base.
                    is DeeplinkAction.OpenToken,
                    is DeeplinkAction.OpenCashLink,
                    is DeeplinkAction.PresentTipCard,
                    is DeeplinkAction.OpenExternally,
                    is DeeplinkAction.Login -> LaunchNavGraph(
                        baseRoutes = listOf(home),
                        pendingAction = action,
                    )

                    // A link that resolves to nothing is a plain launch.
                    else -> LaunchNavGraph(listOf(launchRoute))
                }
            } else {
                LaunchNavGraph(listOf(launchRoute))
            }
        }

        AuthState.LoggedOut -> {
            val link = deepLink()
            if (link != null) {
                when (val action = router.dispatch(link)) {
                    is DeeplinkAction.Navigate -> LaunchNavGraph(action.routes)
                    else -> LaunchNavGraph(listOf(AppRoute.OnboardingFlow()))
                }
            } else {
                LaunchNavGraph(listOf(AppRoute.OnboardingFlow()))
            }
        }

        // Transient pre-resolution states — wait on the Loading screen. Navigating to login here
        // (ClearAll) would tear down MainRoot's auth observer before Ready arrives, stranding an
        // authenticated user on login. A genuine no-account resolves to LoggedOut (handled above).
        AuthState.Unknown,
        AuthState.Authenticating -> null
    }
}
