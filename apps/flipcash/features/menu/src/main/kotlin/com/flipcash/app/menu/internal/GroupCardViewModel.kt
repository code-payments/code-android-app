package com.flipcash.app.menu.internal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.GroupInviteMethod
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.share.TipCodeExportFormat
import com.flipcash.app.core.share.groupcard.GroupCardExporter
import com.flipcash.app.core.share.groupcard.QrMatrix
import com.flipcash.app.core.share.groupcard.groupCardBaseName
import com.flipcash.app.core.util.Linkify
import com.flipcash.app.shareable.ShareSheetController
import com.flipcash.app.shareable.Shareable
import com.flipcash.features.menu.R
import com.flipcash.shared.chat.GroupCardLinks
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * A group's scan card: a link as a QR, exportable as an image. The link is the one the Invite
 * People sheet beneath was opened for, handed over in memory through [GroupCardLinks] because the
 * route is saved and an invite link is a key. A Group Info card must have its live handoff,
 * even after process death. Other entry points keep their plain-link fallback.
 */
@HiltViewModel(assistedFactory = GroupCardViewModel.Factory::class)
internal class GroupCardViewModel @AssistedInject constructor(
    @Assisted private val group: AppRoute.Menu.GroupCard,
    private val exporter: GroupCardExporter,
    private val shareable: ShareSheetController,
    private val resources: ResourceHelper,
    private val analytics: FlipcashAnalytics,
    links: GroupCardLinks,
) : ViewModel() {

    private var link by mutableStateOf(
        if (group.fromGroupInfo) {
            links.take(group.chatId)?.takeIf { it.access?.canUse?.invoke() == true }
        } else {
            links.cardLink(group.chatId, Linkify.groupChatInvite(group.chatId))
        }
    )

    private val encoded = link?.let { runCatching { QrMatrix.encodeGroupCard(it.url) }.getOrNull() }

    // The observer clears the visible QR. A tap or a completed export can beat that observer.
    private fun canUse(): Boolean = viewModelScope.isActive && link?.let { it.access?.canUse?.invoke() != false } == true

    val inviteLink: GroupCardLinks.Link? get() = link?.takeIf { it.isInvite && canUse() }
    val matrix: QrMatrix? get() = encoded?.takeIf { canUse() }

    init {
        link?.access?.let { access ->
            viewModelScope.launch {
                access.awaitLoss()
                link = null
            }
        }
        analytics.track(GroupEvents.cardShown(group.memberCount.toInt()))
    }

    @AssistedFactory
    interface Factory {
        fun create(group: AppRoute.Menu.GroupCard): GroupCardViewModel
    }

    /** Asks which format to export, then renders it. */
    fun download() {
        if (matrix == null) return
        BottomBarManager.showMessage(
            title = resources.getString(R.string.title_downloadTipCardAs),
            actions = downloadOptions(resources) { format -> export(format) },
            showCancel = false,
            showScrim = true,
        )
    }

    private fun export(format: TipCodeExportFormat) {
        viewModelScope.launch {
            val matrix = matrix ?: return@launch
            val baseName = groupCardBaseName(
                title = group.title,
                joinFormat = { resources.getString(R.string.label_groupCardFileName, it) },
                fallback = resources.getString(R.string.label_groupCardFileNameFallback),
            )
            val export = exporter.export(matrix, format, baseName)
            if (!canUse()) return@launch
            if (export == null) {
                BottomBarManager.showMessage(
                    title = resources.getString(R.string.error_title_tipCardExportFailed),
                    message = resources.getString(R.string.error_description_groupCardExportFailed),
                )
                return@launch
            }
            analytics.track(GroupEvents.inviteShared(GroupInviteMethod.DOWNLOAD, chatId = group.chatId.analyticsId))
            shareable.present(Shareable.TipCodeImage(
                export = export,
                title = baseName,
                canShare = if (group.fromGroupInfo) ::canUse else null,
            ))
        }
    }
}
