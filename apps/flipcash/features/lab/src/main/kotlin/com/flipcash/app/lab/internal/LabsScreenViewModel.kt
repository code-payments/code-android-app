package com.flipcash.app.lab.internal

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.NotificationsCardModel
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.core.R
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LabsScreenViewModel @Inject constructor(
    userFlags: UserFlagsCoordinator,
    private val featureFlagController: FeatureFlagController,
    private val toastController: SystemToastController,
    private val notificationsCard: NotificationsCardModel,
    private val accessKeyBackup: AccessKeyBackupCoordinator,
) : ViewModel() {

    val isStaff = userFlags.resolvedFlags.map { it.isStaff.effectiveValue }
        .stateIn(viewModelScope, started = SharingStarted.WhileSubscribed(5_000), initialValue = false)

    val betaOverride = featureFlagController.observeOverride()

    fun disableBetaFeatures() {
        featureFlagController.disableBetaFeatures()
        toastController.showToast(R.string.toast_betaOverrideDisabled)
    }

    /**
     * Debug action (spec B4): forgets the first-message ask, the first denial date and the card's
     * dismissal, and clears the card's live state so it follows the next resume without a relaunch.
     */
    fun resetPushPrompts() {
        viewModelScope.launch {
            notificationsCard.reset()
            toastController.showToast(R.string.toast_pushPromptsReset)
        }
    }

    /**
     * Debug action: puts the account back to owing an Access Key backup, as iOS's "Reset Access Key
     * Backup" does, so the prompt can be checked on a device. The prompt still waits for its
     * triggers; turning on the "treat as funded" flag and a foreground presents it.
     */
    fun resetAccessKeyBackup() {
        accessKeyBackup.resetForTesting()
        toastController.showToast(R.string.toast_accessKeyBackupReset)
    }
}
