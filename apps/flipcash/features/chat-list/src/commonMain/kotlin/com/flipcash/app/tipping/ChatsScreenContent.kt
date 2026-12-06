package com.flipcash.app.tipping

import com.flipcash.core.resources.action_unmute
import com.flipcash.core.resources.action_mute
import com.flipcash.core.resources.action_archive
import com.flipcash.app.tipping.internal.components.markReadSwipeAction
import com.flipcash.app.tipping.internal.components.SelectCircles
import com.flipcash.app.tipping.internal.components.rememberSelectCircles
import com.flipcash.services.models.chat.ChatId
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_undo
import com.flipcash.core.resources.content_description_archiveChat
import com.flipcash.core.resources.content_description_archivedUnread
import com.flipcash.core.resources.content_description_changeMute
import com.flipcash.core.resources.content_description_muteChat
import com.flipcash.core.resources.description_noChatsYet
import com.flipcash.core.resources.ic_bubble_outline
import com.flipcash.core.resources.message_chatArchived
import com.flipcash.core.resources.title_allChatsArchived
import com.flipcash.core.resources.title_archived
import com.flipcash.core.resources.title_filterAll
import com.flipcash.core.resources.title_filterDms
import com.flipcash.core.resources.title_filterGroups
import com.flipcash.core.resources.title_filterUnread
import com.flipcash.core.resources.title_noChatsYet
import com.flipcash.core.resources.title_noDmChats
import com.flipcash.core.resources.title_noGroupChats
import com.flipcash.core.resources.title_noUnreadChats
import com.flipcash.core.resources.title_tabChat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.ScrollableDefaults
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import com.flipcash.app.tipping.internal.ChipRevealConnection
import com.flipcash.app.tipping.internal.ParkFiller
import com.flipcash.app.tipping.internal.blockTouchesWhile
import com.flipcash.app.tipping.internal.rememberParkFiller
import com.flipcash.app.tipping.internal.selectModeTabBarInset
import com.flipcash.app.tipping.internal.chipReveal
import com.flipcash.app.tipping.internal.chipVisibleFraction
import com.flipcash.shared.chat.ChatListFilter
import com.getcode.ui.components.FilterChip
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import com.flipcash.app.core.data.isLoaded
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.app.tipping.internal.ChatsViewModel
import com.flipcash.app.tipping.internal.components.TipChatRow
import com.flipcash.shared.chat.ui.ConversationReference
import com.flipcash.shared.chat.ui.rememberIsMuted
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.TopScrollEdge
import com.getcode.ui.components.SwipeAction
import com.getcode.ui.components.SwipeActionRow
import com.getcode.ui.components.SwipeRevealGroup
import com.getcode.ui.components.rememberSwipeRevealGroup
import com.getcode.ui.core.verticalScrollStateGradient
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.theme.ScaffoldBarPlacement
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * The "Chats" root tab: tip DMs and groups under the standard centred screen title, with no dismiss
 * affordance (the root nav bar is the chrome). The tip card lives on the "You" tab.
 *
 * The All / Unread / Groups chips (DMs in place of Groups under the group-money UI) are the list's
 * first item. The list starts on item 1, so they sit just out of view (under the bar, at zero
 * alpha) until a pull from the top brings them on; see [ChipRevealConnection] for how a pull
 * settles.
 */
@Composable
fun ChatsScreenContent(
    state: ChatsViewModel.State,
    onSelectFilter: (ChatListFilter) -> Unit,
    onRevealChips: () -> Unit,
    onOpenArchived: () -> Unit,
    onOpenChat: (ConversationReference) -> Unit,
    onMute: (ConversationReference) -> Unit,
    onArchive: (ConversationReference) -> Unit,
    topBar: @Composable () -> Unit,
    // The leading swipe: Mark as Read or Mark as Unread, whichever the row offers.
    onToggleRead: (ConversationReference) -> Unit = {},
    // Select mode: a long press (with that chat) or Select Chats (with none) starts it.
    onStartSelection: (ChatId?) -> Unit = {},
    onToggleSelection: (ChatId) -> Unit = {},
    // A notice pinned above the list, under the title bar, such as "Notifications are off". It is
    // hosted outside the lazy list, so scrolling never recomposes it away and what it observes keeps
    // running; it draws nothing when it has nothing to say, and the list clears whatever height it
    // takes.
    notice: @Composable () -> Unit = {},
) {
    val chats = state.chats
    // Item 1 from the first frame, so the chips never flash on. Saveable, so the position (chips
    // shown or not) survives opening a chat and coming back.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = if (state.showsChips) 0 else 1)
    val flingBehavior = ScrollableDefaults.flingBehavior()
    val currentState by rememberUpdatedState(state)
    val chipRevealConnection = remember(listState, flingBehavior) {
        ChipRevealConnection(
            listState = listState,
            flingBehavior = flingBehavior,
            isShown = { currentState.showsChips },
            // Nothing to filter while loading or with no chats at all.
            canReveal = { currentState.let { it.chats.isLoaded() && !it.hasNoChatsAtAll } },
            onRevealed = onRevealChips,
        )
    }
    val visible = state.visibleChats
    // Everything between the chips and the filler, in list order.
    val parkKeys: List<Any> = remember(state.chats, state.hasNoChatsAtAll, visible) {
        listOf<Any>("archived") + when {
            !chats.isLoaded() -> listOf("loading")
            state.hasNoChatsAtAll -> listOf("empty")
            visible.isEmpty() -> listOf("empty_filter")
            else -> visible.map { it.chatId }
        }
    }
    val parkFiller = rememberParkFiller()
    SideEffect { parkFiller.retain(parkKeys) }
    // Restored on the chips (after process death, say) with the ViewModel starting over: they are
    // on screen, so they count as revealed rather than being parked by the next scroll.
    LaunchedEffect(listState) {
        if (listState.firstVisibleItemIndex == 0 && !currentState.showsChips) {
            onRevealChips()
        }
    }
    // One row open at a time: swiping another row closes the one left revealed.
    val revealGroup = rememberSwipeRevealGroup()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    // Select mode hides the tab bar; the inset follows it out and back.
    val tabBarPadding by selectModeTabBarInset(state.isSelecting)

    val hazeState = rememberHazeState()

    CodeScaffold(
        // The list runs the full height and passes under the title bar, where it blurs into the bar
        // (TopScrollEdge) as iOS's soft scroll edge does, rather than being cut off at the bar.
        barPlacement = ScaffoldBarPlacement.Overlay,
        topBar = topBar,
    ) { barPadding ->
        val circles = rememberSelectCircles(state.selection)
        // The notice's height, read off its own layout, so the rows rest clear of it and slide as it
        // animates in and out.
        var noticeHeightPx by remember { mutableIntStateOf(0) }
        val noticeHeight = with(LocalDensity.current) { noticeHeightPx.toDp() }
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    // Scroll anchor for UI tests: `send_contact_row` addresses a single row, this
                    // addresses the scrollable list itself.
                    .testTag("chat_list")
                    // Holds the chips out of view until a pull from the top brings them on.
                    .chipReveal(chipRevealConnection)
                    // End edge only — the start edge is the TopScrollEdge blur under the bar.
                    .verticalScrollStateGradient(scrollState = listState, showAtStart = false),
                state = listState,
                flingBehavior = flingBehavior,
                contentPadding = PaddingValues(
                    // The bar's height as content padding rather than as a layout inset: the viewport
                    // runs the full height and rows scroll under the bar, but at rest the first row
                    // still sits clear of it.
                    top = barPadding.calculateTopPadding() + noticeHeight,
                    // Clears the hoisted tab bar (zero in select mode, which hides it): keeps the
                    // last row reachable. Both paddings are measured out of `fillParentMaxSize`, so
                    // the empty states stay centered in the space the two bars leave visible.
                    bottom = tabBarPadding,
                ),
            ) {
                item(key = "chips", contentType = "chips") {
                    ChatFilterRow(
                        modifier = Modifier
                            .blockTouchesWhile { !state.showsChips && listState.chipVisibleFraction() == 0f }
                            .graphicsLayer {
                                // Fades in with the pull. Read here, in the draw phase, so following
                                // the finger never recomposes the row.
                                alpha = if (state.showsChips) 1f else listState.chipVisibleFraction()
                            },
                        selected = state.filter,
                        kind = state.kindFilter,
                        unreadCount = state.projection.unreadChipCount,
                        kindCount = state.kindChipCount,
                        onSelect = { filter ->
                            if (!state.showsChips && listState.chipVisibleFraction() < 1f) {
                                // Hidden under the bar (a stray tap, or a screen reader reaching it):
                                // bring the row on rather than switching filters out of sight.
                                onRevealChips()
                                scope.launch { listState.animateScrollToItem(0) }
                            } else if (filter != state.filter) {
                                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onSelectFilter(filter)
                            }
                        },
                    )
                }

                // Always emitted, so item 1 exists from the first composition (including while
                // loading) and the parked position has a stable anchor; empty when there is no row.
                // Its key never leaves the list, so animateItem only moves it; the row itself fades in
                // and out inside the slot, while the rows below slide to make room or close the gap.
                item(key = "archived", contentType = "archived") {
                    Column(Modifier.animateItem().then(parkFiller.tracked("archived"))) {
                        AnimatedVisibility(
                            visible = state.showsArchivedRow,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            ArchivedRow(
                                count = state.projection.archivedRowCount,
                                onClick = onOpenArchived,
                            )
                        }
                    }
                }

                when {
                    // A full-height spacer: with only the chips and an empty Archived slot the content
                    // is shorter than the viewport, the list fills backward to index 0, and the chips
                    // would show once rows arrive.
                    !chats.isLoaded() -> item(key = "loading") {
                        Spacer(parkFiller.tracked("loading").fillParentMaxSize())
                    }
                    // The empty states fade like the rows do, so a filter or archive that empties the
                    // list doesn't drop the message on top of rows still fading out.
                    state.hasNoChatsAtAll -> item(key = "empty") {
                        NoChatsYet(
                            Modifier.animateItem().then(parkFiller.tracked("empty")).fillParentMaxSize()
                        )
                    }
                    visible.isEmpty() -> item(key = "empty_filter") {
                        EmptyFilterState(
                            modifier = Modifier.animateItem()
                                .then(parkFiller.tracked("empty_filter"))
                                .fillParentMaxSize(),
                            message = when (state.filter) {
                                ChatListFilter.Unread -> Res.string.title_noUnreadChats
                                ChatListFilter.Groups -> Res.string.title_noGroupChats
                                ChatListFilter.DMs -> Res.string.title_noDmChats
                                ChatListFilter.All -> Res.string.title_allChatsArchived
                            },
                        )
                    }
                    else -> tipChatItems(
                        chats = visible,
                        selection = state.selection,
                        onClick = { chat ->
                            if (state.isSelecting) onToggleSelection(chat.chatId) else onOpenChat(chat)
                        },
                        onLongClick = { chat ->
                            if (!state.isSelecting) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onStartSelection(chat.chatId)
                            }
                        },
                        onToggleRead = onToggleRead,
                        // The same sheet the chat and group profiles open, so the list offers exactly
                        // the durations they do, and unmuting is its "Never" row rather than a toggle.
                        onMute = onMute,
                        onArchive = onArchive,
                        revealGroup = revealGroup,
                        parkFiller = parkFiller,
                        circles = circles,
                    )
                }

                // Makes up a list shorter than the viewport, so it can still park; see [ParkFiller].
                item(key = "park_filler", contentType = "park_filler") {
                    Spacer(with(parkFiller) { filler(parkKeys) })
                }
            }
            TopScrollEdge(
                hazeState = hazeState,
                listState = listState,
                height = barPadding.calculateTopPadding(),
            )
            // Above the list rather than a row in it (the first row is the chips, which rest scrolled
            // out of view), on the screen's own background so rows pass beneath it.
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .padding(top = barPadding.calculateTopPadding())
                    .background(CodeTheme.colors.background)
                    .onSizeChanged { noticeHeightPx = it.height },
            ) {
                notice()
            }
        }
    }
}

/**
 * The "Chats" tab empty state (node 9340:2746) — bubble mark, title and prompt, centered in the
 * space the caller gives it (the list viewport).
 */
@Composable
private fun NoChatsYet(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CodeTheme.dimens.inset),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                modifier = Modifier.size(CodeTheme.dimens.grid.x16),
                painter = painterResource(Res.drawable.ic_bubble_outline),
                contentDescription = null,
                colorFilter = ColorFilter.tint(CodeTheme.colors.textMain),
            )

            Text(
                text = stringResource(Res.string.title_noChatsYet),
                style = CodeTheme.typography.textLarge,
                color = CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
            )

            Text(
                modifier = Modifier.fillMaxWidth(0.6f),
                text = stringResource(Res.string.description_noChatsYet),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

private fun LazyListScope.tipChatItems(
    chats: List<ConversationReference>,
    selection: Set<ChatId>?,
    onClick: (ConversationReference) -> Unit,
    onLongClick: (ConversationReference) -> Unit,
    onToggleRead: (ConversationReference) -> Unit,
    onMute: (ConversationReference) -> Unit,
    onArchive: (ConversationReference) -> Unit,
    revealGroup: SwipeRevealGroup,
    parkFiller: ParkFiller,
    circles: SelectCircles,
) {
    // Keyed by chat so a row's swipe state stays with its chat when new activity reorders the list.
    // animateItem fades a row out where it stands when it is archived (or filtered away), even
    // swiped open, slides its neighbours into the gap, and fades it back in on Undo.
    itemsIndexed(chats, key = { _, chat -> chat.chatId }) { index, chat ->
        ChatSwipeRow(
            modifier = Modifier.animateItem().then(parkFiller.tracked(chat.chatId)),
            isMuted = rememberIsMuted(chat.viewerState),
            isUnread = chat.isUnread,
            // Swipes are off while selecting.
            swipeEnabled = selection == null,
            onToggleRead = { onToggleRead(chat) },
            onMute = { onMute(chat) },
            onArchive = { onArchive(chat) },
            stateKey = chat.chatId,
            revealGroup = revealGroup,
        ) {
            TipChatRow(
                chat = chat,
                showDivider = index < chats.lastIndex,
                selected = selection?.let { chat.chatId in it },
                circleReveal = circles.reveal,
                circleChecked = chat.chatId in circles.checked,
                onLongClick = { onLongClick(chat) },
            ) {
                onClick(chat)
            }
        }
    }
}

/**
 * One leading swipe action, Mark as Read or Mark as Unread (a full swipe fires it), and two
 * trailing ones: mute inside, archive outside. [SwipeActionRow] draws the last action
 * outermost and fires it on a full swipe, so a full swipe archives and mute is a tap on the
 * revealed action.
 *
 * The mute icon names the state the chat would be moved out of: a crossed-out bell on an audible
 * chat, a plain one on a muted chat, where the sheet is also how the mute is cleared. It never
 * mutes directly, because a mute always needs a duration. It resets rather than settling open: a
 * row left swiped under the sheet would still be sitting open once the sheet closed.
 *
 * Archive removes the row, which disposes its swipe state, so Undo brings the chat back as a fresh,
 * closed row.
 */
@Composable
internal fun ChatSwipeRow(
    isMuted: Boolean,
    isUnread: Boolean,
    swipeEnabled: Boolean,
    onToggleRead: () -> Unit,
    onMute: () -> Unit,
    onArchive: () -> Unit,
    stateKey: Any,
    revealGroup: SwipeRevealGroup,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val muteLabel = stringResource(
        if (isMuted) Res.string.content_description_changeMute
        else Res.string.content_description_muteChat
    )
    val archiveLabel = stringResource(Res.string.content_description_archiveChat)
    // The titles under the circles use the select-mode bar's wording.
    val muteTitle = stringResource(if (isMuted) Res.string.action_unmute else Res.string.action_mute)
    val archiveTitle = stringResource(Res.string.action_archive)
    val (readAction, readLabel) = markReadSwipeAction(isUnread, onToggleRead)
    if (!swipeEnabled) {
        Box(modifier) { content() }
        return
    }
    SwipeActionRow(
        leadingActions = listOf(readAction),
        actions = listOf(
            SwipeAction(
                // The profile's unverified badge treatment rather than the delete red: nothing is
                // lost by it.
                background = CodeTheme.colors.warning.copy(alpha = 0.15f),
                onTriggered = onMute,
                resetOnDismiss = true,
                label = muteTitle,
            ) {
                Icon(
                    imageVector = if (isMuted) {
                        Icons.Outlined.Notifications
                    } else {
                        Icons.Outlined.NotificationsOff
                    },
                    contentDescription = muteLabel,
                    tint = CodeTheme.colors.warning,
                    modifier = Modifier.requiredSize(CodeTheme.dimens.staticGrid.x5),
                )
            },
            SwipeAction(
                background = CodeTheme.colors.surfaceVariant,
                onTriggered = onArchive,
                label = archiveTitle,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Archive,
                    contentDescription = archiveLabel,
                    tint = CodeTheme.colors.textMain,
                    modifier = Modifier.requiredSize(CodeTheme.dimens.staticGrid.x5),
                )
            },
        ),
        // A swipe is out of reach with a screen reader, so the row offers the same actions there.
        modifier = modifier.semantics {
            customActions = listOf(
                CustomAccessibilityAction(readLabel) { onToggleRead(); true },
                CustomAccessibilityAction(muteLabel) { onMute(); true },
                CustomAccessibilityAction(archiveLabel) { onArchive(); true },
            )
        },
        stateKey = stateKey,
        revealGroup = revealGroup,
        content = content,
    )
}

/**
 * The filter chips. All carries no number: the tab badge already shows it. Unread and the third
 * chip, [kind], show theirs only when non-zero. [kind] is Groups, counting unread groups, or DMs
 * under the group-money UI, counting the unread chats that are not groups.
 */
@Composable
private fun ChatFilterRow(
    selected: ChatListFilter,
    kind: ChatListFilter,
    unreadCount: Int,
    kindCount: Int,
    onSelect: (ChatListFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .padding(horizontal = CodeTheme.dimens.inset, vertical = CodeTheme.dimens.grid.x2),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        FilterChip(
            label = stringResource(Res.string.title_filterAll),
            selected = selected == ChatListFilter.All,
            onClick = { onSelect(ChatListFilter.All) },
        )
        FilterChip(
            label = stringResource(Res.string.title_filterUnread),
            selected = selected == ChatListFilter.Unread,
            onClick = { onSelect(ChatListFilter.Unread) },
            count = unreadCount,
        )
        FilterChip(
            label = stringResource(
                if (kind == ChatListFilter.DMs) Res.string.title_filterDms else Res.string.title_filterGroups
            ),
            selected = selected == kind,
            onClick = { onSelect(kind) },
            count = kindCount,
        )
    }
}

/**
 * The way into the archived chats. Secondary throughout (icon, label, count, chevron), so it reads
 * as a folder rather than one more chat; the count is the unread archived chats that aren't muted.
 */
@Composable
private fun ArchivedRow(count: Int, onClick: () -> Unit) {
    val description = if (count > 0) {
        stringResource(Res.string.content_description_archivedUnread, count)
    } else {
        stringResource(Res.string.title_archived)
    }
    val color = CodeTheme.colors.textSecondary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CodeTheme.colors.background)
            .clickable(onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            }
            .testTag("archived_row")
            .padding(vertical = CodeTheme.dimens.grid.x3)
            .padding(start = CodeTheme.dimens.inset, end = CodeTheme.dimens.inset),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
    ) {
        // Centred in the avatar column, so the label lines up with the chat names below.
        Box(
            modifier = Modifier.width(CodeTheme.dimens.staticGrid.x8),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Archive,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(CodeTheme.dimens.staticGrid.x5),
            )
        }
        Text(
            modifier = Modifier.weight(1f),
            text = stringResource(Res.string.title_archived),
            style = CodeTheme.typography.textMedium,
            color = color,
        )
        if (count > 0) {
            Text(
                text = count.toString(),
                style = CodeTheme.typography.textSmall,
                color = color,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = color,
        )
    }
}

/** A filter with nothing under it, centred in the space it is given (the list viewport). */
@Composable
private fun EmptyFilterState(message: StringResource, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(
            modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset),
            text = stringResource(message),
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
private fun PreviewNoChatsYet() {
    NoChatsYet(Modifier.fillMaxSize())
}
