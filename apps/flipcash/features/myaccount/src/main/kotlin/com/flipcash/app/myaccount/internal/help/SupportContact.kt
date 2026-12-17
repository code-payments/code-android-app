package com.flipcash.app.myaccount.internal.help

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.flipcash.features.myaccount.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper

/**
 * Contact Support: a blank mail draft to [Address], with no subject, body or attachment, that the
 * person sends themselves. When no app takes the draft, a tray shows the address with Copy.
 */
internal class SupportContact(
    private val resources: ResourceHelper,
    private val onCopy: () -> Unit,
) {
    /** [open] hands [DraftUri] to a mail app and returns false when none takes it. */
    fun start(open: (String) -> Boolean) {
        if (!open(DraftUri)) showFallback()
    }

    fun showFallback() {
        BottomBarManager.showMessage(
            title = resources.getString(R.string.action_contactSupport),
            message = resources.getString(R.string.label_supportEmail),
            actions = listOf(BottomBarAction(resources.getString(R.string.action_copy)) { onCopy() }),
            showCancel = true,
        )
    }

    companion object {
        const val Address = "support@flipcash.com"
        const val DraftUri = "mailto:$Address"
    }
}

/**
 * Starts the mail app on [uri] directly, without a chooser, so a missing mail app surfaces as
 * [ActivityNotFoundException]. Asking the package manager first would need a manifest `<queries>`
 * entry on API 30 and up.
 */
internal fun Context.openMailDraft(uri: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(uri)))
    true
} catch (_: ActivityNotFoundException) {
    false
}
