// kmp-audit: hiltViewModel and BackHandler are Android-only; the screen content is ChatsScreenContent in commonMain.
package com.flipcash.app.tipping

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.activity.compose.ReportDrawnWhen
import com.flipcash.app.tipping.internal.components.ChatSelectionBottomBar
import com.flipcash.app.tipping.internal.components.ChatSelectionTopBar
import com.flipcash.app.tipping.internal.components.SelectionArchiveAction
import com.flipcash.services.models.chat.ChatId
import org.jetbrains.compose.resources.getPluralString
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.SnackbarResult
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.analytics.GroupType
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.rememberAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.data.isLoading
import com.flipcash.app.tipping.internal.HiltChatsViewModel
import com.flipcash.app.tipping.internal.NotificationsOffCard
import com.flipcash.app.tipping.internal.rememberNotificationsCard
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_undo
import com.flipcash.core.resources.message_chatsArchived
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.theme.rememberDynamicAccent
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.TabTopAppBar
import com.getcode.ui.components.toast.LocalFloatingToastHost
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

/**
 * The "Chats" root tab: tip DMs and groups under a large title that scrolls with them, Add pinned
 * above (see [ChatsTitleBar]),
 * with no dismiss affordance (the root nav bar is the chrome). The tip card lives on the "You" tab.
 *
 * Wires [ChatsScreenContent] to the Android view model, the navigator and the root toast host.
 */
@Composable
fun ChatsScreen() {
    val viewModel = hiltViewModel<HiltChatsViewModel>()
    LaunchedEffect(Unit) { viewModel.showCollections(true) }
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()
    val navigator = LocalCodeNavigator.current
    // The root toast host, so the undo rises out of the tab bar on its glass.
    val toasts = LocalFloatingToastHost.current
    val scope = rememberCoroutineScope()
    val undoLabel = stringResource(Res.string.action_undo)
    // Observed here rather than in the card's row, which the list drops while it is scrolled away.
    val notificationsCard = rememberNotificationsCard()
    val showsNotificationsCard by notificationsCard.isVisible.collectAsStateWithLifecycle()

    // Archive with one Undo for everything it took: the swipe passes one chat, select mode several.
    val archiveWithUndo: (List<ChatId>) -> Unit = { ids ->
        if (toasts != null && ids.isNotEmpty()) {
            scope.launch {
                val result = toasts.show(
                    message = getPluralString(Res.plurals.message_chatsArchived, ids.size, ids.size),
                    icon = Icons.Outlined.Archive,
                    actionLabel = undoLabel,
                )
                if (result == SnackbarResult.ActionPerformed) viewModel.unarchive(ids)
            }
        }
    }

    // Under the Group Money shell a signed-in cold launch lands here, so this tab reports the launch
    // fully drawn once the list leaves Loading: rows, or the empty state (a failed sync shows as
    // empty). With an empty cache that waits for the first feed sync. Only the first report counts.
    ReportDrawnWhen { !state.chats.isLoading() }

    // Close or system back leaves select mode; deselecting the last row does not.
    BackHandler(enabled = state.isSelecting) { viewModel.endSelection() }

    val search by viewModel.searchUi.collectAsStateWithLifecycle()
    // System Back ends the search like Cancel; a second Back leaves the list.
    BackHandler(enabled = search.isSearching && !state.isSelecting) { viewModel.endSearch() }
    // Leaving the list (a tab switch, a sheet over it that removes the tab) ends the search. A
    // rotation does not leave it.
    val activity = LocalContext.current.findActivity()
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.endSearch() }
    }

    ChatsScreenContent(
        state = state,
        search = search,
        onSearchFocused = {
            viewModel.startSearch()
            viewModel.searchFocused()
        },
        onSearchQueryChange = viewModel::updateSearchQuery,
        onCancelSearch = viewModel::endSearch,
        // Opening Archived, or any chat, leaves the list, and the way back is the plain list.
        onOpenArchived = {
            viewModel.endSearch()
            navigator.push(AppRoute.Messaging.ArchivedChats)
        },
        onOpenChat = { chat ->
            viewModel.endSearch()
            viewModel.prepareOpen(chat.chatId)
            viewModel.warmPhotos(chat.chatId)
            navigator.push(AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(chat.chatId)))
        },
        onOpenMessage = { chat, messageId ->
            viewModel.endSearch()
            viewModel.prepareOpen(chat.chatId)
            navigator.push(
                AppRoute.Messaging.Chat(
                    identifier = ChatIdentifier.ByChatId(chat.chatId),
                    jumpToMessageId = messageId,
                ),
            )
        },
        onMute = { chat -> navigator.push(AppRoute.Messaging.MuteChat(chat.chatId, chat.chatType)) },
        onArchive = { chat ->
            viewModel.archive(chat.chatId)
            // The row leaves the list at once, so offer to put it back.
            archiveWithUndo(listOf(chat.chatId))
        },
        onToggleRead = { chat -> viewModel.toggleRead(chat.chatId) },
        onStartSelection = viewModel::startSelection,
        onToggleSelection = viewModel::toggleSelection,
        // Hidden while selecting, as the title bar is taken over (iOS TipConversationsScreen).
        showsNotice = showsNotificationsCard && !state.isSelecting,
        notice = { NotificationsOffCard(notificationsCard) },
        topBar = {
            // Select mode takes the bar over, as a message selection does in a chat.
            ChatSelectionTopBar(
                selectionActions = if (state.isSelecting) state.selectionActions else null,
                onClose = viewModel::endSelection,
                label = "chat list bar",
            ) {
                ChatsTitleBar()
            }
        },
        // Select mode's actions, in the hidden tab bar's place.
        bottomBar = {
            ChatSelectionBottomBar(
                selectionActions = if (state.isSelecting) state.selectionActions else null,
                archiveAction = SelectionArchiveAction.Archive,
                onRead = viewModel::readSelection,
                onMute = {
                    viewModel.muteSelection()?.let { (ids, types) ->
                        navigator.push(AppRoute.Messaging.MuteChats(ids, types))
                    }
                },
                onUnmute = viewModel::unmuteSelection,
                onArchive = { archiveWithUndo(viewModel.archiveSelection()) },
            )
        },
    )
}

/**
 * The chat list's pinned bar outside select mode: Add alone at the end. The large "Groups" title
 * is the list's first row ([ChatsScreenContent]), so it scrolls away while Add stays. The Groups
 * tab has no "…" menu (frame 1-01, node 13729:420), and a long press on a row is the way into
 * select mode. The Money tab's bar is the same row, so switching tabs leaves the button in place.
 */
@Composable
internal fun ChatsTitleBar() {
    TabTopAppBar(actions = { ChatsAddAction() })
}

/**
 * The chat list's Add button. The Groups tab has only groups to start, so it goes straight to a
 * private New Group (frame 1-04, node 13729:462) and records the open the menu's New Group row
 * would have.
 */
@Composable
internal fun ChatsAddAction() {
    val navigator = LocalCodeNavigator.current
    val analytics = rememberAnalytics()
    // The circle is filled with the device's wallpaper accent, as New Group's Create and the
    // composer's `$` do; the theme blue below API 31.
    val (accent, onAccent) = rememberDynamicAccent(
        fallbackAccent = CodeTheme.colors.badgeFocus,
        fallbackOnAccent = CodeTheme.colors.onAction,
    )
    // Match Money's 44dp avatar ring and iOS's 44pt Add circle, centred in M3's 48dp slot so both
    // tab bar actions share one footprint and centre point across tab crossfades.
    Box(
        modifier = Modifier.size(LocalMinimumInteractiveComponentSize.current),
        contentAlignment = Alignment.Center,
    ) {
        AppBarDefaults.Add(
            modifier = Modifier.size(ChatsAddCircleSize),
            containerColor = accent,
            contentColor = onAccent,
        ) {
            analytics.track(GroupEvents.newOpened(GroupType.PRIVATE))
            navigator.push(AppRoute.Messaging.NewGroup(isPrivate = true))
        }
    }
}

private val ChatsAddCircleSize = 44.dp

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
