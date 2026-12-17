package com.flipcash.app.shareable

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf
import com.flipcash.app.core.share.TipCodeExport
import com.flipcash.app.core.share.TipCodePreview
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.accounts.GiftCardAccount
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds


sealed interface ShareResult {
    sealed interface ActionTaken
    data object NotShared : ShareResult
    data object CopiedToClipboard : ShareResult, ActionTaken
    data class SharedToApp(val to: String) : ShareResult, ActionTaken
}

sealed interface Shareable {
    val pendingData: ShareablePendingData?

    data class CashLink(
        val giftCardAccount: GiftCardAccount,
        val amount: LocalFiat,
        val autoConfirmationAfter: Duration = 60.seconds,
        override val pendingData: ShareablePendingData.CashLink? = null
    ) : Shareable

    data object DownloadLink : Shareable {
        override val pendingData: ShareablePendingData? = null
    }

    data class TokenInfo(
        val token: Token
    ): Shareable {
        override val pendingData: ShareablePendingData? = null
    }

    data object Invite : Shareable {
        override val pendingData: ShareablePendingData? = null
    }

    /**
     * An invite to a group chat — node 10127:118315's "Send Invite Link".
     *
     * Carries the built [url] rather than the chat it points at: this module sees `:libs:messaging`
     * and nothing of `:services:flipcash`, so a `ChatId` is not a type it can name. Building the
     * link is [com.flipcash.app.core.util.Linkify.groupChatInvite]'s job anyway — the caller has the
     * chat, and one place deciding the link's shape is what keeps the share and the copy identical.
     */
    data class GroupInvite(
        val url: String,
        // The group's name: the Sharesheet's headline, and what the invitation sentence names.
        // Null or blank shares the bare link, with no headline.
        val title: String? = null,
        /**
         * The group's picture, as a download URL, for the Sharesheet's preview thumbnail. Null for
         * a group with no picture, and best-effort even when set — see
         * [com.flipcash.app.core.share.SharePreviewImage].
         */
        val imageUrl: String? = null,
        /** The picture rendition's stable cache key, so the fetch hits what the screen downloaded. */
        val imageCacheKey: String? = null,
        /** Checked after the thumbnail fetch, immediately before launching the chooser. */
        val canShare: (() -> Boolean)? = null,
    ) : Shareable {
        override val pendingData: ShareablePendingData? = null

        // A private group's invite link carries its secret in the fragment; never print the url.
        override fun toString(): String = "GroupInvite(title=$title)"
    }

    /**
     * A user's profile link. The Sharesheet title ("Chat with Ada on Flipcash") is built from
     * [displayName] when sharing, so every place that shares a profile titles it the same way.
     */
    data class Profile(
        val userId: ID,
        // The owner's display name. Null shares the link without a title.
        val displayName: String? = null,
        // The owner's claimed handle, when they have one. Carried so the shared link is the vanity
        // form the You tab shows and copies — sharing a UUID for a card that displays
        // `flipcash.com/<username>` would hand out a second, unrecognisable address for it.
        val username: String? = null,
        // Optional pre-rendered Sharesheet preview. Null degrades to sharing the URL alone.
        val preview: TipCodePreview? = null,
    ): Shareable {
        override val pendingData: ShareablePendingData? = null
    }

    /**
     * A link to one chat message — `app.flipcash.com/chat/{chatId}/m/{seq}`. Shared as the bare URL:
     * the app on the other end draws the message card from it, and anything written around it would
     * sit beside a card that already says what the message is.
     *
     * Carries the built [url] for the same reason as [GroupInvite]: building it is
     * [com.flipcash.app.core.util.Linkify.message]'s job.
     */
    data class MessageLink(val url: String) : Shareable {
        override val pendingData: ShareablePendingData? = null
    }

    /**
     * The tip code itself, as a file (see [TipCodeExport]) — what the "Download" action produces.
     *
     * Distinct from [Profile]: that shares the profile *link* and only uses an image as the Sharesheet's
     * thumbnail. Here the file IS the payload, so it goes out as an `EXTRA_STREAM` of the export's
     * own MIME type and a "save to Files" target receives something real.
     */
    data class TipCodeImage(
        val export: TipCodeExport,
        // Optional Sharesheet title shown above the file.
        val title: String? = null,
        val canShare: (() -> Boolean)? = null,
    ): Shareable {
        override val pendingData: ShareablePendingData? = null
    }
}

sealed interface ShareablePendingData {
    data class CashLink(
        val entropy: String,
        val amount: LocalFiat,
    ) : ShareablePendingData
}

interface ShareSheetController {
    val isCheckingForShare: Boolean
    var onShared: ((ShareResult) -> Unit)?
    fun checkForShare()
    suspend fun present(shareable: Shareable)
    fun reset(setChecked: Boolean = false)

    companion object {
        const val ACTION_SHARE_CASH_LINK = "com.flipcash.app.ACTION_SHARE_CASH_LINK"
        const val ACTION_CASH_LINK_SHARED = "com.flipcash.app.ACTION_CASH_LINK_SHARED"

        /**
         * Marks an [ACTION_CASH_LINK_SHARED] broadcast as the Sharesheet's own Copy button rather
         * than an app selection. Those two arrive by different routes and only one of them carries
         * a component, so the relay has to say which happened.
         */
        const val EXTRA_COPIED_TO_CLIPBOARD = "com.flipcash.app.EXTRA_COPIED_TO_CLIPBOARD"
    }
}

private object NoOpController : ShareSheetController {
    override val isCheckingForShare: Boolean = false
    override var onShared: ((ShareResult) -> Unit)? = null
    override fun checkForShare() = Unit
    override suspend fun present(shareable: Shareable) = Unit
    override fun reset(setChecked: Boolean) = Unit
}

val LocalShareController: ProvidableCompositionLocal<ShareSheetController> =
    staticCompositionLocalOf { NoOpController }