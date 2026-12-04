package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.animation.core.Animatable
import com.getcode.ui.core.addIf
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import androidx.compose.foundation.layout.Column
import androidx.compose.animation.core.tween
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.Stable
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.itemKey
import com.flipcash.app.messenger.internal.request.sharePaymentRunHead
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.originsReached
import com.flipcash.features.messenger.R
import dev.chrisbanes.haze.HazeState
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.shared.chat.UnreadBoundary
import com.flipcash.shared.chat.models.ChatAction
import com.flipcash.shared.chat.models.ChatActionHandler
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.LinkCardResolution
import com.flipcash.shared.chat.models.LocalChatActionHandler
import com.flipcash.shared.chat.models.LocalLinkCardResolution
import com.flipcash.shared.chat.models.ReceiptStatus
import com.flipcash.shared.chat.models.SeparatorConfig
import com.flipcash.shared.chat.reactions.ReactionRefreshPlanner
import com.flipcash.shared.chat.ui.ChatAnimations
import com.flipcash.shared.chat.ui.GroupInviteCardDefaults
import com.flipcash.shared.chat.ui.GroupReadyCardBubble
import com.flipcash.shared.chat.ui.GroupReadyEmptyState
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.shared.chat.ui.GroupInviteLinkCard
import com.flipcash.shared.chat.ui.QuickReactionStripPlacement
import com.flipcash.shared.chat.ui.transcriptBubbleMaxWidth
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.chat.ChatInputDefaults
import com.getcode.ui.utils.rememberKeyboardController
import com.getcode.util.vibration.LocalVibrator
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun MessageList(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues,
    state: ChatViewModel.State,
    messages: LazyPagingItems<ChatListItem>,
    separatorConfig: SeparatorConfig,
    otherReadPointer: MessagePointer? = null,
    onAction: ChatActionHandler,
    linkCardResolution: LinkCardResolution,
    onJumpConsumed: () -> Unit = {},
    topBarBottom: Dp = 0.dp,
    unreadBelowCount: Int = 0,
    onUserScrolled: () -> Unit = {},
    onReturnToOrigin: () -> Unit = {},
    onOriginsReached: (Set<Long>) -> Unit = {},
    onReachedNewest: () -> Unit = {},
    hazeState: HazeState? = null,
    viewerCanInvite: Boolean = false,
    onInvitePeople: () -> Unit = {},
    composerInsets: ComposerInsets = rememberComposerInsets(),
) {
    val keyboard = rememberKeyboardController()
    val listState = rememberLazyListState()
    val vibrator = LocalVibrator.current
    // Whether messages are attributed at all, which is a property of the chat and not of any one
    // row: a DM needs no avatar column, a group reserves one on every incoming row.
    val isGroup = state.chatType == ChatType.GROUP
    // Not a message, so it is not in `messages`: the transcript's own item, derived from state and
    // held in place while it fades out. See GroupReadyCardPresence.
    val groupSubject = state.subject as? ChatSubject.Group
    val memberCount = groupSubject?.memberCount ?: 0L
    val navBarShell = LocalNavBarShell.current
    val groupReadyPresence = rememberGroupReadyCardPresence(
        show = showsGroupReadyCard(
            isGroup = isGroup,
            rosterResolved = groupSubject != null && state.resolveState is ChatViewModel.ResolveState.Resolved,
            memberCount = memberCount,
            canInvite = viewerCanInvite,
            isPrivate = groupSubject?.isPrivate == true,
        ),
        joined = memberCount > 1L,
    )

    // Both provided here rather than passed down: a link card is drawn from several places inside
    // the bubble, and threading either through every one of them would be a parameter on a lot of
    // composables that have no other reason to know about links.
    CompositionLocalProvider(
        LocalChatActionHandler provides onAction,
        LocalLinkCardResolution provides linkCardResolution,
    ) {
        // Whether the list has settled where this visit opens it: at the unread divider, or at the
        // bottom when there is none. Saveable for the same reason refreshSettled is — the screen is
        // rebuilt under the amount-entry step, and this visit's opening must not replay on the way
        // back.
        var hasPositioned by rememberSaveable { mutableStateOf(false) }
        // True while the list is being carried to a new newest row, so the jump button stays down.
        var autoScrolling by remember { mutableStateOf(false) }
        // The list lays rows out behind the keyboard (see TranscriptPadding); those aren't seen.
        val keyboardDensity = LocalDensity.current
        val behindKeyboardPx: () -> Int = remember(keyboardDensity, composerInsets) {
            { with(keyboardDensity) { with(composerInsets) { keyboardPx() } } }
        }
        HandleMessageReads(listState, messages, enabled = hasPositioned, keyboardPx = behindKeyboardPx)
        ReportVisibleToReactionAlerts(state.chatId, listState, messages, keyboardPx = behindKeyboardPx)
        // The first drag or fling after the list has settled. Not isScrollInProgress, which is
        // also true through the animated and instant scrolls the list makes itself (opening,
        // auto-scroll, the jump button): only a finger starts a DragInteraction, and a fling
        // starts from one.
        val currentOnUserScrolled by rememberUpdatedState(onUserScrolled)
        LaunchedEffect(listState, hasPositioned) {
            if (!hasPositioned) return@LaunchedEffect
            listState.interactionSource.interactions.filterIsInstance<DragInteraction.Start>().first()
            currentOnUserScrolled()
        }

        // The return stack's drop rule, on scrolls the reader makes and on no others: every origin
        // on top that they have scrolled down to or past is dropped. A finger is what starts a drag,
        // and the fling it leaves keeps the scroll theirs until it settles; a jump never drags.
        var fingerScrolling by remember { mutableStateOf(false) }
        LaunchedEffect(listState) {
            listState.interactionSource.interactions.collect { interaction ->
                when (interaction) {
                    is DragInteraction.Start -> fingerScrolling = true
                    is DragInteraction.Stop, is DragInteraction.Cancel ->
                        if (!listState.isScrollInProgress) fingerScrolling = false
                }
            }
        }
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress }.collect { if (!it) fingerScrolling = false }
        }
        // A failed older page leaves the pager in LoadState.Error and it stops hinting appends until
        // retried. This list is reverseLayout, so the oldest loaded item is the topmost one: retry
        // when the reader is at or near it. Keyed on the reader's position and touch, never on the
        // append state itself, so a page that keeps failing costs one retry per arrival or scroll
        // at the top rather than a loop.
        LaunchedEffect(listState, messages) {
            snapshotFlow {
                val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                (lastVisible >= messages.appendHintIndex - RETRY_NEAR_OLDEST_ITEMS) to
                    listState.isScrollInProgress
            }
                .distinctUntilChanged()
                .collect { (nearOldest, _) ->
                    if (nearOldest && messages.loadState.append is LoadState.Error) messages.retry()
                }
        }
        val currentReturnStack by rememberUpdatedState(state.returnStack)
        val currentOnOriginsReached by rememberUpdatedState(onOriginsReached)
        LaunchedEffect(listState, messages) {
            snapshotFlow { if (fingerScrolling) listState.firstVisibleItemIndex else null }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { firstVisible ->
                    val stack = currentReturnStack
                    if (stack.isEmpty()) return@collect
                    val reached = stack.originsReached(firstVisible) { indexOf(messages, it) }
                    if (reached.isNotEmpty()) currentOnOriginsReached(reached)
                }
        }
        // Scrolled down to the newest message, there is nothing left to return to. Only the reader's
        // own scroll counts: a quote jump or a return to an origin near the bottom can land on the
        // newest row too, and clearing then would strand the origins still waiting below it.
        val currentOnReachedNewest by rememberUpdatedState(onReachedNewest)
        LaunchedEffect(listState) {
            snapshotFlow { hasPositioned && fingerScrolling && listState.restsOnNewest() }
                .distinctUntilChanged()
                .collect { atNewest -> if (atNewest && currentReturnStack.isNotEmpty()) currentOnReachedNewest() }
        }
        // A tap on the button that found no origin left in the chat goes to the bottom, as one with
        // an empty stack does.
        LaunchedEffect(state.newestRequests) {
            if (state.newestRequests == 0) return@LaunchedEffect
            listState.scrollToNewest()
        }

        // Haptic feedback when a new incoming message arrives
        // Track the newest message key — only fire when it changes to an incoming message
        var lastNewestKey by remember { mutableStateOf<Any?>(null) }
        LaunchedEffect(messages) {
            snapshotFlow {
                if (messages.itemCount == 0) null else messages.peek(0)
            }
                .filterNotNull()
                .mapNotNull { it as? ChatListItem.ContentBubble }
                .distinctUntilChanged { old, new -> old.itemKey == new.itemKey }
                .collectLatest { newest ->
                    val prevKey = lastNewestKey
                    lastNewestKey = newest.itemKey
                    if (prevKey != null && !newest.isFromSelf) {
                        vibrator.tick()
                    }
                }
        }

        // Gate insertion animations: only animate items that arrive after the initial page load
        val initialLoadComplete by remember {
            derivedStateOf {
                messages.loadState.refresh is LoadState.NotLoading && messages.itemCount > 0
            }
        }
        var hasLoaded by remember { mutableStateOf(false) }
        LaunchedEffect(initialLoadComplete) {
            if (initialLoadComplete) hasLoaded = true
        }
        // Keys that have already played their insertion animation — persists
        // across item disposal so scrolling away and back doesn't replay.
        val animatedKeys = remember { mutableSetOf<Any>() }
        val settlingKey = rememberSettlingSend(messages)

        // The backdrop, read once for everything it covers: the rows and the bubbles' own targets
        // stop taking taps together.
        val selecting = state.selection != null || state.editing != null
        // The items past the oldest message (its date) are not rows, so
        // they take the rows' backdrop dim and blur here; nothing among them can be the focus.
        val trailingDimAlpha by animateFloatAsState(
            targetValue = if (selecting) 0.4f else 1f,
            label = "trailingDim",
        )
        val trailingDimBlur by animateDpAsState(
            targetValue = if (selecting) 8.dp else 0.dp,
            label = "trailingBlur",
        )
        val behindBackdrop = Modifier
            .blur(trailingDimBlur, BlurredEdgeTreatment.Unbounded)
            .graphicsLayer { alpha = trailingDimAlpha }

        // A message can be long-pressed while it is running under the top bar, which the fade
        // there makes easy to do — and the bar then swaps to the actions for it, so the row the
        // backdrop leaves sharp sits behind the buttons acting on it. Bring it down level with the
        // bar's lower edge before that happens. Selecting and then editing is one focus, not two,
        // so the key doesn't change across that step and the row isn't scrolled twice.
        //
        // A message that takes reactions comes down further, far enough for the quick strip to sit
        // above it: the strip is always above. Near the start of history there may be nothing
        // above to scroll into, so the history-start spacer grows by what is missing first, and
        // goes back to nothing once the focus clears.
        val focusedMessageId = state.editing?.messageId ?: state.selection?.messageId
        val stripRoom = with(LocalDensity.current) {
            (QuickReactionStripPlacement.StripHeight + QuickReactionStripPlacement.Gap + STRIP_BAR_GAP)
                .roundToPx()
        }
        var historyStartRoom by remember { mutableIntStateOf(0) }
        LaunchedEffect(focusedMessageId) {
            if (focusedMessageId == null) {
                historyStartRoom = 0
                return@LaunchedEffect
            }
            val room = if (state.editing == null && state.selection?.canReact == true) stripRoom else 0
            val buried = room - listState.layoutInfo.headroomAbove(messages, focusedMessageId)
            if (buried <= 0) return@LaunchedEffect
            historyStartRoom = buried
            // Let the spacer measure before scrolling into it: one frame to recompose, one to lay out.
            withFrameNanos { }
            withFrameNanos { }
            listState.animateScrollBy(buried.toFloat())
        }

        // The mark a jump leaves on the message it landed on, so the scroll answers which message
        // it was for. Held here rather than in ChatViewModel.State: it is a property of this list
        // having moved, and it has to outlive the jump — jumpTarget is cleared the moment the
        // scroll settles, and the flash is only starting there.
        val attention = remember { Animatable(0f) }
        var attentionId by remember { mutableStateOf<Long?>(null) }
        // Counted rather than keyed on the id alone: tapping the same quote twice is two jumps, and
        // an id that did not change would leave the second one dark.
        var attentionRequest by remember { mutableIntStateOf(0) }
        LaunchedEffect(attentionRequest) {
            if (attentionRequest == 0) return@LaunchedEffect
            attention.snapTo(1f)
            delay(ChatAnimations.attentionHoldMs)
            attention.animateTo(0f, ChatAnimations.attentionFade)
        }
        // Read in the draw phase, so the fade repaints the one bubble without recomposing the list.
        // Remembered so the row keeps being handed the same reference and stays skippable.
        val readAttention: () -> Float = remember { { attention.value } }

        // Walking the append path, rather than PagingConfig.jumpThreshold: a jump there routes
        // through PageFetcher::refresh with triggerRemoteRefresh set, so every tap would fire a
        // RemoteMediator refresh — token = null and a fetch of the newest page — to reach a message
        // already in the database. Appending stays local until the PagingSource runs dry.
        LaunchedEffect(state.jumpTarget) {
            val target = state.jumpTarget ?: return@LaunchedEffect
            val budget = state.jumpBudget?.let(::walkBudget) ?: MAX_JUMP_ITEMS

            // A message link's jump can resolve before the first page has laid out, and a walk
            // over an empty list has no append to hint. A quote tap is past this already.
            snapshotFlow { hasLoaded && listState.layoutInfo.visibleItemsInfo.isNotEmpty() }
                .first { it }
            messages.walkUntil(budget) { indexOfOrNearestOlder(messages, target) }?.let {
                listState.centerItem(it)
                attentionId = (messages.peek(it) as? ChatListItem.ContentBubble)?.messageId ?: target
                attentionRequest++
            }
            // A visit opened at a message is positioned once this lands, found or not: reads are
            // released, and the unread divider's own positioning, held for it, stays out of it.
            hasPositioned = true
            // Last, and it has to be: this clears jumpTarget, which is what this effect is keyed
            // on, so the coroutine is cancelled here. The flash runs in its own effect for the
            // same reason.
            onJumpConsumed()
        }

        // Opens the chat at the first unread message. The first layout is at the bottom, like any
        // other chat; if the divider is already on screen there, that is where it stays. Otherwise
        // the list walks back to it the way a jump does and puts it just under the top bar, with
        // the unread messages running down from it. Reads are held until this settles, so the
        // bottom of the transcript is not marked read by the frame that passes through it.
        //
        // A visit opened at a message (a message link) goes there instead: this stands down until
        // that jump lands, and takes over only if the message can't be reached.
        LaunchedEffect(state.unreadBoundary, state.openingAtMessage) {
            if (state.openingAtMessage) return@LaunchedEffect
            when (val boundary = state.unreadBoundary) {
                UnreadBoundary.Resolving -> return@LaunchedEffect
                UnreadBoundary.None -> hasPositioned = true
                is UnreadBoundary.At -> {
                    if (hasPositioned) return@LaunchedEffect
                    snapshotFlow { hasLoaded && listState.layoutInfo.visibleItemsInfo.isNotEmpty() }
                        .first { it }
                    if (!listState.layoutInfo.showsUnreadDivider(messages)) {
                        val budget = walkBudget(state.unreadWalkBudget)
                        // Not reached in budget: the chat stays at the bottom, as it would have
                        // opened without a divider.
                        messages.walkUntil(budget) { unreadDividerIndex(messages) }
                            ?.let { listState.alignBelowTopBar(it) }
                    }
                    hasPositioned = true
                }
            }
        }

        // The list's bottom padding: the input bar's resting height (the scaffold's overlap) plus
        // how far the keyboard has lifted it, so the newest message rides up with the bar. With the
        // keyboard up the newest message sits a little closer to the composer, which no longer rests
        // into the navigation bar's inset. Read while measuring, frame by frame, in step with the bar
        // (see ComposerInsets): reading the keyboard here in composition recomposed the transcript on
        // every frame of its animation.
        val density = LocalDensity.current
        val restingBottomPad = CodeTheme.dimens.grid.x2 + contentPadding.calculateBottomPadding()
        val raisedDrop = CodeTheme.dimens.grid.x2
        val listBottomPadPx: () -> Int = remember(density, composerInsets, restingBottomPad, raisedDrop) {
            {
                with(density) {
                    with(composerInsets) {
                        restingBottomPad.roundToPx() + liftPx() - lerp(0.dp, raisedDrop, openFraction()).roundToPx()
                    }
                }
            }
        }
        val listTopPad = CodeTheme.dimens.inset + contentPadding.calculateTopPadding()
        val listSidePad = CodeTheme.dimens.inset
        val listPadding = remember(density, listTopPad, listSidePad, listBottomPadPx) {
            TranscriptPadding(top = listTopPad, side = listSidePad, density = density, bottomPx = listBottomPadPx)
        }
        // Holds the focused message at the position it was long-pressed at, against the keyboard
        // lifting the list's content from below — whether the keyboard came up for the edit or
        // because the composer was tapped with the selection bar still showing. See FocusPin.
        val focusPin = rememberFocusPin(listState, messages, focusedMessageId, listBottomPadPx)
        // Read live from the auto-scroll effect below, which outlives the composition it launched in.
        val editingMessageId by rememberUpdatedState(state.editing?.messageId)

        // Track when the initial Paging refresh has truly completed (Loading → NotLoading).
        // This avoids showing the ContactInfoContainer before messages arrive,
        // which would cause the list to start scrolled to the wrong position.
        // rememberSaveable so it survives the screen being torn down and rebuilt when the
        // amount-entry step is pushed over the conversation — otherwise the content gate
        // re-arms on pop-back and the list re-settles (visible reflow).
        // The combined `refresh` alone is not enough: with the RemoteMediator it reports NotLoading
        // as soon as the mediator is done, while Room's `source.refresh` is still Loading and the
        // list is still empty. Waiting on that alone paints the header by itself for a few hundred
        // milliseconds before the messages land.
        var refreshSettled by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            snapshotFlow {
                val states = messages.loadState
                states.refresh is LoadState.Loading || states.source.refresh is LoadState.Loading
            }
                .dropWhile { loading -> !loading }
                .first { loading -> !loading }
            refreshSettled = true
        }

        // Reaction refresh (decision 6, see ReactionRefreshPlanner): a live overlay override only
        // exists for a chat this device is actively watching, so a reaction added while the app was
        // backgrounded — or before this chat was ever opened — has to be asked for explicitly.
        //
        // Two hooks, matching the two ways a message's reaction state can go stale here:
        //
        // 1. The newest window, on open and every resume. Modeled on ChatViewModel's own
        //    repeatOnLifecycle(STARTED) pattern (see initLinkCardFreshness) but anchored to this
        //    screen's own lifecycle owner rather than the process one, because the id list this
        //    needs only exists in this composition's LazyPagingItems snapshot. Each restart of the
        //    block re-asks for the same 60 newest ids. The coordinator skips ids it has read since
        //    the app last went to the background or the stream last reconnected, so a resume after
        //    a real background reads them again (the one case an overlay update could have been
        //    missed), and a resume while the app stayed in the foreground reads nothing.
        // 2. Older pages, as they page in from Room. `messages.loadState.mediator?.append` tells
        //    apart a page the RemoteMediator just pulled over the network — already current, no
        //    ask needed — from one the pager served out of the local cache, which may be showing
        //    reaction state as stale as this device's last sync. The first snapshot this effect
        //    sees is left unrequested; hook 1 already owns that opening batch.
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(lifecycleOwner, state.chatId, messages) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                snapshotFlow { initialLoadComplete }.first { it }
                val ids = ReactionRefreshPlanner.initialWindow(messages.newestFirstMessageIds())
                if (ids.isNotEmpty()) onAction(ChatAction.RefreshReactionIds(ids, newestWindow = true))
            }
        }

        LaunchedEffect(state.chatId, messages) {
            val refreshedPageIds = mutableSetOf<Long>()
            var previousIds: Set<Long>? = null
            snapshotFlow { messages.newestFirstMessageIds().toSet() }
                .collect { currentIds ->
                    val seenBefore = previousIds
                    previousIds = currentIds
                    if (seenBefore == null) return@collect
                    val newIds = (currentIds - seenBefore).toList()
                    if (newIds.isEmpty()) return@collect
                    val sourcedFromServer = messages.loadState.mediator?.append is LoadState.Loading
                    ReactionRefreshPlanner.forLoadedPage(
                        pageIds = newIds,
                        sourcedFromServer = sourcedFromServer,
                        alreadyRefreshed = refreshedPageIds,
                    ).forEach { chunk ->
                        onAction(ChatAction.RefreshReactionIds(chunk))
                        refreshedPageIds += chunk
                    }
                }
        }

        // The window bounds of each row of the selected message, by row key, so the quick strip
        // can sit over all of them. Emptied with every new selection.
        val selectedRowBounds = remember(state.selection?.messageKey) {
            mutableStateMapOf<Any, IntRect>()
        }

        // The typing dots, drawn under the newest row rather than as a row of their own: the paged
        // indices stay the lazy indices every helper here assumes, and the newest row opening and
        // closing at its lower edge moves the transcript the way the insertion push does. See
        // TypingRowModel for which arrival grows out of them.
        val typingRow = remember { TypingRowModel() }
        val dotsPresence = remember { Animatable(0f) }
        val typingScope = rememberCoroutineScope()
        val typists = state.typists
        val arriveUnderDots = {
            typingRow.arrive(
                typing = typists,
                messages = messages,
                dotsHeightPx = {
                    Snapshot.withoutReadObservation { (typingRow.slotPx * dotsPresence.value).roundToInt() }
                },
                resting = { key, index -> Snapshot.withoutReadObservation { listState.restsOn(key, index) } },
            )
        }
        val typingFrame = typingRow.update(typing = typists, arrive = arriveUnderDots)
        if (typingFrame.anchorNewest) {
            // Before the layout that places the arrival, which would otherwise hold the previous
            // newest row where it sat and leave the arrival under the bottom edge.
            SideEffect { listState.requestScrollToItem(0, 0) }
        }
        if (typingFrame.handedOff) {
            // The message took the dots' place, so there is nothing left of them to close. Not an
            // effect keyed on the frame, which the next recomposition would cancel.
            SideEffect { typingScope.launch { dotsPresence.snapTo(0f) } }
        }
        val showDots = typingFrame.typists.isNotEmpty()
        val dotsVisible by remember { derivedStateOf { dotsPresence.value > 0f } }
        val dotsAvatars = if (isGroup) {
            state.typingAvatars.filter { it.userId in typingFrame.typists }
        } else {
            emptyList()
        }
        LaunchedEffect(showDots) {
            val target = if (showDots) 1f else 0f
            if (dotsPresence.value == target) return@LaunchedEffect
            if (listState.restsOnNewest()) {
                // Resting on the newest row, the dots open and close it, and the rows above ride
                // with them on the insertion push's spring.
                dotsPresence.animateTo(target, ChatAnimations.typingRowHeight)
            } else {
                // Scrolled up, nothing on screen moves for them: only the newest row changes
                // height, and the scroll takes that change back.
                val delta = ((target - dotsPresence.value) * typingRow.slotPx).roundToInt()
                dotsPresence.snapTo(target)
                if (listState.firstVisibleItemIndex == 0 && delta != 0) {
                    listState.requestScrollToItem(
                        0,
                        (listState.firstVisibleItemScrollOffset + delta).coerceAtLeast(0),
                    )
                }
            }
        }

        // Off with the backdrop up, like the reply swipe: the rows are behind it.
        val reveal = rememberTimestampReveal(enabled = !selecting)

        Box(Modifier.fillMaxSize()) {
            LazyColumn(
                // NB: no sheetResignmentBehavior, unlike every other scrolling list in the app. The
                // conversation is a full-screen destination, not a sheet, so there is no dismiss drag
                // for the guard to hand the gesture back to — back is the only way out. It would also
                // read this list wrong: the guard expects a top-anchored list, where index0/offset0 is
                // the edge a downward drag overscrolls past, and this one is reverseLayout, where
                // index0/offset0 is the resting position and a downward drag scrolls into history.
                modifier = modifier
                    // Outer to the list's own scroll, which it has to beat to a horizontal drag.
                    .timestampRevealGesture(reveal, enabled = !selecting)
                    // The backdrop is modal. While a message is selected or being edited the rest of
                    // the transcript sits behind it, so a tap there dismisses what is up rather than
                    // reaching the message it landed on — the exit iOS gives its held blur.
                    .pointerInput(state.selection != null, state.editing != null) {
                        detectTapGestures {
                            when {
                                state.editing != null -> onAction(ChatAction.CancelEdit)
                                state.selection != null -> onAction(ChatAction.ClearSelection)
                                else -> keyboard.hide()
                            }
                        }
                    }
                    .holdFocusedMessageInPlace(focusPin, listBottomPadPx),
                state = listState,
                reverseLayout = true,
                // The transcript can't be dragged for as long as the backdrop is up — selection and
                // edit alike. It is behind the same scrim the taps above dismiss, so a drag there has
                // no more business reaching it than a tap does. Arriving messages still move it — see
                // the auto-scroll effect below, which caps how far.
                userScrollEnabled = !selecting,
                contentPadding = listPadding,
                verticalArrangement = Arrangement.Top,
            ) {
                items(
                    count = messages.itemCount,
                    key = messages.itemKey { it.itemKey }
                ) { index ->
                    val item = messages[index] ?: return@items

                    // Cross-item bookkeeping, so it stays with the list rather than the row: a message
                    // animates in once, the first time it is laid out after the initial page.
                    // The newest row opening from under the typing dots: see TypingRowModel.
                    // Decided here too: the list can lay this row out before the composition above
                    // has seen it arrive. See TypingRowModel.arrive.
                    val grow = if (index == 0) {
                        arriveUnderDots()
                        if (typingRow.takeAnchor()) SideEffect { listState.requestScrollToItem(0, 0) }
                        typingRow.growFor(item.itemKey)
                    } else {
                        null
                    }
                    val animateInsertion = index == 0 && hasLoaded && item.itemKey !in animatedKeys &&
                        // A message growing out of the dots doesn't rise in as well.
                        grow?.handoff == null
                    if (animateInsertion) animatedKeys.add(item.itemKey)

                    val bubble = item as? ChatListItem.ContentBubble
                    // Selecting or editing a message pushes the rest of the transcript behind a blur,
                    // leaving the one message sharp — the same treatment iOS holds from its context
                    // menu through the edit that can follow it.
                    val focused = when {
                        // The delete confirmation is modal, so nothing behind it is the focus: the
                        // selected message drops back with the rest rather than sitting sharp and
                        // half-clipped where the sheet cuts across it.
                        state.confirmingDelete -> false
                        state.editing != null -> bubble?.messageId == state.editing.messageId
                        // Every row of the message stays sharp, so a split message is focused whole.
                        state.selection != null -> bubble?.messageKey == state.selection.messageKey
                        else -> true
                    }

                    // Every row of a message split around its card is focused, but only the pressed
                    // one hosts the quick strip — one strip per message, as iOS gives one per context
                    // menu — and it spans the rows the others measure.
                    val inSelection = focused && bubble != null &&
                        bubble.messageKey == state.selection?.messageKey
                    if (inSelection) {
                        DisposableEffect(selectedRowBounds, item.itemKey) {
                            onDispose { selectedRowBounds.remove(item.itemKey) }
                        }
                    }
                    val hostsStrip = inSelection && item.itemKey == state.selection?.itemKey

                    var growing by remember { mutableStateOf(grow != null) }
                    val growProgress = remember { Animatable(if (grow != null) 0f else 1f) }
                    val contentAlpha = remember { Animatable(if (grow?.handoff != null) 0f else 1f) }
                    val dotsAlpha = remember { Animatable(if (grow?.handoff != null) 1f else 0f) }
                    LaunchedEffect(grow) {
                        grow ?: return@LaunchedEffect
                        coroutineScope {
                            val spec = if (grow.handoff != null) {
                                ChatAnimations.fromTyping
                            } else {
                                ChatAnimations.insertionPush
                            }
                            launch { growProgress.animateTo(1f, spec) }
                            if (grow.handoff != null) {
                                launch {
                                    contentAlpha.animateTo(
                                        1f,
                                        tween(
                                            durationMillis = ChatAnimations.fromTypingTextFadeMs,
                                            delayMillis = ChatAnimations.fromTypingTextDelayMs,
                                        ),
                                    )
                                }
                                launch { dotsAlpha.animateTo(0f, tween(ChatAnimations.fromTypingDotsFadeMs)) }
                            }
                        }
                        growing = false
                        typingRow.finished(grow.key)
                    }
                    val handoff = grow?.handoff?.takeIf { growing }?.let { from ->
                        remember(from) {
                            TypingHandoff(
                                from = from,
                                progress = { growProgress.value },
                                contentAlpha = { contentAlpha.value },
                                dotsAlpha = { dotsAlpha.value },
                            )
                        }
                    }

                    // Every item is wrapped alike, so a row keeps its state as it moves off index 0.
                    Column(
                        modifier = Modifier.addIf(grow != null && growing) {
                            Modifier.openFromTypingRow(grow?.fromPx ?: 0) { growProgress.value }
                        },
                    ) {
                    MessageRow(
                        index = index,
                        item = item,
                        messages = messages,
                        separatorConfig = separatorConfig,
                        otherReadPointer = otherReadPointer,
                        settlingKey = settlingKey,
                        selecting = selecting,
                        focused = focused,
                        // The pressed row is also the only one that lifts, as iOS lifts only the held bubble.
                        raised = hostsStrip,
                        animateInsertion = animateInsertion,
                        showsSenderGutter = isGroup,
                        topBarBottom = topBarBottom,
                        quickReactionStrip = if (hostsStrip) state.quickReactionStrip else emptyList(),
                        stripAnchor = if (hostsStrip) {
                            QuickReactionStripPlacement.messageBounds(selectedRowBounds.values)
                        } else {
                            null
                        },
                        onBubbleBounds = if (inSelection) {
                            { bounds -> selectedRowBounds[item.itemKey] = bounds }
                        } else {
                            null
                        },
                        attention = if (bubble != null && bubble.messageId == attentionId) {
                            readAttention
                        } else {
                            NoAttention
                        },
                        typingHandoff = handoff,
                        reveal = reveal,
                    )

                    // Under the newest row, not in place of it. A message growing out of the dots
                    // draws what is left of them itself.
                    if (index == 0 && (showDots || dotsVisible) && !typingFrame.handedOff && handoff == null) {
                        TypingRow(
                            avatars = dotsAvatars,
                            // The newest row already keeps the tight gap under it; the dots add the rest.
                            gapAbove = when (gapAboveTypingRow(item, typingFrame.lastTypists)) {
                                RowGap.Tight -> 0.dp
                                RowGap.Normal -> CodeTheme.dimens.grid.x2 - CodeTheme.dimens.grid.x1
                                RowGap.Wide -> CodeTheme.dimens.grid.x3 - CodeTheme.dimens.grid.x1
                            },
                            model = typingRow,
                            presence = { dotsPresence.value },
                            // Dots carried under a newer message keep their place.
                            enters = Snapshot.withoutReadObservation { dotsPresence.value == 0f },
                        )
                    }
                    }
                }

                // Show trailing separator and contact info once messages are available
                // (from Room cache) or after the refresh settles (for empty conversations).
                // This prevents these items from being the only content before messages
                // load, which would cause the list to start at the wrong scroll position.
                if (messages.itemCount > 0 || refreshSettled) {
                    // Node 10127:117171. Emitted before the info card, and so drawn below it: this list
                    // is reverseLayout, where the last item is the topmost one. The blur over this list
                    // is what makes it a preview; see GatedTranscriptPlaceholder for why it is drawn
                    // rather than fetched.
                    if (messages.itemCount == 0 && state.obscuresTranscript) {
                        item(key = "gated-transcript-placeholder") {
                            GatedTranscriptPlaceholder(
                                modifier = Modifier.fillParentMaxWidth().then(behindBackdrop),
                            )
                        }
                    }

                    // Trailing date separator for the oldest loaded message.
                    // This replaces the `after == null` boundary from insertSeparators
                    // which Paging 3 defers until endOfPaginationReached, causing a
                    // visible frame delay where the message appears without its separator.
                    if (messages.itemCount > 0) {
                        val oldest = messages.peek(messages.itemCount - 1)
                        val oldestTimestamp = when (oldest) {
                            is ChatListItem.TranscriptMessage -> oldest.timestamp
                            is ChatListItem.DateSeparator -> null // already a separator
                            is ChatListItem.UnreadDivider -> null // carries the oldest message's date
                            is ChatListItem.EncryptedMarker -> null // carries it too, as `above`
                            is ChatListItem.RequestNotice -> null // only ever between two messages
                            null -> null
                        }
                        if (oldestTimestamp != null) {
                            item(key = "trailing-date-${oldestTimestamp.epochSeconds}") {
                                Box(
                                    modifier = Modifier
                                        .padding(bottom = CodeTheme.dimens.grid.x2)
                                        .then(behindBackdrop),
                                ) {
                                    DateSeparatorRow(oldestTimestamp)
                                }
                            }
                        }
                    }

                    // Oldest of everything, so last here: the topmost item of the reversed list. The
                    // list is arranged Top, so a transcript shorter than the screen packs against
                    // the bar rather than the composer, and this sits right under the bar.
                    if (groupReadyPresence.present) {
                        item(key = "group-ready-card") {
                            val presence = Modifier
                                .collapseHeight { groupReadyPresence.heightFraction.value }
                                .padding(bottom = CodeTheme.dimens.grid.x2)
                                .graphicsLayer { alpha = groupReadyPresence.alpha.value }
                            // Group Money draws the same moment as a centred empty state (frame
                            // 1-06), under the same rule and with the same exit.
                            when (navBarShell) {
                                NavBarShell.GroupMoney -> GroupReadyEmptyState(
                                    onInvite = onInvitePeople,
                                    modifier = presence,
                                )
                                NavBarShell.Classic -> GroupReadyCardBubble(
                                    groupName = groupSubject?.title.orEmpty(),
                                    onInvite = onInvitePeople,
                                    modifier = presence,
                                )
                            }
                        }
                    }

                    // Room at the start of history for the quick reaction strip, made only while a
                    // message near the start needs it: the strip sits above the message it acts on.
                    item(key = "history-start") {
                        Spacer(Modifier.height(with(LocalDensity.current) { historyStartRoom.toDp() }))
                    }
                }
            }
            // Not while a message is raised: the backdrop is modal and the list can't be dragged, so
            // the button must not scroll it either.
            // Keyed on selecting: it is a plain Boolean, not state, so the derivation would keep the
            // value it first read.
            // Up as well while there is a message to return to, wherever the list rests; returning
            // is a plain Boolean too, so it keys the derivation alongside selecting.
            val returning = state.returnStack.isNotEmpty()
            val jumpVisible by remember(selecting, returning) {
                derivedStateOf {
                    hasPositioned && !selecting &&
                        (returning || (!listState.restsOnNewest() && !autoScrolling))
                }
            }
            // Centred on the `$` button's column, placed from the same inset value the bar's input row
            // uses and in the same layout pass (see ComposerInsets). With no `$` beside a composer,
            // the plain inset.
            val dollarColumn = state.typingConstraints.enabled && state.editing == null
            val jumpScope = rememberCoroutineScope()
            JumpToBottomButton(
                visible = jumpVisible,
                // No count until the list has settled: reads are gated on it, and so is the badge.
                unreadCount = if (hasPositioned) unreadBelowCount else 0,
                hazeState = hazeState,
                onClick = {
                    if (returning) onReturnToOrigin() else jumpScope.launch { listState.scrollToNewest() }
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    // Rides the keyboard with the bar: lifted by the same amount, in the same pass.
                    .offset { IntOffset(0, -with(composerInsets) { liftPx() }) }
                    .padding(
                        bottom = jumpToBottomBottomOffset(
                            barHeight = contentPadding.calculateBottomPadding(),
                            barVerticalPadding = composerBarVerticalPadding,
                            composerGap = ChatInputDefaults.OutsideSpacing,
                        ),
                    )
                    .alignedToDollarColumn(
                        insets = composerInsets,
                        dollarColumn = dollarColumn,
                        columnWidth = ChatInputDefaults.OutsideSize,
                        plainInset = CodeTheme.dimens.inset,
                    ),
            )
        }

        // Scroll to bottom when the newest message changes (sent or received)
        LaunchedEffect(listState, messages) {
            snapshotFlow {
                if (messages.itemCount == 0) null
                else (messages.peek(0) as? ChatListItem.TranscriptMessage)?.itemKey
            }
                .filterNotNull()
                .distinctUntilChanged()
                .collectLatest { newestKey ->
                    // The state still describes the pre-insert layout here. A list resting on the
                    // newest row, or near it, or a send, is about to be carried to the new row; the
                    // button stays down for that instead of flashing for the insertion push. Scrolled
                    // far up nothing moves, so the button must stay.
                    val carried = listState.restsOnNewest() ||
                        listState.firstVisibleItemIndex <= 4 ||
                        (messages.peek(0) as? ChatListItem.TranscriptMessage)?.isFromSelf == true
                    if (carried) autoScrolling = true
                    try {
                        // The paged snapshot changes before the list lays it out, so wait for the next
                        // layout pass; until then the scroll position describes the old list.
                        withTimeoutOrNull(NextLayoutTimeoutMs) {
                            snapshotFlow { listState.layoutInfo }.drop(1).first()
                        }
                        // Opening from under the typing dots already moves the transcript. Checked after
                        // the layout, by which point the composition that decided it has run.
                        if (typingRow.grows(newestKey)) return@collectLatest
                        // The list holds its position by key, so a message arriving at index 0 leaves
                        // the one that was newest (now index 1) where it sat. Sitting at offset 0 means
                        // the transcript was resting on the newest message.
                        val atBottom = listState.firstVisibleItemIndex == 1 &&
                            listState.firstVisibleItemScrollOffset == 0
                        // Always scroll for own messages; only near-bottom for incoming
                        val nearBottom = listState.firstVisibleItemIndex <= 5
                        val newest = messages.peek(0) as? ChatListItem.TranscriptMessage
                        val editing = editingMessageId
                        if (editing != null) {
                            // A message arriving mid-edit still moves the transcript, or it would land
                            // off the bottom edge with nothing to say it had arrived. What it can't do
                            // is carry the row being edited away: the scroll stops at the point that
                            // row would pass under the top bar, and the pin holds it there.
                            if (newest?.isFromSelf == true || nearBottom) {
                                val room = listState.layoutInfo.headroomAbove(messages, editing)
                                // Negative is toward index 0. The list settles on the newest message by
                                // itself if that comes before the cap.
                                if (room > 0) listState.animateScrollBy(-room.toFloat())
                            }
                            return@collectLatest
                        }
                        // Resting on the newest message, the arrival pushes the transcript up as iOS
                        // does: every row rides up by the new row's height on the insertion spring,
                        // while the new row rises into its slot. Placement animations can't do this —
                        // the move is a scroll, and a jump in scroll position resets them.
                        if (atBottom && (newest?.isFromSelf == true || nearBottom)) {
                            val height = listState.measuredHeight(0)
                            if (height != null) {
                                // Negative is toward index 0.
                                listState.animateScrollBy(-height.toFloat(), ChatAnimations.insertionPush)
                                // The row above can resize under the scroll (its receipt moving on), so
                                // settle exactly on the newest message rather than a few pixels short.
                                if (listState.firstVisibleItemIndex != 0 ||
                                    listState.firstVisibleItemScrollOffset != 0
                                ) {
                                    listState.requestScrollToItem(0, 0)
                                }
                                return@collectLatest
                            }
                        }
                        when {
                            // Own message: anchor the new bubble during the next measure pass
                            // rather than animating to it. An animated scroll resolves its target
                            // offset up front, so the previous message's receipt collapsing out
                            // from under it moves the target mid-flight and the list overshoots
                            // and corrects — read as the bubble bouncing. iOS never hand-rolls
                            // this scroll at all: ChatLayout's keepContentOffsetAtBottomOnBatchUpdates
                            // pins the bottom edge across the one batch that both inserts the new
                            // cell and reconfigures the old one's receipt away.
                            newest?.isFromSelf == true -> listState.requestScrollToItem(0, 0)
                            nearBottom -> listState.animateScrollToItem(0)
                        }
                    } finally {
                        autoScrolling = false
                    }
                }
        }

        // Opt out of the list maintaining scroll position when adding
        // elements before the first item. Only needed during initial load
        // (to prevent starting at the ContactInfoContainer) and when
        // scrolled back (to prevent shifting when pagination prepends).
        // When at index 0, we do NOT call requestScrollToItem — doing so
        // forces an instant reposition that causes a single-frame jitter
        // when new messages are inserted. Instead, animateScrollToItem in
        // the LaunchedEffect above handles smooth scrolling to new items.
        Snapshot.withoutReadObservation {
            if (!hasLoaded) {
                listState.requestScrollToItem(0, 0)
            }
        }
    } // CompositionLocalProvider
}

/** How long a send holds the receipt above it, at least; iOS's settle floor. */
private val ReceiptSettleFloor = 700.milliseconds

/**
 * The viewer's newest send while it settles, or null. A send settles from the moment it lands at
 * the bottom of the transcript until it is confirmed and [ReceiptSettleFloor] has passed, whichever
 * is later; until then the receipt stays on the row above (see [shouldShowReceiptLabel]). A send
 * that fails, or that a reply lands under, releases once the floor has passed.
 */
@Composable
private fun rememberSettlingSend(messages: LazyPagingItems<ChatListItem>): Any? {
    val newest = if (messages.itemCount > 0) messages.peek(0) as? ChatListItem.ContentBubble else null
    val currentNewest by rememberUpdatedState(newest)
    var sendKey by remember { mutableStateOf<Any?>(null) }
    if (newest != null && newest.isFromSelf && newest.receiptStatus == ReceiptStatus.SENDING) {
        sendKey = newest.messageKey
    }
    var settling by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(sendKey) {
        val key = sendKey ?: return@LaunchedEffect
        settling = key
        delay(ReceiptSettleFloor)
        snapshotFlow { currentNewest }.first { row ->
            row?.messageKey != key || row.receiptStatus != ReceiptStatus.SENDING
        }
        settling = null
    }
    return settling
}

/**
 * How many items are actually loaded, as opposed to standing in as placeholders.
 *
 * `itemCount` counts placeholders too, so it is the whole chat from the first page onward when
 * placeholders are enabled — useless as a measure of what a walk has reached.
 */
private val LazyPagingItems<ChatListItem>.loadedCount: Int
    get() = itemSnapshotList.items.size

/**
 * Currently loaded message ids, newest first — index 0 is the newest, same order the haptic
 * effect above reads [LazyPagingItems.peek] in. Feeds `ReactionRefreshPlanner`, which needs to
 * know what "the newest 60" and "a newly loaded page" mean in terms this list already has.
 */
private fun LazyPagingItems<ChatListItem>.newestFirstMessageIds(): List<Long> =
    itemSnapshotList.items.mapNotNull { (it as? ChatListItem.ContentBubble)?.messageId }

/**
 * The first index the pager has nothing for — the hint that drives one more append.
 *
 * Clamped into range, so with placeholders off (where it is one past the end) it lands on the last
 * loaded item instead, which emits the same hint.
 */
private val LazyPagingItems<ChatListItem>.appendHintIndex: Int
    get() = (itemSnapshotList.placeholdersBefore + loadedCount).coerceAtMost(itemCount - 1)

/**
 * Appends one page at a time until [find] answers or [budget] items are loaded, and returns what
 * [find] last answered.
 */
private suspend fun LazyPagingItems<ChatListItem>.walkUntil(budget: Int, find: () -> Int?): Int? {
    var index = find()
    var stalls = 0
    while (index == null && loadedCount <= budget) {
        // Touching the last loaded index is what emits the ViewportHint that drives one more
        // append. One page at a time: with placeholders on, itemCount is the whole chat, so hinting
        // at the end would append at the far side of history instead.
        val hint = appendHintIndex
        if (hint < 0) break

        val before = loadedCount
        this[hint]

        // Wait for that append to land rather than for a frame: one frame is not a guarantee, and a
        // walk that races the pager gives up and scrolls nowhere. loadedCount grows either way —
        // placeholders on, placeholdersAfter shrinks; off, itemCount grows.
        val progressed = withTimeoutOrNull(JUMP_STEP_TIMEOUT_MS) {
            snapshotFlow { loadedCount to loadState.append }
                .first { (count, append) ->
                    count > before || append.endOfPaginationReached || append is LoadState.Error
                }
                .first > before
        }
        // A write to the chat invalidates the PagingSource, and the hint goes to the generation it
        // replaces: on open, the newest page's refresh lands just as a message link's walk starts.
        // Touching again hints the new generation; only a pager that stays put is given up on.
        if (progressed == false) break
        if (progressed == null) {
            if (++stalls == MAX_JUMP_STALLS) break
            index = find()
            continue
        }
        stalls = 0

        index = find()
    }
    return index
}

/**
 * The rows a walk may load to cover [messages] messages. The walk counts rows, and a message can
 * take more than one: a date separator, the unread divider, a bubble per part. Counting messages
 * stopped a link to the oldest message of a 1,180-message chat some 30 rows short of it.
 */
private fun walkBudget(messages: Int): Int =
    (messages * ROWS_PER_MESSAGE + JUMP_PAGE_SIZE).coerceAtMost(MAX_JUMP_ITEMS)

/** The presented index of the unread divider, or `null` while it is still unloaded. */
private fun unreadDividerIndex(messages: LazyPagingItems<ChatListItem>): Int? =
    (0 until messages.itemCount).firstOrNull { messages.peek(it)?.holdsUnreadDivider == true }

/**
 * Whether the unread divider is laid out whole below the top bar. A divider under the bar's fade
 * counts as off screen: the viewer can't read it there.
 */
private fun LazyListLayoutInfo.showsUnreadDivider(messages: LazyPagingItems<ChatListItem>): Boolean {
    val band = centeringBand()
    return visibleItemsInfo.any { info ->
        info.index < messages.itemCount &&
            messages.peek(info.index)?.holdsUnreadDivider == true &&
            info.offset >= band.first && info.offset + info.size <= band.last
    }
}

/**
 * Puts [index] directly under the top bar, with no animation: the chat is opening there, not
 * moving there.
 *
 * The item's upper edge goes at the top of the centering band rather than its lower edge — the top
 * of the band is the bar's lower edge, so anything above it would sit under the bar's fade.
 */
private suspend fun LazyListState.alignBelowTopBar(index: Int) {
    val band = layoutInfo.centeringBand()
    val height = measuredHeight(index) ?: 0
    // In this reverseLayout list the item's leading edge is its bottom, placed at -offset from the
    // band's start (its bottom edge), so the room it leaves over goes below it.
    scrollToItem(index, scrollOffset = -(band.last - band.first - height).coerceAtLeast(0))
}

/** Whether the transcript rests on its newest row, with nothing of it scrolled out of view. */
internal fun LazyListState.restsOnNewest(): Boolean =
    firstVisibleItemIndex == 0 && firstVisibleItemScrollOffset == 0

/**
 * Whether the transcript rests on the row keyed [key], which a new page has moved to [index]. The
 * list re-anchors on that key when it measures the new page, so this holds both before that measure
 * (still at 0, as the last layout placed it) and during it (already at [index]).
 */
private fun LazyListState.restsOn(key: Any, index: Int): Boolean =
    firstVisibleItemScrollOffset == 0 && (
        firstVisibleItemIndex == index ||
            (firstVisibleItemIndex == 0 && layoutInfo.visibleItemsInfo.firstOrNull()?.key == key)
        )

/** The presented index of [messageId], or `null` while it is still unloaded. */
private fun indexOf(messages: LazyPagingItems<ChatListItem>, messageId: Long): Int? =
    (0 until messages.itemCount).firstOrNull { i ->
        when (val item = messages.peek(i)) {
            is ChatListItem.ContentBubble -> item.messageId == messageId
            // A share payment's row is its message's: a payment push or a reply to it lands there.
            is ChatListItem.SharePayment -> item.messageId == messageId
            else -> false
        }
    }
        // One folded into a run has no row of its own; the run's row stands for it.
        ?.let { sharePaymentRunHead(it, messages.itemCount) { i -> messages.peek(i) } }

/**
 * [indexOf], or the newest loaded message older than [messageId] when it isn't drawn: a link or
 * quote to it lands on its neighbour instead of walking the whole budget for nothing.
 *
 * Rows run newest first, so the first one at or below [messageId] is the nearest. Pending sends
 * carry non-positive ids and say nothing about where [messageId] sits. A target that is simply not
 * loaded yet has no such row, because every loaded message is newer than it.
 */
private fun indexOfOrNearestOlder(messages: LazyPagingItems<ChatListItem>, messageId: Long): Int? =
    indexOf(messages, messageId) ?: (0 until messages.itemCount).firstOrNull { i ->
        val id = (messages.peek(i) as? ChatListItem.ContentBubble)?.messageId
        id != null && id > 0 && id <= messageId
    }

/**
 * Brings [index] to the middle of the transcript, which is where iOS lands a jump too
 * (`ChatViewController.scrollToRow`, `.centeredVertically`).
 *
 * One animation, and it has to be one: a second scroll to correct the first starts from a
 * standstill, so what it reads as is the list moving, stopping, and moving again rather than as one
 * move to the message.
 *
 * That leaves the target's height, which decides how far past its leading edge — visually its
 * bottom, this list is reverseLayout — the message extends, and which nothing knows until the
 * message has been laid out. [measuredHeight] lays it out without showing it.
 */
private suspend fun LazyListState.centerItem(index: Int) {
    // Content padding is not transcript a message can sit in: the top of it is under the bar's fade,
    // and the bottom is behind the composer.
    val band = layoutInfo.centeringBand()
    if (band.isEmpty()) {
        animateScrollToItem(index)
        return
    }

    val height = measuredHeight(index) ?: 0
    animateScrollToItem(index, scrollOffset = centeringOffset(band.last - band.first, height))
}

/**
 * The laid-out height of [index], by putting it on screen and taking it straight back off.
 *
 * Both scrolls are the non-animated kind, which force a remeasure and return without suspending, so
 * they run inside one dispatch and the list is back where it started before anything is drawn. What
 * is left behind is the measurement.
 */
private suspend fun LazyListState.measuredHeight(index: Int): Int? {
    layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.let { return it.size }

    val anchorIndex = firstVisibleItemIndex
    val anchorOffset = firstVisibleItemScrollOffset
    scrollToItem(index)
    val size = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size
    scrollToItem(anchorIndex, anchorOffset)
    return size
}

/**
 * The `scrollOffset` that lands an item of [itemHeight] in the middle of a band [bandHeight] tall.
 *
 * `animateScrollToItem` positions the item's leading edge at `-scrollOffset` from the band's start,
 * so centring is half the room the message leaves over, negated.
 *
 * An item taller than the band cannot be centred, so it is aligned to the band's start instead —
 * the edge the jump arrives from, since the reply that quoted it sits below it.
 */
internal fun centeringOffset(bandHeight: Int, itemHeight: Int): Int =
    -((bandHeight - itemHeight) / 2).coerceAtLeast(0)

/** The part of the viewport a message can actually be centred in, in item-offset coordinates. */
private fun LazyListLayoutInfo.centeringBand(): IntRange =
    (viewportStartOffset + beforeContentPadding)..(viewportEndOffset - afterContentPadding)

/** Handed to every row that is not the one a jump just landed on. */
private val NoAttention: () -> Float = { 0f }

// A guard on waiting for the list to lay out a newly arrived row: the scroll goes ahead without the
// pass rather than waiting on one that doesn't come.
private const val NextLayoutTimeoutMs = 250L
private const val JUMP_PAGE_SIZE = 50
private const val MAX_JUMP_ITEMS = 5_000
private const val ROWS_PER_MESSAGE = 2
private const val JUMP_STEP_TIMEOUT_MS = 2_000L

/** How close to the oldest loaded item counts as being at the top for retrying a failed page. */
private const val RETRY_NEAR_OLDEST_ITEMS = 3

/** Steps in a row that may pass without an append before a walk gives up. */
private const val MAX_JUMP_STALLS = 3

/**
 * The transcript's content padding, with a bottom edge that follows the keyboard. [bottomPx] is
 * read when the list asks for it, which it does while measuring, so the keyboard's motion
 * remeasures the list rather than recomposing it.
 */
@Stable
private class TranscriptPadding(
    private val top: Dp,
    private val side: Dp,
    private val density: Density,
    private val bottomPx: () -> Int,
) : PaddingValues {
    override fun calculateTopPadding(): Dp = top
    override fun calculateBottomPadding(): Dp = with(density) { bottomPx().toDp() }
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp = side
    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp = side
}
