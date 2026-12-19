package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import androidx.paging.compose.LazyPagingItems
import com.flipcash.app.messenger.internal.request.sharePaymentRun
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.shared.chat.MessageCapability
import com.flipcash.shared.chat.models.ChatAction
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.LocalChatActionHandler
import com.flipcash.shared.chat.models.PhotoStack
import com.flipcash.shared.chat.models.ReceiptStatus
import com.flipcash.shared.chat.models.SeparatorConfig
import com.flipcash.shared.chat.models.photoStackOf
import com.flipcash.shared.chat.reactions.ReactionStrip
import com.flipcash.shared.chat.ui.BubblePosition
import com.flipcash.shared.chat.ui.ChatAnimations
import com.flipcash.shared.chat.ui.ChatStyle
import com.flipcash.shared.chat.ui.ContentBubble
import com.flipcash.shared.chat.ui.QuickReactionStripPopup
import com.flipcash.shared.chat.ui.ReactionPillRow
import com.flipcash.shared.chat.ui.SenderGutterWidth
import com.flipcash.shared.chat.ui.bubbleMaxWidth
import com.flipcash.shared.chat.ui.bubblePositionOf
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import com.flipcash.shared.chat.ui.messageTimeOfDay
import com.getcode.ui.core.drawnMarker
import com.flipcash.shared.chat.ui.rememberRendersBare
import com.flipcash.shared.chat.ui.request.LocalRequestSendFlight
import com.flipcash.shared.chat.ui.request.RequestSendFlightMotion
import com.flipcash.shared.common.ui.ContactAvatar
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.chat.TypingDots
import com.getcode.ui.core.addIf
import com.getcode.ui.utils.rememberKeyboardController
import com.getcode.util.resources.icons.CentralIcon
import com.getcode.util.vibration.LocalVibrator
import kotlin.time.Instant

/** Resource id of a group transcript's other-member avatar; UI automation matches it by index. */
internal const val TranscriptAvatarTag = "transcript_member_avatar"

/**
 * One row of the transcript: a date separator, or a bubble with the receipt label that can sit under
 * it.
 *
 * The row owns what is a function of itself — its insertion animation, its gestures, its spacing to
 * the row below — and takes the rest as flags, because they are decided across the whole list:
 * [selecting] is true for every row while the backdrop is up, [focused] for the single row it leaves
 * sharp, [raised] for the one row of it that was pressed, [attention] carries the flash the list
 * points at a jumped-to message, and [animateInsertion] is granted once per message and never
 * again, and [showsSenderGutter] says whether incoming rows reserve the avatar column — true for a
 * group, where every message is attributed, and false for a DM, where none is.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MessageRow(
    index: Int,
    item: ChatListItem,
    messages: LazyPagingItems<ChatListItem>,
    separatorConfig: SeparatorConfig,
    otherReadPointer: MessagePointer?,
    /** The viewer's newest send while it settles; see [shouldShowReceiptLabel]. */
    settlingKey: Any? = null,
    selecting: Boolean,
    focused: Boolean,
    /**
     * Whether this row lifts while its message is selected. Only the pressed row does, as iOS lifts
     * only the bubble that was held: a message split around its card is focused whole, and lifting
     * every row from its own centre pushed the text and the card into each other.
     */
    raised: Boolean,
    animateInsertion: Boolean,
    showsSenderGutter: Boolean,
    /** The quick strip, for the one row that shows it; empty on every other row. */
    quickReactionStrip: List<ReactionStrip.Entry> = emptyList(),
    /**
     * What the strip lines up with, in window coordinates: every measured row of the message, so a
     * message split around its card gets one strip over the whole of it.
     */
    stripAnchor: IntRect? = null,
    /** Receives this row's bubble bounds in the window while its message is selected. */
    onBubbleBounds: ((IntRect) -> Unit)? = null,
    /** Where the top bar ends, from the window's top; the strip stays below it. */
    topBarBottom: Dp = 0.dp,
    attention: () -> Float = { 0f },
    /** Set while this row's bubble grows out of the typing dots it replaced; see [TypingHandoff]. */
    typingHandoff: TypingHandoff? = null,
    /** The transcript's send-time reveal, shared by every row; null where there is no transcript. */
    reveal: TimestampRevealState? = null,
) {
    val onAction = LocalChatActionHandler.current
    val vibrator = LocalVibrator.current
    val keyboard = rememberKeyboardController()
    // A status line sits between its bubble and the next, so it ends the bubble run there: the
    // two keep their round corners and the normal gap until the line moves on (iOS #908).
    // With animations off the line trades rows in a single frame, so it trades the frame the request
    // lands in rather than a beat later, when the older rows would drop on their own.
    val reducedMotion = rememberReducedMotion()
    fun carriesReceipt(at: Int): Boolean {
        val bubble = messages.peek(at) as? ChatListItem.ContentBubble ?: return false
        return shouldShowReceiptLabel(at, bubble, messages, otherReadPointer, settlingKey, reducedMotion)
    }
    // Photos sent together are separate rows that draw as one card stack: the first row draws the
    // cards, the rows between draw nothing, and the last draws the caption and receipt. Walked from
    // the neighbours each time, as the receipt rule is, so a send that lands or settles re-resolves
    // the stack without any state of its own.
    val stack = photoStackOf(index, item, messages.itemCount) { messages.peek(it) }
    // A stack's middle rows, and its last row when the set has no caption, draw nothing: the front
    // row's cards stand for them. Such a row has nothing to swipe and must take no height beyond
    // its gap, or consecutive stacks sit an empty row apart.
    // The share payments this row draws: its own and the older ones of its run. Null for a share
    // payment a newer row of the run draws, which then takes no height, like a stack's middle.
    val shareRun = (item as? ChatListItem.SharePayment)?.let { share ->
        sharePaymentRun(index, share, messages.itemCount) { messages.peek(it) }
    }
    val foldedShare = item is ChatListItem.SharePayment && shareRun == null
    val drawsNothing = foldedShare || stack?.role == PhotoStack.Role.Middle ||
        (stack?.role == PhotoStack.Role.Last && (item as? ChatListItem.ContentBubble)?.plainText.isNullOrEmpty())
    // A request ticket still flying to this row keeps its label back until it lands (R6, 2d).
    val sendFlight = LocalRequestSendFlight.current
    val flyingRequestId = ((item as? ChatListItem.ContentBubble)?.content as? MessageContent.Widget)
        ?.let { it.widget as? WidgetContent.PaymentRequest }?.id
    val labelHeld = flyingRequestId != null && sendFlight?.holdsLabel(flyingRequestId) == true
    // The held label keeps its line in the row, drawn clear: the row is as tall as it will end up
    // before the flight measures its slot, and "Delivered" fades in on landing instead of opening
    // a line that pushes the ticket up.
    val drawsReceipt = item is ChatListItem.ContentBubble && carriesReceipt(index)
    // A request still settling holds the line it will show, clear, from the frame it lands, so the
    // receipt arriving later changes no height (under Reduce Motion that change is a single frame).
    val reservesLine = item is ChatListItem.ContentBubble && reservesReceiptLine(item, settlingKey)
    val showReceipt = drawsReceipt || reservesLine
    val receiptAlpha by animateFloatAsState(
        targetValue = if (labelHeld || !drawsReceipt) 0f else 1f,
        animationSpec = tween(durationMillis = RequestSendFlightMotion.LandedFadeMillis, easing = LinearEasing),
        label = "receiptHold",
    )
    val receiptAbove = index + 1 < messages.itemCount && carriesReceipt(index + 1)
    // Animated so the gap closes with the line leaving it, instead of snapping a frame ahead of it.
    val bottomSpacing by animateDpAsState(
        targetValue = if (foldedShare || (stack != null && stack.role != PhotoStack.Role.Last)) {
            // The members of a stack close up: the cards and the caption read as one message. A
            // share payment its run's row draws leaves no gap of its own either.
            0.dp
        } else {
            bottomSpacingFor(index, item, messages, separatorConfig, showReceipt)
        },
        animationSpec = ChatAnimations.reflowDp,
        label = "rowGap",
    )

    val isOutgoing = (item as? ChatListItem.ContentBubble)?.isFromSelf ?: false

    // Message insertion: the row starts a little below its slot, faded and scaled down about its
    // bottom corner on the sender's side, and rides up into place — pushed in from below rather
    // than fading in on top of the row above.
    var appeared by remember(item.itemKey) { mutableStateOf(!animateInsertion) }
    LaunchedEffect(Unit) { if (!appeared) appeared = true }
    val insertionProgress by animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = ChatAnimations.insertion,
        label = "insertProgress",
    )

    val insertionModifier = Modifier.graphicsLayer {
        val remaining = 1f - insertionProgress
        alpha = insertionProgress.coerceIn(0f, 1f)
        val scale = 1f - (1f - ChatAnimations.insertionScale) * remaining
        scaleX = scale
        scaleY = scale
        // As on iOS, the rise covers the row and the gap below it.
        translationY = (size.height + bottomSpacing.toPx()) * ChatAnimations.insertionRise * remaining
        transformOrigin = if (isOutgoing) {
            TransformOrigin(1f, 1f) // bottom trailing
        } else {
            TransformOrigin(0f, 1f) // bottom leading
        }
    }

    val bubble = item as? ChatListItem.ContentBubble
    val interactionSource = remember { MutableInteractionSource() }

    // Hoisted because two targets report the same gesture: the row, and any bubble that installs a
    // tap target of its own and would otherwise consume the press before the row sees it.
    val select = bubble?.takeIf { it.isSelectable }?.let { target ->
        {
            vibrator.tick()
            onAction(ChatAction.ToggleSelection(target))
        }
    }
    // A double tap presents the strip alone, as iMessage's tapback does. Hoisted like select: a
    // bubble with a tap target of its own -- a cash bubble, a link card, a quote -- reports it too,
    // and holds its single tap for the double-tap timeout to tell the two apart. A button inside a
    // card is not given it, so it stays instant.
    val presentStrip = bubble?.takeIf { it.canReact }?.let { target ->
        {
            vibrator.tick()
            onAction(ChatAction.PresentReactionStrip(target))
        }
    }

    // The row answers the finger before the long-press resolves: it dips while held,
    // then springs up and stays lifted for as long as it is the selected message.
    val pressed by interactionSource.collectIsPressedAsState()
    val lift by animateFloatAsState(
        targetValue = when {
            selecting && raised -> 1.04f
            pressed && bubble?.isSelectable == true -> 0.97f
            else -> 1f
        },
        animationSpec = ChatAnimations.lift,
        label = "messageLift",
    )

    // Only the bubble lifts, as iOS lifts only its bubble view out of the cell. Anchored to the
    // bubble's own edge, as the insertion animation is, so it grows in place instead of sliding
    // inward.
    val liftModifier = Modifier.graphicsLayer {
        scaleX = lift
        scaleY = lift
        transformOrigin = if (isOutgoing) TransformOrigin(1f, 0.5f) else TransformOrigin(0f, 0.5f)
    }

    // The selected message's own pills stay behind the backdrop with the rest of the transcript,
    // so they take the same dim and blur the other rows do.
    val pillsBehindBackdrop = selecting && focused

    val swipe = rememberSwipeToReply(
        enabled = bubble != null &&
            !drawsNothing &&
            !selecting &&
            MessageCapability.Reply in bubble.capabilities,
        // A drag arms on the message, not beside it: on someone's avatar it is reaching for them,
        // and on the empty side of an outgoing row it is reaching for nothing. The one row that
        // leads with the bubble itself — an incoming message in a DM — keeps its leading edge live.
        leadingGutter = replyGutterFor(
            width = SenderGutterWidth,
            isFromSelf = bubble?.isFromSelf == true,
            showsSenderGutter = showsSenderGutter,
        ),
        onReply = { bubble?.let { onAction(ChatAction.ReplyTo(it)) } },
    )

    Box(
        modifier = Modifier
            .padding(bottom = bottomSpacing)
            .drawnMarker("message_row")
            .chatBackdrop(behind = !focused)
            // No row gestures while the backdrop is up: the rows are behind it, and a
            // press there would move the selection out from under the message the bar —
            // or the composer — is already acting on.
            .addIf(bubble != null && !selecting) {
                // Long-press is the whole row's gesture, not just the bubble's: a
                // bubble-sized target is harder to hit, and the top bar is what reports
                // the selection, so nothing about the row has to change. A bubble that
                // takes the press for its own tap target reports the same gesture back.
                Modifier.combinedClickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onLongClick = select,
                    onDoubleClick = presentStrip,
                    // select plays the tick; the platform's own long-press haptic on top of
                    // it is felt as a second buzz.
                    hapticFeedbackEnabled = false,
                    // Only reachable with the backdrop down, so the tap has nothing to
                    // dismiss but the keyboard.
                    onClick = { keyboard.hide() },
                )
            }
            // No swipe with the backdrop up either, and for the same reason: the bar is already
            // acting on a message.
            .then(swipe.modifier),
    ) {
        when (item) {
            is ChatListItem.DateSeparator -> Box(insertionModifier) {
                DateSeparatorRow(item.timestamp)
            }

            is ChatListItem.UnreadDivider -> Box(insertionModifier) {
                UnreadDividerRow(count = item.count, date = item.date)
            }

            is ChatListItem.EncryptedMarker -> Box(insertionModifier) {
                EncryptedMarkerRow(
                    above = item.above,
                    onClick = { onAction(ChatAction.OpenEncryptionInfo) },
                )
            }

            is ChatListItem.SystemMessage -> Box(insertionModifier) {
                SystemMessageRow(
                    text = item.text,
                    userLinks = item.userLinks,
                    onUserClick = { userId ->
                        onAction(ChatAction.OpenUserById(userId, isOwn = false))
                    },
                )
            }

            is ChatListItem.SharePayment -> if (shareRun != null) {
                Box(insertionModifier) { SharePaymentRow(run = shareRun) }
            }

            is ChatListItem.RequestNotice -> Box(insertionModifier) {
                RequestNoticeRow(item)
            }

            // A photo in the middle of a stack has nothing of its own to draw: the front row's
            // cards stand for it, and its row stays only so paging and keys are unchanged.
            is ChatListItem.ContentBubble -> if (stack?.role != PhotoStack.Role.Middle) {
                val effectiveStatus = effectiveReceiptStatus(item, otherReadPointer)
                // Bound to a local: `sender` is a property of another module's public API, so
                // Kotlin will not smart-cast it to non-null inside the branches below.
                val sender = item.sender
                val runStart = startsSenderRun(
                    current = item,
                    // Bounded: `peek` throws off the end of the snapshot, and the oldest loaded
                    // message has no item above it — a one-message transcript crashed here.
                    older = if (index + 1 < messages.itemCount) messages.peek(index + 1) else null,
                )
                // The name is hoisted out of the bubble column so the gutter beside it can
                // align to the top of the run's first bubble rather than to the top of the
                // name line. It carries the gutter's width as a leading inset to stay on the
                // edge it sat on when the column held it.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        // Only the viewer's own bubbles make way for the times: received ones sit
                        // clear of the column already, and their times join it where they are.
                        .addIf(reveal != null && item.isFromSelf) {
                            Modifier.graphicsLayer { translationX = -(reveal?.offsetPx() ?: 0f) }
                        },
                ) {
                    // A profile can arrive with no display name; drawing it would leave an empty
                    // line above the run. The avatar below still marks whose run it is.
                    val showsName = sender != null && runStart && sender.displayName.isNotBlank()
                    // The name's top in the window, so the strip clears the name rather than
                    // landing on it: the strip's gap is measured from the bubble otherwise.
                    var nameTop by remember { mutableStateOf<Int?>(null) }
                    if (sender != null && showsName) {
                        Text(
                            modifier = Modifier
                                .addIf(onBubbleBounds != null) {
                                    Modifier.onGloballyPositioned {
                                        nameTop = it.boundsInWindow().roundToIntRect().top
                                    }
                                }
                                .padding(
                                    start = senderNameInset(showsSenderGutter && !item.isFromSelf),
                                    bottom = ChatStyle.authorNameGap,
                                ),
                            text = sender.displayName,
                            style = CodeTheme.typography.caption.copy(
                                fontSize = ChatStyle.authorNameSize,
                                fontWeight = FontWeight.Normal,
                            ),
                            color = CodeTheme.colors.chat.quiet,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        // Both children start at the row's top, so the face lands level with the
                        // first bubble's top edge however tall the bubble turns out to be.
                        verticalAlignment = Alignment.Top,
                    ) {
                        // The gutter is reserved on every incoming row of a group, not only the
                        // labelled ones, so bubbles line up on the same left edge instead of stepping
                        // in and out as runs start. Keyed off the transcript rather than off this row's
                        // `sender`, which is also null while a member's profile is still resolving — a
                        // row that reserved no gutter would sit out at the inset and then jump inward
                        // when the name arrived.
                        if (showsSenderGutter && !item.isFromSelf) {
                            // The last photo of a stack with no caption draws nothing: its gutter
                            // keeps the column's inset but no height, or the empty row would open
                            // an avatar's height of space below the stack.
                            // The column holds the avatar and the gap after it (ChatStyle.authorGutterWidth).
                            val gutterSize = if (stack?.role == PhotoStack.Role.Last && item.plainText.isNullOrEmpty()) {
                                Modifier.requiredWidth(SenderGutterWidth)
                            } else {
                                Modifier.requiredWidth(SenderGutterWidth).requiredHeight(ChatStyle.authorAvatarSize)
                            }
                            Box(modifier = gutterSize) {
                                if (sender != null && runStart) {
                                    ContactAvatar(
                                        image = sender.picture,
                                        displayName = sender.initialsName.orEmpty(),
                                        access = BlobAccessContext.profile(sender.userId),
                                        modifier = Modifier
                                            .size(ChatStyle.authorAvatarSize)
                                            .clip(CircleShape)
                                            // A hairline ring, so a dark photo still reads as a circle.
                                            .border(ChatStyle.avatarStrokeWidth, CodeTheme.colors.chat.avatarStroke, CircleShape)
                                            // A selector for UI automation: every run's avatar carries it, so a
                                            // driver matches by id and index rather than a screen position.
                                            .testTag(TranscriptAvatarTag)
                                            // The picture is the only handle the transcript gives on
                                            // the person behind a bubble. Inert while the backdrop is
                                            // up, like every other target on the row.
                                            .addIf(!selecting) {
                                                Modifier.clickable {
                                                    onAction(ChatAction.ViewMemberProfile(sender.userId))
                                                }
                                            },
                                    )
                                }
                            }
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = if (item.isFromSelf) Alignment.End else Alignment.Start,
                        ) {
                            Box(insertionModifier.then(liftModifier)) {
                                val stripShown = selecting && focused && item.canReact &&
                                    quickReactionStrip.isNotEmpty()
                                ContentBubble(
                                    // The strip lines up with the bubble as drawn, which sits
                                    // inside a full-width layout, so it's measured here rather than
                                    // taken from the popup's anchor.
                                    modifier = Modifier
                                        .addIf(onBubbleBounds != null) {
                                            Modifier.onGloballyPositioned {
                                                onBubbleBounds?.invoke(it.boundsInWindow().roundToIntRect())
                                            }
                                        }
                                        .then(
                                            typingHandoff?.let {
                                                Modifier.growFromTypingDots(it.from, it.progress, it.contentAlpha)
                                            } ?: Modifier
                                        ),
                                    item = item,
                                    // The bubble's own targets go with the row's: a cash
                                    // bubble behind the backdrop would otherwise open token
                                    // info from under the bar.
                                    interactive = !selecting,
                                    // A bubble with a tap target of its own consumes the press,
                                    // so the row's long-press never reaches it. Handing it the
                                    // same gesture is what makes a cash bubble selectable.
                                    onLongClick = select,
                                    onDoubleClick = presentStrip,
                                    // Out of the dots' solo corners, as the dots never join a run;
                                    // it settles into its own run on the corner spring once grown.
                                    position = if (typingHandoff != null) {
                                        BubblePosition.Solo
                                    } else {
                                        bubblePositionOf(
                                            index,
                                            item,
                                            messages,
                                            separatorConfig,
                                            receiptAbove = receiptAbove,
                                            receiptBelow = showReceipt,
                                        )
                                    },
                                    attention = attention,
                                    stack = stack,
                                )

                                // What's left of the dots as the bubble grows out from under them.
                                if (typingHandoff != null) {
                                    TypingDots(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .graphicsLayer { alpha = typingHandoff.dotsAlpha() },
                                        background = Color.Transparent,
                                        border = Color.Transparent,
                                    )
                                }

                                // The quick strip lives above the message, only while it is the
                                // selected one — it replaces the backdrop's own reach for a
                                // reaction with something faster than opening the picker, and
                                // disappears the moment selection moves off.
                                if (stripShown) {
                                    QuickReactionStripPopup(
                                        entries = quickReactionStrip,
                                        bubbleBounds = stripAnchor?.let { anchor ->
                                            nameTop?.takeIf { showsName }
                                                ?.let { anchor.copy(top = minOf(anchor.top, it)) }
                                                ?: anchor
                                        },
                                        hugsTrailing = item.isFromSelf,
                                        onToggle = { emoji ->
                                            onAction(
                                                ChatAction.ToggleReaction(
                                                    messageId = item.messageId,
                                                    emoji = emoji,
                                                    fromStrip = true,
                                                )
                                            )
                                        },
                                        // Leave selection first, as iOS dismisses its context
                                        // menu, so the strip doesn't float over the picker.
                                        onOpenPicker = {
                                            onAction(ChatAction.ClearSelection)
                                            onAction(ChatAction.OpenReactionPicker(item.messageId))
                                        },
                                        // Clear of the selection bar, measured rather than
                                        // assumed: a guess at its height flipped the strip
                                        // below bubbles that had room above.
                                        minTop = maxOf(
                                            topBarBottom,
                                            WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
                                        ) + STRIP_BAR_GAP,
                                    )
                                }
                            }
                            // Same width as the bubble above it (decision 2) — sized by the same
                            // rule MessageBubble caps every bubble with, since the row doesn't
                            // expose its resolved width outward.
                            // Kept on screen while selecting, as iOS keeps them under its
                            // backdrop, but inert like every other target on the row.
                            //
                            // Once a message has pills the row stays composed, so the last one can
                            // animate out; a message that gets its first reaction while on screen
                            // has its row animate that pill in rather than just appear.
                            val pillsAtFirstComposition = remember(item.messageId) { item.reactionPills.isNotEmpty() }
                            val pillRowComposed = remember(item.messageId) { BooleanArray(1) }
                            if (item.reactionPills.isNotEmpty()) pillRowComposed[0] = true
                            // Only the front photo's pills show under a stack; the other members'
                            // stay on their messages and out of the transcript.
                            if (pillRowComposed[0] && (stack == null || stack.role == PhotoStack.Role.Front)) {
                                BoxWithConstraints(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .chatBackdrop(behind = pillsBehindBackdrop)
                                        .addIf(selecting) { Modifier.blockPointerInput() },
                                ) {
                                    ReactionPillRow(
                                        pills = item.reactionPills,
                                        canReact = item.canReact,
                                        onToggle = { emoji ->
                                            onAction(ChatAction.ToggleReaction(item.messageId, emoji))
                                        },
                                        onPillLongClick = {
                                            onAction(ChatAction.OpenReactors(item.messageId))
                                        },
                                        onOpenPicker = {
                                            onAction(ChatAction.OpenReactionPicker(item.messageId))
                                        },
                                        modifier = Modifier
                                            .align(if (item.isFromSelf) Alignment.TopEnd else Alignment.TopStart)
                                            .width(
                                                bubbleMaxWidth(
                                                    content = item.content,
                                                    rowWidth = maxWidth,
                                                    rowInset = CodeTheme.dimens.inset,
                                                ),
                                            ),
                                        alignEnd = item.isFromSelf,
                                        animateInitialPills = !pillsAtFirstComposition,
                                        canBoost = item.canBoost,
                                        onOpenBoost = {
                                            onAction(ChatAction.OpenBoost(item.messageId))
                                        },
                                    )
                                }
                            }
                            // An emoji-only message, or a card row, has no bubble, so its "Edited"
                            // marker has nowhere to sit inside the message and comes out here
                            // instead — on the same line as the receipt, and ahead of it, so the two
                            // read as one trailing note. It stands alone on rows that carry no
                            // receipt, which is every incoming one. A split message marks only its
                            // last row.
                            Row(verticalAlignment = Alignment.Top) {
                                if (item.isEdited && item.isLastRow && item.rememberRendersBare()) {
                                    Text(
                                        modifier = Modifier.padding(
                                            top = CodeTheme.dimens.grid.x1,
                                            end = CodeTheme.dimens.grid.x2,
                                        ),
                                        text = stringResource(R.string.label_edited),
                                        style = CodeTheme.typography.caption,
                                        color = CodeTheme.colors.textSecondary,
                                    )
                                }
                                AnimatedVisibility(
                                    visible = showReceipt && (effectiveStatus != null || reservesLine),
                                    // Only a line arriving on a row already on screen animates: a row
                                    // composed with its line (opening the chat, scrolling back) starts
                                    // visible. It grows on the same spring the line above shrinks on,
                                    // so the two rows trade height and the transcript holds still.
                                    enter = ChatAnimations.receiptEnter,
                                    exit = ChatAnimations.receiptExit,
                                ) {
                                    if (effectiveStatus != null || reservesLine) {
                                        Box(Modifier.graphicsLayer { alpha = receiptAlpha }) {
                                            ReceiptLabel(
                                                // A line held for a send still in flight is drawn as the
                                                // delivered line it will become, clear, so it measures the same.
                                                status = effectiveStatus.takeIf { drawsReceipt } ?: ReceiptStatus.SENT,
                                                readPointer = otherReadPointer,
                                                onRetryFailed = if (effectiveStatus == ReceiptStatus.FAILED) {
                                                    { onAction(ChatAction.RetryMessage(item)) }
                                                } else null,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // One time for a stack, on the row that draws its cards; the others would repeat it.
        val showsTime = stack == null || stack.role == PhotoStack.Role.Front
        if (showsTime && reveal != null && bubble != null && bubble.isLastRow && bubble.content !is MessageContent.Deleted) {
            RevealedTime(
                sentAt = bubble.timestamp,
                reveal = reveal,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }

        // Measured with the row, at its own size: on a row that draws nothing it would be all the
        // row's height, so it is left out there with the swipe it belongs to.
        if (!drawsNothing) {
            SwipeToReplyAffordance(
                progress = swipe::progress,
                pullBackPx = swipe::affordanceTranslationPx,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
    }
}

/**
 * A message's send time in the column the reveal drag opens at the trailing edge. Parked past the
 * screen's edge and slid in by the reveal's offset, so it arrives with the bubbles moving out of
 * its way; fades in with it, to the 60% white of the design.
 *
 * Silent to a screen reader: the bubble already speaks the full time, and the row merges this into
 * its click target, where it would be read a second time.
 */
@Composable
private fun RevealedTime(
    sentAt: Instant,
    reveal: TimestampRevealState,
    modifier: Modifier = Modifier,
) {
    Text(
        modifier = modifier
            // The row ends at the list's inset; the column's margin is measured from the screen's edge.
            .offset(x = ChatStyle.rowInset - REVEAL_COLUMN_MARGIN)
            .width(REVEAL_COLUMN_WIDTH)
            .graphicsLayer {
                translationX = reveal.shiftPx - reveal.offsetPx()
                alpha = REVEALED_TIME_ALPHA * reveal.progress()
            }
            .clearAndSetSemantics { },
        text = messageTimeOfDay(sentAt),
        style = CodeTheme.typography.caption,
        color = CodeTheme.colors.textMain,
        textAlign = TextAlign.End,
        maxLines = 1,
    )
}

private const val REVEALED_TIME_ALPHA = 0.6f

/**
 * The mark the swipe uncovers: a bare reply arrow in the gutter the row is opening, growing and
 * fading in as the drag approaches the distance that fires the reply (iOS chat v2 dropped its disc).
 *
 * Parked at a fixed offset rather than an animated one. The row it sits in is already translated by
 * the drag, so the two move together, and the constant is iOS's per-frame centre
 * (`affordanceInset + radius - maxTranslation`) restated as a leading edge, which drops the radius:
 * the circle lands 20dp from the row's leading edge at full travel, and off that edge — clipped by
 * the list, and transparent besides — at rest.
 *
 * [pullBackPx] is what stops it there. The row runs on past full travel under a hard swipe, and
 * riding that would carry the circle across the space the bubble is opening and out the other side;
 * cancelling the overshoot leaves it at the 20dp it was drawn for while the row keeps moving.
 */
@Composable
private fun SwipeToReplyAffordance(
    progress: () -> Float,
    pullBackPx: () -> Float,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .offset(x = AFFORDANCE_INSET - SWIPE_MAX_TRANSLATION)
            .size(AFFORDANCE_SIZE)
            .graphicsLayer {
                val fraction = progress()
                translationX = pullBackPx()
                alpha = fraction
                // Grows from about a third of its size to full as the drag reaches the threshold,
                // matching iOS ChatSwipeToReply.arrowStartScale.
                scaleX = 0.35f + 0.65f * fraction
                scaleY = 0.35f + 0.65f * fraction
            }
            .clip(CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        // Decorative: the gesture it marks is already reachable from the selection bar, which is
        // what a screen reader drives the reply from.
        FlipcashIcon(
            icon = CentralIcon.arrowShareLeftFilled,
            size = ChatStyle.replyIconSize,
            tint = CodeTheme.colors.chat.replyIcon,
        )
    }
}

/**
 * Where the sender's name starts, measured from the row's leading edge: indented by the bubble's
 * text inset so it lines up with the text below it rather than with the bubble's edge, past the
 * avatar column on a row that reserves one.
 */
internal fun senderNameInset(showsGutter: Boolean): Dp =
    if (showsGutter) SenderGutterWidth + ChatStyle.bubblePaddingX else ChatStyle.bubblePaddingX

/** Between the top bar and the highest the quick strip goes. */
internal val STRIP_BAR_GAP = 8.dp

private val AFFORDANCE_SIZE = 32.dp
private val AFFORDANCE_INSET = 20.dp
private val SWIPE_MAX_TRANSLATION = 64.dp

@Composable
private fun bottomSpacingFor(
    index: Int,
    item: ChatListItem,
    messages: LazyPagingItems<ChatListItem>,
    config: SeparatorConfig,
    carriesReceipt: Boolean,
): Dp {
    // index-1 is the item below (newer) in reverseLayout
    val gap = rowGapBelow(item, if (index > 0) messages.peek(index - 1) else null, config, carriesReceipt)
    return when (gap) {
        RowGap.Tight -> ChatStyle.runGap
        RowGap.Normal -> ChatStyle.momentGap
        RowGap.Wide -> ChatStyle.speakerGap
    }
}

/** The three gaps the transcript puts between rows, resolved to [ChatStyle.runGap], `momentGap` and `speakerGap`. */
internal enum class RowGap { Tight, Normal, Wide }

/**
 * The gap under [item], where [below] is the row drawn beneath it — the newer message, `peek(index
 * - 1)` under `reverseLayout`.
 *
 * A change of author opens the widest gap, because that is where the next run's name and picture
 * go. `isFromSelf` alone used to stand in for the author, which is right in a DM and wrong in a
 * group: two members' messages are both incoming, so a whole conversation between them ran at the
 * tight same-sender gap.
 *
 * Pure so it can be tested without a `PagingData`, like [startsSenderRun]: the peek belongs to the
 * caller.
 */
internal fun rowGapBelow(
    item: ChatListItem,
    below: ChatListItem?,
    config: SeparatorConfig,
    carriesReceipt: Boolean = false,
): RowGap {
    below ?: return RowGap.Tight

    // Separator or unread divider adjacent → normal gap
    if (item !is ChatListItem.ContentBubble || below !is ChatListItem.ContentBubble) {
        return RowGap.Normal
    }

    return when {
        !item.isSameAuthorAs(below) -> RowGap.Wide
        // Same sender, outside grouping window → normal
        !config.isGrouped(item.timestamp, below.timestamp) -> RowGap.Normal
        // A status line under [item] ends the run, so the pair takes the normal gap
        carriesReceipt -> RowGap.Normal
        // Same sender, close together → tight
        else -> RowGap.Tight
    }
}

/**
 * Whether [current] is the bubble that wears its sender's name and picture — the top of a run.
 *
 * `older` is the item drawn *above* [current] — under `reverseLayout` that is `peek(index + 1)`,
 * the mirror of [bottomSpacingFor]'s `index - 1`. A run is attributed at its top, so the bubble
 * that starts one is the one whose upper neighbour came from someone else.
 *
 * Keyed off `authorId` rather than off the resolved `sender`, so the runs hold their shape from the
 * first frame: a group's profile map arrives after the first page, and until it does every member's
 * bubble has a null `sender`.
 *
 * Pure so it can be tested without a `PagingData`: the peek belongs to the caller.
 */
internal fun startsSenderRun(current: ChatListItem.ContentBubble, older: ChatListItem?): Boolean {
    val author = current.authorId ?: return false
    val olderBubble = older as? ChatListItem.ContentBubble ?: return true
    return olderBubble.authorId != author
}

/** Swallows every press before the children see it, so their own targets never fire. */
private fun Modifier.blockPointerInput(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}
