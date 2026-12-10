package com.flipcash.shared.chat.ui.media

// kmp-audit: needs a bubble or link card that renders CodeButton, which lives in :ui:components androidMain (RuntimeShader frosted glass)

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.max
import androidx.compose.foundation.shape.RoundedCornerShape
import com.flipcash.shared.chat.ui.BubbleDefaults
import com.flipcash.shared.chat.ui.bubbleCorners
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.Dp
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.getcode.theme.CodeTheme
import com.getcode.theme.ProvideColorScheme
import com.flipcash.shared.chat.ui.BubbleCorners
import com.flipcash.services.chat.BlobOpenFailure
import com.flipcash.services.models.chat.MediaItemRendition
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.shared.chat.media.ChatPhoto
import com.flipcash.shared.chat.media.SentPhotoPreviews
import com.flipcash.shared.chat.media.ChatPhotoUnavailable
import com.flipcash.shared.chat.media.MediaSendProgress
import com.flipcash.shared.chat.models.ChatAction
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.ui.mediaBody
import com.flipcash.shared.chat.models.LinkCard
import com.flipcash.shared.chat.models.isAloneIn
import com.flipcash.shared.chat.models.ChatQuote
import com.flipcash.shared.chat.models.LocalChatActionHandler
import com.flipcash.shared.chat.models.ReceiptStatus
import com.flipcash.shared.chat.ui.Bubble
import com.flipcash.shared.chat.ui.BubblePosition
import com.flipcash.shared.chat.ui.ChatQuotePanel
import com.flipcash.shared.chat.ui.darkNameColor
import com.getcode.utils.TraceType
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.shared.chat.models.PhotoMessageContext
import com.flipcash.shared.chat.models.PhotoStack
import androidx.compose.ui.unit.dp
import com.getcode.utils.trace

/**
 * Progress of the photo messages this device is sending, by pending client id hex. A getter, not a
 * map, so a bubble reads only its own entry and a tick on one upload doesn't recompose the others.
 */
val LocalChatMediaProgress = staticCompositionLocalOf<() -> Map<String, MediaSendProgress>> { { emptyMap() } }

/** The photo this row draws: the message's own, or the one a reply carries. */
/**
 * How a photo row in [chatId] draws and opens, or null when [this] holds no photo. Carries the real
 * sender, own id included: a sealed photo's key roles depend on it.
 */
fun ChatMessage.photoContext(chatId: ChatId, previewing: Boolean): PhotoMessageContext? =
    if (content.none { it.photoBody() != null }) null
    else PhotoMessageContext(
        chatId = chatId,
        senderId = senderId,
        sealed = encryption != null,
        redacted = redacted,
        previewing = previewing,
    )

fun MessageContent.photoBody(): MessageContent.Media? = mediaBody()

/**
 * The full-size photo a selected [bubble] saves to the gallery, built the way the bubble builds the
 * viewer's model, or null when there is nothing to save: no photo, a photo drawn only as its BlurHash,
 * or a pending send whose blob is not on the server yet.
 */
fun savablePhoto(bubble: ChatListItem.ContentBubble): ChatPhoto? {
    val info = bubble.photo?.takeUnless { it.blurhashOnly } ?: return null
    val item = bubble.content.photoBody()?.items?.firstOrNull() ?: return null
    val rendition = item.rendition(MediaItemRendition.Role.ORIGINAL) ?: item.renditions.firstOrNull() ?: return null
    if (rendition.blobId.bytes.isEmpty()) return null
    return ChatPhoto(info.chatId, rendition, info.senderId, info.sealed, info.redacted)
}

/**
 * What Save All on a card stack saves: the [photos] of its members that can be saved, oldest first,
 * and the [total] that should have been, which leaves out redacted photos as Save Photo does.
 */
data class StackSave(val photos: List<ChatPhoto>, val total: Int)

/**
 * What Save All saves for the row [stack] resolved, or null when it offers no Save All: only a
 * stack's front row does, as on iOS, so a long press on the caption below offers Save Photo alone.
 */
fun savableStack(stack: PhotoStack?): StackSave? {
    if (stack?.role != PhotoStack.Role.Front) return null
    val shown = stack.members.filter { it.photo?.redacted != true }
    return StackSave(photos = shown.mapNotNull(::savablePhoto), total = shown.size)
}

/**
 * What a tap on [item]'s photo asks for: its viewer, with the photos of its card stack to page
 * through when it fronts one, or just itself.
 */
internal fun openPhotoAction(item: ChatListItem.ContentBubble, stack: PhotoStack?): ChatAction.OpenPhoto =
    ChatAction.OpenPhoto(item, stack?.members ?: listOf(item))

/** Whether a tap on a photo opens the viewer: only one that is showing, delivered, and loaded. */
internal fun canOpenPhoto(blurhashOnly: Boolean, failed: Boolean, unavailable: Boolean): Boolean =
    !blurhashOnly && !failed && !unavailable

/**
 * Whether [error] means the photo can't be drawn. A key that has not arrived yet can still open
 * later, so it leaves the BlurHash up instead.
 */
internal fun isPhotoUnavailable(error: Throwable): Boolean {
    val unavailable = generateSequence(error) { it.cause }.filterIsInstance<ChatPhotoUnavailable>().firstOrNull()
    return when (unavailable) {
        null -> true // Coil could not decode what it was given.
        is ChatPhotoUnavailable.Open -> unavailable.reason != BlobOpenFailure.KeyPending
        else -> true
    }
}

internal fun MediaSendProgress.toPhase(): ChatPhotoPhase = when (this) {
    MediaSendProgress.Preparing -> ChatPhotoPhase.Preparing
    is MediaSendProgress.Uploading -> ChatPhotoPhase.Uploading(fraction)
    MediaSendProgress.Processing -> ChatPhotoPhase.Processing
    MediaSendProgress.Sending -> ChatPhotoPhase.Sending
    MediaSendProgress.Sent -> ChatPhotoPhase.Sent
    is MediaSendProgress.Failed -> ChatPhotoPhase.Failed
}

/**
 * A photo message in the transcript, with its citation above it when it is a reply and its caption
 * under it. See [ChatPhotoBubble] for the drawing.
 */
@Composable
internal fun MediaMessageBubble(
    item: ChatListItem.ContentBubble,
    body: MessageContent.Media,
    position: BubblePosition,
    maxWidth: Dp,
    modifier: Modifier = Modifier,
    quote: ChatQuote? = null,
    onQuoteClick: (() -> Unit)? = null,
    onMentionClick: ((String) -> Unit)? = null,
    linkCard: LinkCard? = null,
    interactive: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    onDoubleClick: (() -> Unit)? = null,
    stack: PhotoStack? = null,
) {
    // A photo in the middle of a stack is drawn by the card on top of it. It keeps its row, so the
    // list's keys and paging are unchanged, but the row has nothing of its own to show.
    if (stack?.role == PhotoStack.Role.Middle) return
    // The last photo's row draws what is its own: the caption, which stays on the last message,
    // and not the photo, which is on the card.
    if (stack?.role == PhotoStack.Role.Last) {
        StackCaption(item, body, maxWidth, modifier, onMentionClick, linkCard, interactive, onLongClick, onDoubleClick)
        return
    }
    val position = if (stack != null) BubblePosition.Solo else position
    val actionHandler = LocalChatActionHandler.current
    val caption = body.caption?.text
    // Whether the caption is only the link, so the card stands in for it as it does in text.
    val cardAlone = remember(linkCard, caption) {
        linkCard != null && caption != null && linkCard.isAloneIn(caption)
    }
    val mediaItem = body.items.firstOrNull()
    val rendition = mediaItem?.let { it.rendition(MediaItemRendition.Role.ORIGINAL) ?: it.renditions.firstOrNull() }
    // The bubble draws the smallest server rendition that fills it, not the original: originals run
    // to several megabytes, and on a slow link the BlurHash stays up for the whole download.
    val bubblePx = with(LocalDensity.current) { maxWidth.roundToPx() }
    val bubbleRendition = mediaItem?.let { bubblePhotoRendition(it, bubblePx) }
    val image = rendition?.blob?.image
    val info = item.photo
    // The optimistic row has no blob id yet and the staged file as its URL.
    val localUri = rendition?.takeIf { it.blobId.bytes.isEmpty() }?.blob?.downloadUrl?.takeIf { it.isNotEmpty() }
    // A photo sent from this process: its decoded copy is drawn from the first frame, through the
    // swap from the staged file to the stored blob, instead of the BlurHash.
    val sentPreview = remember(item.pendingClientIdHex) {
        item.pendingClientIdHex?.let(SentPhotoPreviews::forMessage)?.let(::decodeSentPreview)
    }
    val fullModel = remember(rendition, info) {
        if (rendition == null || info == null || localUri != null) null
        else ChatPhoto(info.chatId, rendition, info.senderId, info.sealed, info.redacted)
    }
    val model = remember(bubbleRendition, fullModel) {
        if (fullModel == null || bubbleRendition == null) null else fullModel.copy(rendition = bubbleRendition)
    }

    val progressOf = LocalChatMediaProgress.current
    val progress by remember(item.pendingClientIdHex) {
        derivedStateOf { item.pendingClientIdHex?.let { progressOf()[it] } }
    }
    // A stack's front photo shows how the whole send is going, not only its own photo.
    val memberHexes = remember(stack) { stack?.members?.map { it.pendingClientIdHex } }
    val overlayProgress by remember(memberHexes) {
        derivedStateOf {
            if (memberHexes == null) progress
            else MediaSendProgress.ofSend(memberHexes.map { hex -> hex?.let { progressOf()[it] } })
        }
    }
    // The viewer draws stored photos only, so a stack opens once every photo in it is confirmed.
    val stackSending = stack?.members?.any { it.receiptStatus == ReceiptStatus.SENDING } == true
    val denied = item.receiptStatus == ReceiptStatus.DENIED
    val failed = denied || item.receiptStatus == ReceiptStatus.FAILED || progress is MediaSendProgress.Failed
    // A denied or terminal failure still renders as failed, but a tap can't fix it.
    val retryable = !denied && (progress as? MediaSendProgress.Failed)?.retryable != false

    var loadError by remember(model) { mutableStateOf<Throwable?>(null) }
    val unavailable = loadError?.let(::isPhotoUnavailable) == true
    val blurhashOnly = info?.blurhashOnly == true

    val onClick: (() -> Unit)? = when {
        !interactive -> null
        failed -> if (retryable) ({ actionHandler(ChatAction.RetryMessage(item)) }) else null
        canOpenPhoto(blurhashOnly, failed = false, unavailable = unavailable) && localUri == null && !stackSending ->
            ({ actionHandler(openPhotoAction(item, stack)) })
        else -> null
    }

    // The cards behind the front one: the photos that follow it, up to two.
    val look = remember(stack, bubblePx) { stack?.let { it.look(bubblePx) } }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x1),
        horizontalAlignment = if (item.isFromSelf) Alignment.End else Alignment.Start,
    ) {
        Box {
        ChatPhotoBubble(
            isFromSelf = item.isFromSelf,
            maxWidth = maxWidth,
            imageWidth = image?.width,
            imageHeight = image?.height,
            blurHash = image?.blurhash?.takeIf { it.isNotEmpty() },
            model = model,
            localModel = localUri,
            sentPreview = sentPreview,
            caption = body.caption?.text,
            // Only the caption is ever edited, so the caption bubble carries the marker.
            captionEdited = item.isEdited && item.isLastRow,
            mentions = item.mentions,
            onMentionClick = onMentionClick,
            linkCard = linkCard,
            cardAlone = cardAlone,
            // Gated with the bubble's own gestures, as a text bubble's card is.
            onCardLongClick = onLongClick,
            onCardDoubleClick = onDoubleClick,
            interactive = interactive,
            redacted = item.redacted,
            position = position,
            blurhashOnly = blurhashOnly,
            unavailable = unavailable,
            progress = overlayProgress?.let { p ->
                { ChatPhotoProgressOverlay(p.toPhase()) }
            },
            photoModifier = Modifier.chatPhotoSource(
                // A photo this device is still sending has no model and cannot open.
                messageId = item.messageId.takeIf { onClick != null && !failed },
                model = model,
                fullModel = fullModel,
                imageWidth = image?.width,
                imageHeight = image?.height,
                corners = bubblePhotoCorners(
                    position = position
                        .let { if (caption.drawsCaptionBubble()) it.withCaptionBelow() else it },
                    isFromSelf = item.isFromSelf,
                ),
            ),
            onClick = onClick,
            onLongClick = onLongClick,
            onDoubleClick = onDoubleClick,
            onLoadError = {
                trace(tag = "MediaMessageBubble", message = "Photo failed to load: ${it.message}", type = TraceType.Log)
                loadError = it
            },
            stack = look,
        )
            // The citation rides on the photo rather than in a bubble of its own above it, so the
            // reply reads as one message. Matched to the photo's box, not the row, so a long quote
            // wraps inside the photo instead of measuring against the row's full width.
            if (quote != null) {
                // Inset to the front card, so on a stack the citation sits on it rather than the fan.
                val frontPadding = if (look != null) {
                    val box = ChatMediaBubbleSizing.stackSize(maxWidth.value)
                    photoStackFrontPadding(look, box.width, box.height)
                } else {
                    PaddingValues(0.dp)
                }
                Box(Modifier.matchParentSize().padding(frontPadding)) {
                    // Tighter than a text reply's surround: at the bubble's 12dp corner an 8dp gap
                    // leaves the chip a 4dp corner, which reads as square rather than parallel.
                    val inset = CodeTheme.dimens.staticGrid.x1
                    val chip = photoQuoteCorners(
                        photoTopStart = bubbleCorners(position, item.isFromSelf).topStart,
                        large = BubbleDefaults.cornerLarge,
                        small = BubbleDefaults.cornerSmall,
                        inset = inset,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(PhotoQuoteDefaults.maxWidthFraction)
                            .padding(inset),
                    ) {
                        // Over the photo, so it keeps the dark ground and ink in either appearance (iOS).
                        ProvideColorScheme(FlipcashDarkColors) {
                            // Near-opaque so the snippet reads on any photo, light or dark.
                            val ground = CodeTheme.colors.backgroundMain.copy(alpha = PhotoQuoteDefaults.groundAlpha)
                            ChatQuotePanel(
                                modifier = Modifier.testTag(PHOTO_QUOTE_TAG),
                                quote = quote,
                                shape = RoundedCornerShape(chip.topStart, chip.topEnd, chip.bottomEnd, chip.bottomStart),
                                ground = ground,
                                // Read against the ground as if the photo under it were the transcript.
                                darkName = quote.darkNameColor(ink = CodeTheme.colors.textMain, bubble = ground),
                                onClick = onQuoteClick,
                                onLongClick = onLongClick,
                                onDoubleClick = onDoubleClick,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * The caption of the last photo in a card stack, drawn under the stack as a bubble of its own. The
 * caption stays on the last message, so a long press here acts on that message and not on the
 * front photo the stack's own press resolves to.
 */
@Composable
private fun StackCaption(
    item: ChatListItem.ContentBubble,
    body: MessageContent.Media,
    maxWidth: Dp,
    modifier: Modifier,
    onMentionClick: ((String) -> Unit)?,
    linkCard: LinkCard?,
    interactive: Boolean,
    onLongClick: (() -> Unit)?,
    onDoubleClick: (() -> Unit)?,
) {
    val caption = body.caption?.text
    if (caption.isNullOrEmpty()) return
    val cardAlone = remember(linkCard, caption) { linkCard != null && linkCard.isAloneIn(caption) }
    ChatPhotoBubble(
        isFromSelf = item.isFromSelf,
        maxWidth = maxWidth,
        imageWidth = null,
        imageHeight = null,
        blurHash = null,
        modifier = modifier.padding(top = CodeTheme.dimens.staticGrid.x1),
        caption = caption,
        captionEdited = item.isEdited && item.isLastRow,
        mentions = item.mentions,
        onMentionClick = onMentionClick,
        linkCard = linkCard,
        cardAlone = cardAlone,
        onCardLongClick = onLongClick,
        onCardDoubleClick = onDoubleClick,
        interactive = interactive,
        redacted = item.redacted,
        position = BubblePosition.Solo,
        onLongClick = onLongClick,
        onDoubleClick = onDoubleClick,
        drawsPhoto = false,
    )
}

/** What [stack] draws behind its front card, sized to load at [bubblePx]. */
private fun PhotoStack.look(bubblePx: Int): PhotoStackLook {
    val others = members.drop(1)
    // One card behind per photo after the front one, up to two: a pair draws one.
    return PhotoStackLook(
        count = count,
        behind = others.take(PhotoStackLook.behindCount(count)).map { stackCardOf(it, bubblePx) },
    )
}

private fun stackCardOf(bubble: ChatListItem.ContentBubble, bubblePx: Int): StackCardPhoto {
    val item = bubble.content.photoBody()?.items?.firstOrNull()
    val info = bubble.photo
    val rendition = item?.let { bubblePhotoRendition(it, bubblePx) }
    val blurHash = item?.rendition(MediaItemRendition.Role.ORIGINAL)?.blob?.image?.blurhash?.takeIf { it.isNotEmpty() }
    // A photo still sending has no blob yet and the staged file as its URL, which the card draws.
    val localUri = rendition?.takeIf { it.blobId.bytes.isEmpty() }?.blob?.downloadUrl?.takeIf { it.isNotEmpty() }
    // A photo drawn only as its BlurHash, or with neither a stored blob nor a staged file, draws as
    // the BlurHash.
    val model = if (localUri != null || info == null || info.blurhashOnly || rendition == null || rendition.blobId.bytes.isEmpty()) {
        null
    } else {
        ChatPhoto(info.chatId, rendition, info.senderId, info.sealed, info.redacted)
    }
    return StackCardPhoto(blurHash, model, localUri)
}

/** The quote a photo reply carries, drawn over the photo's top corner. */
internal const val PHOTO_QUOTE_TAG = "chat_photo_quote"

private object PhotoQuoteDefaults {
    /** The share of the photo's width a citation may take, so some of the photo always shows beside it. */
    const val maxWidthFraction = 0.8f
    const val groundAlpha = 0.85f
}

/**
 * The chip's corners, concentric with the photo it sits on: the corner nested in the photo's
 * top-start follows that corner less the inset, so the gap holds round the turn whether the photo
 * is rounded or flattened by its group. The other three are free-standing and take the radius a
 * rounded corner would give, so a solo photo's chip is uniform. Floored at the flattened radius,
 * as the text reply's panel is.
 */
internal fun photoQuoteCorners(photoTopStart: Dp, large: Dp, small: Dp, inset: Dp): BubbleCorners {
    val free = max(large - inset, small)
    return BubbleCorners(max(photoTopStart - inset, small), free, free, free)
}

