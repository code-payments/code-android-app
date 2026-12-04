package com.flipcash.app.tipping

import com.flipcash.core.resources.action_unarchive
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import com.flipcash.app.tipping.internal.components.markReadSwipeAction
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.content_description_unarchiveChat
import com.flipcash.core.resources.title_noArchivedChats
import androidx.compose.foundation.layout.Box
import com.flipcash.app.tipping.internal.components.rememberSelectCircles
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import com.flipcash.app.core.data.isLoaded
import com.flipcash.app.tipping.internal.ArchivedChatsViewModel
import com.flipcash.app.tipping.internal.components.TipChatRow
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ui.ConversationReference
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.SwipeAction
import com.getcode.ui.components.SwipeActionRow
import com.getcode.ui.components.SwipeRevealGroup
import com.getcode.ui.components.rememberSwipeRevealGroup
import com.getcode.ui.theme.CodeScaffold

@Composable
internal fun ArchivedChatsContent(
    chats: List<ConversationReference>,
    isLoaded: Boolean,
    onOpen: (ChatId) -> Unit,
    onUnarchive: (ChatId) -> Unit,
    topBar: @Composable () -> Unit,
    // Select mode: the chats picked so far, or null outside it, and what the bar can do to them.
    selection: Set<ChatId>? = null,
    onStartSelection: (ChatId) -> Unit = {},
    onToggleSelection: (ChatId) -> Unit = {},
    onToggleRead: (ChatId) -> Unit = {},
    // Select mode's actions, at the foot of the screen.
    bottomBar: @Composable () -> Unit = {},
) {
    // One row open at a time, as on the Chats list.
    val revealGroup = rememberSwipeRevealGroup()
    val haptics = LocalHapticFeedback.current

    CodeScaffold(
        topBar = topBar,
        bottomBar = bottomBar,
    ) { padding ->
        // One list for the rows and the empty state alike, so unarchiving the last chat fades its
        // row out and the message in, rather than swapping the whole list for the message at once.
        val circles = rememberSelectCircles(selection)
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("archived_list"),
            // Bottom clears select mode's actions bar, so the last row stays reachable under it.
            contentPadding = PaddingValues(
                top = padding.calculateTopPadding(),
                bottom = padding.calculateBottomPadding(),
            ),
        ) {
            if (isLoaded && chats.isEmpty()) {
                item(key = "empty") {
                    Box(
                        modifier = Modifier
                            .animateItem()
                            .fillParentMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset),
                            text = stringResource(Res.string.title_noArchivedChats),
                            style = CodeTheme.typography.textMedium,
                            color = CodeTheme.colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
            // Keyed by chat so a row's swipe state stays with its chat as activity reorders.
            // animateItem fades an unarchived row out where it stands and slides the rest up.
            itemsIndexed(chats, key = { _, chat -> chat.chatId }) { index, chat ->
                UnarchiveSwipeRow(
                    modifier = Modifier.animateItem(),
                    isUnread = chat.isUnread,
                    // Swipes are off while selecting.
                    swipeEnabled = selection == null,
                    onToggleRead = { onToggleRead(chat.chatId) },
                    onUnarchive = { onUnarchive(chat.chatId) },
                    stateKey = chat.chatId,
                    revealGroup = revealGroup,
                ) {
                    // The row draws its divider below itself, so none sits above the first row.
                    TipChatRow(
                        chat = chat,
                        showDivider = index < chats.lastIndex,
                        selected = selection?.let { chat.chatId in it },
                        circleReveal = circles.reveal,
                        circleChecked = chat.chatId in circles.checked,
                        onLongClick = {
                            if (selection == null) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onStartSelection(chat.chatId)
                            }
                        },
                    ) {
                        if (selection != null) onToggleSelection(chat.chatId) else onOpen(chat.chatId)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnarchiveSwipeRow(
    isUnread: Boolean,
    swipeEnabled: Boolean,
    onToggleRead: () -> Unit,
    onUnarchive: () -> Unit,
    stateKey: Any,
    revealGroup: SwipeRevealGroup,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val label = stringResource(Res.string.content_description_unarchiveChat)
    val unarchiveTitle = stringResource(Res.string.action_unarchive)
    val (readAction, readLabel) = markReadSwipeAction(isUnread, onToggleRead)
    if (!swipeEnabled) {
        Box(modifier) { content() }
        return
    }
    SwipeActionRow(
        leadingActions = listOf(readAction),
        actions = listOf(
            SwipeAction(
                background = CodeTheme.colors.surfaceVariant,
                onTriggered = onUnarchive,
                label = unarchiveTitle,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Unarchive,
                    contentDescription = label,
                    tint = CodeTheme.colors.textMain,
                    modifier = Modifier.requiredSize(CodeTheme.dimens.staticGrid.x5),
                )
            },
        ),
        // A swipe is out of reach with a screen reader, so the row offers the action there.
        modifier = modifier.semantics {
            customActions = listOf(
                CustomAccessibilityAction(readLabel) { onToggleRead(); true },
                CustomAccessibilityAction(label) { onUnarchive(); true },
            )
        },
        stateKey = stateKey,
        revealGroup = revealGroup,
        content = content,
    )
}
