package com.flipcash.app.backupkey.internal

import com.flipcash.app.accesskey.BaseAccessKeyViewModel
import com.flipcash.app.core.backup.AccessKeyBackupBarOwner
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupPromptModel
import com.flipcash.app.core.storage.MediaSaver
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.UserManager
import com.getcode.libs.qr.QRCodeGenerator
import com.getcode.opencode.managers.MnemonicManager
import com.getcode.util.resources.AndroidResourceHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.update
import javax.inject.Inject

/**
 * Renders the Access Key image for the blocking backup prompt and hands the prompt its state
 * machine. The image comes from [BaseAccessKeyViewModel], so the prompt saves the same picture
 * the Settings screen does.
 */
@HiltViewModel
internal class AccessKeyBackupPromptViewModel @Inject constructor(
    resources: AndroidResourceHelper,
    mnemonicManager: MnemonicManager,
    mediaSaver: MediaSaver,
    userManager: UserManager,
    qrCodeGenerator: QRCodeGenerator,
    dispatchers: DispatcherProvider,
    private val coordinator: AccessKeyBackupCoordinator,
    private val flags: FeatureFlagController,
) : BaseAccessKeyViewModel(
    resources,
    mnemonicManager,
    mediaSaver,
    userManager,
    qrCodeGenerator,
    dispatchers,
) {
    // The prompt hosts its own bars above everything, so its save error is drawn there.
    override val barOwner: String = AccessKeyBackupBarOwner

    /** One model per presentation of the prompt. */
    fun newModel(onCompleted: () -> Unit = {}): AccessKeyBackupPromptModel = AccessKeyBackupPromptModel(
        // The save reports its own failure through the existing save-error bar.
        writeImage = {
            if (flags.get(FeatureFlag.ForceAccessKeySaveFailure)) {
                // Labs switch for checking the save-error path on a device.
                showSaveError()
                false
            } else {
                saveBitmapToFile().getOrDefault(false)
            }
        },
        backedUp = coordinator::recordBackup,
        finished = {
            // Route first: the prompt lifts the moment the coordinator finishes it.
            onCompleted()
            coordinator.promptDidFinish()
        },
        // The coordinator records the backup before the success state, so a prompt that finds the
        // account backed up is the replacement for one that left during it.
        resumesSuccess = !coordinator.state.value.owesBackup,
    )

    /** Drops the rendered image once the prompt has left, so the key isn't kept in memory. */
    fun releaseImage() {
        uiFlow.update { it.copy(accessKeyBitmap = null, accessKeyCroppedBitmap = null) }
    }
}
