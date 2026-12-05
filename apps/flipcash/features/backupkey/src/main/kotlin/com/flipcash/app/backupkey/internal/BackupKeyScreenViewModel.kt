package com.flipcash.app.backupkey.internal

import com.flipcash.app.accesskey.BaseAccessKeyViewModel
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.backup.AccessKeyBackupMethod
import com.flipcash.app.core.storage.MediaSaver
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.UserManager
import com.getcode.libs.qr.QRCodeGenerator
import com.getcode.opencode.managers.MnemonicManager
import com.getcode.util.resources.AndroidResourceHelper
import com.getcode.view.LoadingSuccessState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

@HiltViewModel
internal class BackupKeyScreenViewModel @Inject constructor(
    resources: AndroidResourceHelper,
    mnemonicManager: MnemonicManager,
    mediaSaver: MediaSaver,
    userManager: UserManager,
    qrCodeGenerator: QRCodeGenerator,
    dispatchers: DispatcherProvider,
    private val accessKeyBackup: AccessKeyBackupCoordinator,
) : BaseAccessKeyViewModel(
    resources,
    mnemonicManager,
    mediaSaver,
    userManager,
    qrCodeGenerator,
    dispatchers,
) {
    suspend fun saveImage(): Result<Unit> = saveBitmapToFile().map {
        // A saved image is a backup, whichever screen it came from (spec A1).
        accessKeyBackup.recordBackup(AccessKeyBackupMethod.Settings)
        delay(150)
        uiFlow.update { s -> s.copy(exportState = LoadingSuccessState(success = true)) }
        it
    }.map {
        delay(2.seconds)
        uiFlow.update { s -> s.copy(exportState = LoadingSuccessState()) }
        it
    }

}