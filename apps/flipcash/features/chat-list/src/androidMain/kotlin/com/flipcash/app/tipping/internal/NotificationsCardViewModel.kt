package com.flipcash.app.tipping.internal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.events.PushEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.NotificationsCardCadence
import com.flipcash.app.core.backup.NotificationsCardModel
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Drives the "Notifications are off" card at the top of the Groups list (spec B4). The card shows
 * when notifications are off, the cadence is due, and the Access Key prompt is not holding push
 * asks (B5); the dates and the decision live in [NotificationsCardModel].
 */
@HiltViewModel
internal class NotificationsCardViewModel @Inject constructor(
    private val model: NotificationsCardModel,
    private val coordinator: AccessKeyBackupCoordinator,
    private val flags: FeatureFlagController,
    private val analytics: FlipcashAnalytics,
) : ViewModel() {

    private val notificationsEnabled = kotlinx.coroutines.flow.MutableStateFlow(true)

    init {
        viewModelScope.launch { model.load() }
        scheduleDueRefresh()
    }

    /**
     * The card judges against the last evaluation, so a card that comes due while the screen stays
     * open needs a refresh at that moment. The wait restarts whenever the dates change (a denial
     * seen, a dismissal, a resume) or the cadence flag flips, so a stale wait never fires.
     */
    private fun scheduleDueRefresh() {
        viewModelScope.launch {
            combine(model.state, notificationsEnabled, flags.observe(FeatureFlag.NotificationsCardTestCadence)) { state, enabled, testCadence ->
                if (enabled) null else model.millisUntilDue(cadence(testCadence), state)
            }.collectLatest { wait ->
                if (wait == null) return@collectLatest
                delay(wait)
                model.refresh()
            }
        }
    }

    private fun cadence(testCadence: Boolean) =
        if (testCadence) NotificationsCardCadence.Debug else NotificationsCardCadence.Standard

    val isVisible: StateFlow<Boolean> = combine(
        model.state,
        coordinator.state,
        notificationsEnabled,
        flags.observe(FeatureFlag.NotificationsCardTestCadence),
    ) { state, backup, enabled, testCadence ->
        model.isVisible(
            notificationsEnabled = enabled,
            allowsPushAsk = backup.allowsNotificationsCard,
            cadence = cadence(testCadence),
            state = state,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Re-checks the system setting. Call on every resume, since the user may have changed it in Settings. */
    fun onResumed(enabled: Boolean) {
        notificationsEnabled.value = enabled
        viewModelScope.launch { model.observe(enabled) }
    }

    fun onTapped() {
        analytics.track(PushEvents.barTapped())
    }

    fun dismiss() {
        analytics.track(PushEvents.barDismissed())
        viewModelScope.launch { model.dismiss() }
    }
}
