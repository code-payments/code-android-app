package com.flipcash.app.tipping

import com.flipcash.core.resources.action_unmute
import com.flipcash.core.resources.action_mute
import com.flipcash.core.resources.action_archive
import com.flipcash.app.tipping.internal.components.markReadSwipeAction
import com.flipcash.app.tipping.internal.components.SelectCircles
import com.flipcash.app.tipping.internal.components.rememberSelectCircles
import com.flipcash.services.models.chat.ChatId
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.title_tabGroups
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
import com.flipcash.core.resources.title_noChatsYet
import com.flipcash.core.resources.title_tabChat
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.flipcash.app.tipping.internal.ChatSearch
import com.flipcash.app.tipping.internal.search.GroupSearchField
import com.flipcash.app.tipping.internal.search.GroupSearchPill
import com.flipcash.app.tipping.internal.search.GroupSearchFieldPlacement
import com.flipcash.app.tipping.internal.search.GroupSearchMotionState
import com.flipcash.app.tipping.internal.search.groupSearchFieldPlacement
import com.flipcash.app.tipping.internal.search.SearchFieldBlockHeight
import com.flipcash.app.tipping.internal.search.rememberGroupSearchMotion
import com.flipcash.app.tipping.internal.search.searchResultItems
import kotlinx.coroutines.flow.filterIsInstance
import kotlin.math.roundToInt
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import com.flipcash.shared.chat.ui.ChatListRowMetrics
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.ListRowDefaults
import com.getcode.ui.components.ListRowMetrics
import com.getcode.util.resources.icons.CentralIcon
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import com.flipcash.app.tipping.internal.selectModeTabBarInset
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import org.jetbrains.compose.resources.painterResource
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
import com.getcode.ui.components.TabLargeTitle
import com.getcode.ui.components.TabTitleDefaults
import com.getcode.ui.components.fillParentMaxSizeBelowTabTitle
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
 * The "Chats" root tab: tip DMs and groups under a large title that scrolls with them, with no
 * dismiss affordance (the root nav bar is the chrome). The tip card lives on the "You" tab.
 */
@Composable
fun ChatsScreenContent(
    state: ChatsViewModel.State,
    onOpenArchived: () -> Unit,
    onOpenChat: (ConversationReference) -> Unit,
    onMute: (ConversationReference) -> Unit,
    onArchive: (ConversationReference) -> Unit,
    // The tab's pinned bar: Add, or select mode's bar (see ChatsTitleBar). The title is the list's
    // first row, not part of the bar.
    topBar: @Composable () -> Unit,
    // The leading swipe: Mark as Read or Mark as Unread, whichever the row offers.
    onToggleRead: (ConversationReference) -> Unit = {},
    // Select mode: a long press (with that chat) or Select Chats (with none) starts it.
    onStartSelection: (ChatId?) -> Unit = {},
    onToggleSelection: (ChatId) -> Unit = {},
    // A notice such as "Notifications are off": a list row under the search field and above Archived,
    // so it scrolls away with the chats. A search closes it.
    // It is composed only while on screen, so whatever decides [showsNotice] has to be observed by
    // the caller, outside the list.
    showsNotice: Boolean = false,
    notice: @Composable () -> Unit = {},
    // The inline search: its state, and the field's callbacks. [onOpenChat] also opens a chat
    // result; a message result opens its chat at that message.
    search: ChatSearch = ChatSearch.Off,
    onSearchFocused: () -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onCancelSearch: () -> Unit = {},
    onOpenMessage: (ConversationReference, Long) -> Unit = { _, _ -> },
    // Select mode's actions, over the foot of the list where the tab bar was.
    bottomBar: @Composable () -> Unit = {},
) {
    val chats = state.chats
    val mainListState = rememberLazyListState()
    val resultsListState = rememberLazyListState()
    // An Int that changes only when the list scrolls, read by the lifted box's layout: the list's
    // layoutInfo itself is a new object on every pass, so reading it there would never settle.
    val titleShowing by remember(mainListState) { derivedStateOf { mainListState.titleShowing() } }
    val results = search.results
    // The list the user is looking at: results replace it while a query is typed, over the top of
    // it, so nothing in it animates out as the results come and go.
    val listState = if (results != null) resultsListState else mainListState
    val searching = search.isSearching
    // Nothing to search until chats are there to find, in the list or the archive. With every chat
    // archived the field stays; only both emptying ends the search.
    val showsField = chats.isLoaded() && state.searchable.isNotEmpty()
    val focusManager = LocalFocusManager.current
    // One row open at a time: swiping another row closes the one left revealed.
    val revealGroup = rememberSwipeRevealGroup()
    val haptics = LocalHapticFeedback.current
    // Select mode hides the tab bar; the inset follows it out and back.
    val tabBarPadding by selectModeTabBarInset(state.isSelecting)

    val hazeState = rememberHazeState()

    // The field rising to the top rides one 0..1 value, read only in layout and draw so a frame of
    // it recomposes nothing; the title bar's fade and Cancel follow it.
    val motion = rememberGroupSearchMotion(searching)
    // The notice closing and opening resizes the first rows every frame. Letting each row's placement
    // spring chase that trails the rows behind the field (the first row slid under it on Cancel), so
    // placement animation is off while the search moves and the rows track it exactly.
    val settlePlacement = remember {
        spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = IntOffset.VisibilityThreshold)
    }
    val placement: FiniteAnimationSpec<IntOffset>? = if (motion.rise.isRunning) null else settlePlacement
    // A new search starts its results from the top.
    LaunchedEffect(searching) { if (searching) resultsListState.scrollToItem(0) }
    // Dragging either list puts the keyboard down and keeps the search open.
    LaunchedEffect(searching) {
        if (!searching) return@LaunchedEffect
        kotlinx.coroutines.flow.merge(
            mainListState.interactionSource.interactions,
            resultsListState.interactionSource.interactions,
        ).filterIsInstance<DragInteraction.Start>().collect { focusManager.clearFocus() }
    }

    // The field's block (the pill and the rows around it) is measured, so a larger font that grows
    // the pill pushes the lists down by the same amount.
    var fieldBlockPx by remember { mutableIntStateOf(0) }
    val density = LocalDensity.current
    val fieldBlock = when {
        !showsField -> 0.dp
        fieldBlockPx == 0 -> SearchFieldBlockHeight
        else -> with(density) { fieldBlockPx.toDp() }
    }
    val statusInsets = WindowInsets.statusBars
    var contentTop by remember { mutableStateOf(0.dp) }
    // Browsing, the field is a row of the list: a pill that scrolls and blurs under the title bar as
    // the others do. A tap composes the real field over it, which takes the cursor and the keyboard
    // and docks; the pill stays in the list, unseen, to keep its room until the field is back at rest.
    var engaged by remember { mutableStateOf(false) }
    // Reset on both edges: a tap that never started a search (the pill is out of reach once the field
    // is over it, but a slow focus is not) must not leave the overlay up after Cancel.
    LaunchedEffect(searching) { engaged = false }
    val searchingNow by rememberUpdatedState(searching)
    val fieldOverlaid by remember { derivedStateOf { engaged || searchingNow || motion.rise.value > 0f } }

    Box(Modifier.fillMaxSize()) {
        CodeScaffold(
            // The list runs the full height and passes under the title bar, where it blurs into the bar
            // (TopScrollEdge) as iOS's soft scroll edge does, rather than being cut off at the bar.
            barPlacement = ScaffoldBarPlacement.Overlay,
            // The bar stays composed while searching, faded out and inert, so the padding the list is
            // laid out against does not collapse under it.
            topBar = {
                Box(
                    Modifier
                        .graphicsLayer { alpha = motion.barAlpha.value }
                        .then(if (searching) Modifier.inert() else Modifier)
                ) { topBar() }
            },
            bottomBar = bottomBar,
        ) { barPadding ->
            // The field is drawn above the scaffold (see below), so it needs the bar's height from in here.
            // The list's content starts in the bar's own row, where the title rests beside Add.
            val listTop = (barPadding.calculateTopPadding() - TabTitleDefaults.RowHeight).coerceAtLeast(0.dp)
            SideEffect { contentTop = listTop }
            val circles = rememberSelectCircles(state.selection)
            Box(modifier = Modifier.fillMaxSize()) {
                // Both lists sit in one box that the search lifts by the distance the field travels
                // (and grows by the same, so the bottom edge stays put): from the list's top past what
                // shows of the title row, to the dock under the status bar.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding()
                        .layout { measurable, constraints ->
                            val travel = listTop.roundToPx() + titleShowing -
                                statusInsets.getTop(this)
                            val lift = (travel * motion.rise.value).roundToInt().coerceAtLeast(0)
                            val height = constraints.maxHeight + lift
                            val placeable = measurable.measure(
                                Constraints(constraints.maxWidth, constraints.maxWidth, height, height),
                            )
                            layout(placeable.width, constraints.maxHeight) { placeable.place(0, -lift) }
                        }
                        .hazeSource(hazeState),
                ) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            // Scroll anchor for UI tests: `send_contact_row` addresses a single row, this
                            // addresses the scrollable list itself.
                            .testTag("chat_list")
                            // End edge only — the start edge is the TopScrollEdge blur under the bar.
                            .verticalScrollStateGradient(scrollState = mainListState, showAtStart = false)
                            // Under the results it is not part of the screen.
                            .then(if (results != null) Modifier.clearAndSetSemantics { } else Modifier),
                        state = mainListState,
                        contentPadding = PaddingValues(
                            // The bar's height as content padding rather than as a layout inset: the viewport
                            // runs the full height and rows scroll under the bar. The title row starts in
                            // the bar's own row, beside Add, so at rest the rows below it sit clear of the bar.
                            // The field's own room is the `field_slot` item below the title.
                            top = listTop,
                            // Clears the hoisted tab bar, or in select mode (which hides it) the actions
                            // bar in its place: keeps the last row reachable. Both paddings are measured
                            // out of `fillParentMaxSize`, so the empty states stay centered in the space
                            // the bars leave visible.
                            bottom = tabBarPadding + barPadding.calculateBottomPadding(),
                        ),
                    ) {
                        // The tab's large title scrolls with the rows; only Add stays pinned. Select mode's
                        // bar takes its place, so it fades out there, keeping its row so the chats hold still.
                        // A search fades it out as the field rises past it. Its row keeps its height: a row
                        // that shrank under a list scrolled part-way into it would move the list's scroll
                        // anchor to the field's slot, and Cancel would bring the list back further down.
                        item(key = TITLE_KEY, contentType = "title") {
                            Box(
                                Modifier
                                    .graphicsLayer { alpha = (1f - motion.rise.value).coerceIn(0f, 1f) }
                                    .then(if (searching) Modifier.clearAndSetSemantics { } else Modifier),
                            ) {
                                TabLargeTitle(
                                    title = stringResource(Res.string.title_tabGroups),
                                    titleTestTag = "chat_list_title",
                                    visible = !state.isSelecting,
                                )
                            }
                        }

                        // The field, the list's first row under the title: above the notice and the Archived
                        // row. Browsing it is this pill. Once the real field is over it (see `fieldOverlaid`) the pill is only
                        // the room the field takes.
                        item(key = FIELD_SLOT_KEY, contentType = "field_slot") {
                            if (showsField) {
                                GroupSearchPill(
                                    onClick = { engaged = true },
                                    enabled = !state.isSelecting && !fieldOverlaid,
                                    onHeightChanged = { fieldBlockPx = it },
                                    modifier = Modifier
                                        .graphicsLayer { alpha = if (fieldOverlaid) 0f else 1f }
                                        .then(if (fieldOverlaid) Modifier.clearAndSetSemantics { } else Modifier),
                                )
                            }
                        }

                        // Always emitted, so its slot exists from the first composition (including while
                        // loading); empty when there is no notice.
                        item(key = "notice", contentType = "notice") {
                            Column(Modifier.animateItem(placementSpec = placement)) {
                                AnimatedVisibility(
                                    visible = showsNotice,
                                    enter = fadeIn() + expandVertically(),
                                    exit = fadeOut() + shrinkVertically(),
                                ) {
                                    // Closes while searching so the field docks into the space it takes. It
                                    // follows the field's rise, so the two move together. Under animator
                                    // scale 0 the rise is cut by Compose, and the notice goes with it.
                                    Box(
                                        Modifier
                                            .clipToBounds()
                                            .layout { measurable, constraints ->
                                                val placeable = measurable.measure(
                                                    constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity),
                                                )
                                                val open = (1f - motion.rise.value).coerceIn(0f, 1f)
                                                layout(placeable.width, (placeable.height * open).roundToInt()) {
                                                    placeable.place(0, 0)
                                                }
                                            }
                                            .graphicsLayer { alpha = (1f - motion.rise.value).coerceIn(0f, 1f) }
                                            .then(if (searching) Modifier.clearAndSetSemantics { } else Modifier),
                                    ) {
                                        notice()
                                    }
                                }
                            }
                        }

                        // Always emitted too, empty when there is no row. Its key never leaves the list, so animateItem
                        // only moves it; the row itself fades in and out inside the slot, while the rows below
                        // slide to make room or close the gap.
                        item(key = "archived", contentType = "archived") {
                            Box(Modifier.animateItem(placementSpec = placement)) {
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
                            // A full-height spacer: with only an empty Archived slot the content is shorter
                            // than the viewport.
                            !chats.isLoaded() -> item(key = "loading") {
                                Spacer(fillParentMaxSizeBelowTabTitle())
                            }
                            // The empty states fade like the rows do, so an archive that empties the
                            // list doesn't drop the message on top of rows still fading out.
                            state.hasNoChatsAtAll -> item(key = "empty") {
                                NoChatsYet(
                                    Modifier.animateItem().then(fillParentMaxSizeBelowTabTitle())
                                )
                            }
                            state.visibleChats.isEmpty() -> item(key = "empty_archived") {
                                AllChatsArchived(Modifier.animateItem().then(fillParentMaxSizeBelowTabTitle()))
                            }
                            else -> tipChatItems(
                                chats = state.visibleChats,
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
                                circles = circles,
                                placement = placement,
                            )
                        }

                    }
                    if (results != null) {
                        // Over the main list, opaque, so the list below is not seen through it.
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(CodeTheme.colors.backgroundMain)
                                .testTag("chat_search_results"),
                            state = resultsListState,
                            contentPadding = PaddingValues(
                                // Under the docked field: the lifted box moves its top up by the field's travel.
                                top = listTop + with(density) { titleShowing.toDp() } + fieldBlock,
                                bottom = tabBarPadding + barPadding.calculateBottomPadding(),
                            ),
                        ) {
                            searchResultItems(
                                results = results,
                                onOpenChat = onOpenChat,
                                onOpenMessage = onOpenMessage,
                            )
                        }
                    }
                }
                // Under the title bar, and under the docked field once the search is open. Docked, it runs a
                // step past the field, so results blur out before the field's lower edge rather than
                // being cut flat at it (32 dp, as iOS fades its backdrop 32 pt past the field for the same reason).
                val dockedFade = 32.dp
                TopScrollEdge(
                    hazeState = hazeState,
                    listState = listState,
                    // UI tests: the edge follows whichever list is showing, not only the first one.
                    modifier = Modifier.testTag(TOP_EDGE_TAG),
                    heightPx = {
                        val bar = barPadding.calculateTopPadding().roundToPx()
                        val docked = statusInsets.getTop(this) + fieldBlockPx + dockedFade.roundToPx()
                        (bar + (docked - bar) * motion.rise.value).roundToInt()
                    },
                )
            }
        }
        if (showsField && fieldOverlaid) {
            GroupSearchField(
                isSearching = searching,
                onFocused = onSearchFocused,
                onQueryChange = onSearchQueryChange,
                onCancel = onCancelSearch,
                enabled = !state.isSelecting,
                progress = { motion.rise.value },
                onHeightChanged = { fieldBlockPx = it },
                // Only a tap on the pill asks for focus. A search that is already open when the field
                // composes (a recreated screen) must not pull the keyboard back up.
                focusOnEntry = engaged,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset { IntOffset(0, fieldPlacement(mainListState, contentTop, titleShowing, statusInsets, motion, fieldBlockPx).top.roundToInt()) }
                    // Coming down from a scrolled list the field passes the title bar: nothing of it is
                    // drawn, or takes a touch, above the bar until the bar has faded out.
                    .graphicsLayer {
                        val placed = fieldPlacement(mainListState, contentTop, titleShowing, statusInsets, motion, fieldBlockPx)
                        clip = true
                        shape = BelowTopEdge((placed.clipTop - placed.top).coerceAtLeast(0f))
                    },
            )
        }
    }
}

/**
 * The field's place now, read in layout and draw: its slot in the list and the search's rise (see
 * [groupSearchFieldPlacement]).
 */
private fun Density.fieldPlacement(
    listState: LazyListState,
    contentTop: Dp,
    titleShowing: Int,
    statusInsets: WindowInsets,
    motion: GroupSearchMotionState,
    fieldBlockPx: Int,
): GroupSearchFieldPlacement {
    val slot = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == FIELD_SLOT_KEY }
    // Out of sight: past the slot (index 1, under the title) it is just above the list.
    val slotOffset = (slot?.offset ?: if (listState.firstVisibleItemIndex > 0) -fieldBlockPx else 0) - titleShowing
    // Measured from below what shows of the title row, the distance the lifted box rises by.
    return groupSearchFieldPlacement(
        rest = (contentTop.roundToPx() + titleShowing).toFloat(),
        docked = statusInsets.getTop(this).toFloat(),
        rise = motion.rise.value,
        slotOffset = slotOffset.toFloat(),
        fieldHeight = fieldBlockPx.toFloat(),
    )
}

/** A shape that keeps everything at or below [top], for clipping a layer's drawing and its touches. */
private data class BelowTopEdge(private val top: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect(0f, top.coerceAtMost(size.height), size.width, size.height))
}

private const val FIELD_SLOT_KEY = "field_slot"
private const val TITLE_KEY = "title"

/** How much of the title row shows below the list's top padding: all of it at the top, none once scrolled past. */
private fun LazyListState.titleShowing(): Int =
    layoutInfo.visibleItemsInfo.firstOrNull { it.key == TITLE_KEY }
        ?.let { (it.size + it.offset).coerceIn(0, it.size) }
        ?: 0

/** Test tag of the blur under the title bar and, once the search is open, under the docked field. */
internal const val TOP_EDGE_TAG = "top_scroll_edge"

/** Swallows touches and hides the content from accessibility: a bar that is faded out. */
private fun Modifier.inert(): Modifier = this
    .pointerInput(Unit) {
        awaitEachGesture {
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
    .clearAndSetSemantics { }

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
    circles: SelectCircles,
    placement: FiniteAnimationSpec<IntOffset>?,
) {
    // Keyed by chat so a row's swipe state stays with its chat when new activity reorders the list.
    // animateItem fades a row out where it stands when it is archived (or filtered away), even
    // swiped open, slides its neighbours into the gap, and fades it back in on Undo.
    itemsIndexed(chats, key = { _, chat -> chat.chatId }) { index, chat ->
        ChatSwipeRow(
            modifier = Modifier.animateItem(placementSpec = placement),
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
 * The way into the archived chats. Secondary throughout (icon, label, count, chevron), so it reads
 * as a folder rather than one more chat; the count is the unread archived chats that aren't muted.
 */
@Composable
internal fun ArchivedRow(count: Int, onClick: () -> Unit) {
    val description = if (count > 0) {
        stringResource(Res.string.content_description_archivedUnread, count)
    } else {
        stringResource(Res.string.title_archived)
    }
    // Secondary throughout: a way into a folder, quieter than the chats below it.
    val color = CodeTheme.colors.textSecondary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(CodeTheme.colors.backgroundMain)
            .clickable(onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            }
            .testTag("archived_row")
            // The chat rows' insets plus iOS's 6 inside them: 20 above and below the label.
            .padding(
                horizontal = ChatListRowMetrics.horizontalPadding,
                vertical = ChatListRowMetrics.verticalPadding + ArchivedRowExtraPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatListRowMetrics.avatarGap),
    ) {
        // A chat avatar's width, so "Archived" starts where the chat titles below it do.
        Box(
            modifier = Modifier.width(ChatListRowMetrics.avatarSize),
            contentAlignment = Alignment.Center,
        ) {
            FlipcashIcon(icon = CentralIcon.archive, size = ArchivedRowIconSize, tint = color)
        }
        Text(
            modifier = Modifier.weight(1f),
            text = stringResource(Res.string.title_archived),
            style = CodeTheme.typography.textMedium,
            color = color,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ListRowMetrics.trailingGap),
        ) {
            if (count > 0) {
                Text(
                    text = count.toString(),
                    style = CodeTheme.typography.textSmall,
                    color = color,
                )
            }
            ListRowDefaults.Chevron()
        }
    }
}

/** What the Archived row adds inside the chat rows' vertical inset (iOS ArchivedRow's 6). */
private val ArchivedRowExtraPadding = 6.dp

/** The Archived glyph's size (iOS ArchivedRow's `.iconSize(24)`). */
private val ArchivedRowIconSize = 24.dp

/** Every chat is archived: the message, centred in the space it is given (the list viewport). */
@Composable
private fun AllChatsArchived(modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(
            modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset),
            text = stringResource(Res.string.title_allChatsArchived),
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
