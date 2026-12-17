package com.flipcash.app.myaccount.internal.help

import android.content.ClipboardManager
import androidx.lifecycle.ViewModel
import com.flipcash.app.core.extensions.setText
import com.flipcash.app.core.toast.SystemToastController
import com.flipcash.features.myaccount.R
import com.getcode.util.resources.ResourceHelper
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

@HiltViewModel
internal class SettingsHelpViewModel @Inject constructor(
    resources: ResourceHelper,
    clipboardManager: ClipboardManager,
    toastController: SystemToastController,
) : ViewModel() {

    val supportContact = SupportContact(
        resources = resources,
        onCopy = {
            clipboardManager.setText(
                text = resources.getString(R.string.label_supportEmail),
                label = resources.getString(R.string.action_contactSupport),
            )
            toastController.showToast(R.string.action_copied, replacePrevious = true)
        },
    )
}
