package com.flipcash.app.withdrawal.v2

import android.content.ClipDescription
import android.content.ClipboardManager

/**
 * The clipboard as Withdraw to Wallet uses it. [hasText] reads the clip's description only, which
 * Android 12+ does not report as an access; [readText] reads the clip and does, so the screen calls
 * it once, on the Paste tap, and never on render (F3).
 */
internal interface ClipboardGateway {
    fun hasText(): Boolean
    fun readText(): String?
}

internal class AndroidClipboardGateway(private val manager: ClipboardManager) : ClipboardGateway {
    override fun hasText(): Boolean =
        manager.primaryClipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true

    override fun readText(): String? =
        manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
}
