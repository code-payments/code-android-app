package com.flipcash.app.myaccount

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flipcash.app.core.android.VersionInfo
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.myaccount.internal.settings.VersionCard
import com.flipcash.app.myaccount.internal.settings.versionCardState
import com.flipcash.app.updates.LocalAppUpdater
import com.flipcash.app.updates.ReleaseStage
import com.flipcash.app.updates.ReleaseStageProvider
import com.flipcash.core.R
import com.flipcash.features.myaccount.BuildConfig
import com.flipcash.libs.coroutines.DispatcherProvider
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.toast.LocalFloatingToastHost
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Settings' version card, for You. You draws it twice: inline as its last item ([pinnedSlot]
 * false) and floating over its foot ([pinnedSlot] true). It draws in the slot that matches its
 * state, nothing in the other, with Settings' padding for each.
 *
 * Inline, the repeated tap unlocks beta features and then checks for an update, as it does in
 * Settings; pinned, it takes no taps.
 */
@Composable
fun OwnProfileVersionCard(
    pinnedSlot: Boolean,
    hazeState: HazeState,
    modifier: Modifier = Modifier,
) {
    val viewModel = hiltViewModel<OwnProfileVersionCardViewModel>()
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()
    val updater = LocalAppUpdater.current
    val update by updater.optionalUpdate.collectAsStateWithLifecycle()
    val downloaded by updater.updateDownloaded.collectAsStateWithLifecycle()
    val progress by updater.updateProgress.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    // As in Settings: the debug fake in AppUpdateModule stands in for a store build.
    val card = versionCardState(
        isDebug = BuildConfig.DEBUG && update == null,
        update = update,
        downloaded = downloaded,
        progress = progress,
    )
    if (card.pinned != pinnedSlot) return

    if (pinnedSlot) {
        val navBars = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        VersionCard(
            state = card,
            versionName = state.versionInfo.versionName,
            versionCode = state.versionInfo.versionCode,
            releaseTrack = state.releaseTrack,
            onClick = {},
            onUpdate = { scope.launch { updater.startOptionalUpdate() } },
            onRestart = updater::completeUpdate,
            hazeState = hazeState,
            modifier = modifier
                .fillMaxWidth()
                .padding(top = CodeTheme.dimens.grid.x3, bottom = 30.dp.coerceAtLeast(navBars))
                .padding(horizontal = 20.dp),
        )
    } else {
        VersionCard(
            state = card,
            versionName = state.versionInfo.versionName,
            versionCode = state.versionInfo.versionCode,
            releaseTrack = state.releaseTrack,
            onClick = { viewModel.dispatchEvent(OwnProfileVersionCardViewModel.Event.Tapped) },
            onUpdate = { scope.launch { updater.startOptionalUpdate() } },
            onRestart = updater::completeUpdate,
            modifier = modifier
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(top = CodeTheme.dimens.grid.x6, bottom = CodeTheme.dimens.grid.x3),
        )
    }

    val toasts = LocalFloatingToastHost.current
    LaunchedEffect(viewModel, toasts) {
        viewModel.eventFlow
            .filterIsInstance<OwnProfileVersionCardViewModel.Event.CheckForUpdate>()
            .onEach { updater.checkForUpdate() }
            .launchIn(this)
        if (toasts == null) return@LaunchedEffect
        viewModel.eventFlow
            .filterIsInstance<OwnProfileVersionCardViewModel.Event.ShowToast>()
            .onEach { event ->
                launch {
                    toasts.show(message = event.message, hugContent = true, passThrough = true, inPlace = true)
                }
            }
            .launchIn(this)
    }
}

/**
 * The version card's tap unlock and update check, as SettingsViewModel runs them, without Settings'
 * rows or its settingsViewed event.
 */
@HiltViewModel
internal class OwnProfileVersionCardViewModel @Inject constructor(
    private val featureFlags: FeatureFlagController,
    versionInfo: VersionInfo,
    releaseStageProvider: ReleaseStageProvider,
    private val resources: ResourceHelper,
    dispatchers: DispatcherProvider,
) : BaseViewModel<OwnProfileVersionCardViewModel.State, OwnProfileVersionCardViewModel.Event>(
    initialState = State(versionInfo = versionInfo),
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
) {
    internal data class State(
        val versionInfo: VersionInfo = VersionInfo(),
        val releaseTrack: String = "",
        val unlockedManually: Boolean = false,
        val tapCount: Int = 0,
    )

    internal sealed interface Event {
        data class OnUnlockedChanged(val manual: Boolean) : Event
        data class OnReleaseTrackDetermined(val track: String) : Event
        data object Tapped : Event
        data object CheckForUpdate : Event
        data class ShowToast(val message: String) : Event
    }

    init {
        featureFlags.observeOverride()
            .onEach { dispatchEvent(Event.OnUnlockedChanged(it)) }
            .launchIn(viewModelScope)

        viewModelScope.launch {
            val stage = releaseStageProvider.resolvedStage
            val label = when {
                BuildConfig.DEBUG -> "development"
                stage == null || stage == ReleaseStage.Production -> null
                else -> stage.name.lowercase()
            }
            dispatchEvent(Event.OnReleaseTrackDetermined(if (label != null) " • $label" else ""))
        }

        eventFlow
            .filterIsInstance<Event.Tapped>()
            .onEach {
                val state = stateFlow.value
                if (state.unlockedManually) {
                    if (state.tapCount - TAP_THRESHOLD > COUNTDOWN_START) {
                        dispatchEvent(Event.ShowToast(resources.getString(R.string.toast_betaOverrideAlready)))
                    }
                    return@onEach
                }
                val remaining = TAP_THRESHOLD - state.tapCount + 1
                when {
                    remaining <= 0 -> {
                        featureFlags.enableBetaFeatures()
                        dispatchEvent(Event.ShowToast(resources.getString(R.string.toast_betaOverrideEnabled)))
                    }
                    remaining <= COUNTDOWN_START -> dispatchEvent(
                        Event.ShowToast(
                            resources.getQuantityString(R.plurals.toast_betaOverrideCountdown, remaining, remaining),
                        ),
                    )
                }
            }.launchIn(viewModelScope)

        @OptIn(FlowPreview::class)
        eventFlow
            .filterIsInstance<Event.Tapped>()
            .debounce(UPDATE_CHECK_DEBOUNCE_MS)
            .onEach { dispatchEvent(Event.CheckForUpdate) }
            .launchIn(viewModelScope)
    }

    internal companion object {
        private const val UPDATE_CHECK_DEBOUNCE_MS = 500L
        private const val TAP_THRESHOLD = 6
        private const val COUNTDOWN_START = 3

        val updateStateForEvent: (Event) -> ((State) -> State) = { event ->
            when (event) {
                is Event.OnUnlockedChanged -> { state -> state.copy(unlockedManually = event.manual) }
                is Event.OnReleaseTrackDetermined -> { state -> state.copy(releaseTrack = event.track) }
                Event.Tapped -> { state -> state.copy(tapCount = state.tapCount + 1) }
                Event.CheckForUpdate, is Event.ShowToast -> { state -> state }
            }
        }
    }
}
