package com.flipcash.shared.chat.ui.media

import com.flipcash.shared.chat.reactions.ReactionStrip
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.getcode.theme.Black50
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import coil3.request.ImageRequest
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_chat_media_position
import com.flipcash.shared.chat.media.ChatPhoto
import com.getcode.theme.CodeTheme
import com.getcode.theme.StayDarkSystemBars
import org.jetbrains.compose.resources.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

// The attach card's spring (iOS `attachCard`, 0.30s, no bounce): iOS's zoom transition does not
// overshoot either, and a photo that does would carry past the screen.
private const val DAMPING = 1f
private const val STIFFNESS = 439f

/**
 * The open, drag and close of the photo overlay, as one progress and one pull.
 *
 * [progress] is 0 with the photo on its bubble and 1 with it open. The frame lerps between the
 * bubble's rect, looked up live so it can move, and an anchor: the fitted rect, shrunk and moved by
 * the pull while the finger is down. Closing freezes the anchor where the finger left it and runs
 * [progress] back to 0, so it is one spring in either direction and is never retargeted per frame.
 */
@Stable
internal class ChatPhotoPresentation(
    private val scope: CoroutineScope,
    private val lookup: () -> Rect?,
    private val sourceCorners: ChatPhotoCorners,
    private val transcript: () -> Rect?,
    private val content: () -> Size,
    private val density: Float,
    private val reduceMotion: Boolean,
    private val onClosed: () -> Unit,
) {
    /** The overlay's size, and where its origin sits in the root the bubbles report in. */
    var container by mutableStateOf(Size.Zero)
    var origin: Offset = Offset.Zero

    var closing by mutableStateOf(false)
        private set

    private val progress = Animatable(0f)
    private val pull = Animatable(Offset.Zero, Offset.VectorConverter)
    private var frozen: Frozen? by mutableStateOf(null)
    private var hasSource = true
    private var lastSource: Rect? = null

    private class Frozen(val rect: Rect, val pull: Float)

    init {
        hasSource = readSource() != null
    }

    private fun readSource(): Rect? {
        val bounds = lookup()?.translate(-origin) ?: return null
        val usable = container == Size.Zero || ChatPhotoTransition.sourceUsable(bounds, container)
        return if (usable) bounds.also { lastSource = it } else null
    }

    fun frame(): ChatMediaFrame {
        val size = container
        if (size == Size.Zero) return ChatMediaFrame.Hidden
        val source = if (hasSource) readSource() ?: lastSource else null
        val open = ChatPhotoTransition.fittedRect(size, content())
        val held = frozen
        val anchor: Rect
        val t: Float
        if (held != null) {
            anchor = held.rect
            t = held.pull
        } else {
            val offset = pull.value
            t = ChatPhotoTransition.dragProgress(offset, size.height)
            anchor = ChatPhotoTransition.draggedRect(open, offset, t)
        }
        return ChatPhotoTransition.frame(
            source = source,
            sourceCorners = sourceCorners,
            anchor = anchor,
            anchorPull = t,
            progress = progress.value,
            transcript = transcript()?.translate(-origin),
            container = size,
        )
    }

    suspend fun open() {
        if (reduceMotion) progress.snapTo(1f) else progress.animateTo(1f, spring(DAMPING, STIFFNESS, 0.001f))
    }

    fun onPull(delta: Offset) {
        if (closing) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) { pull.snapTo(pull.value + delta) }
    }

    /** Called when the finger lifts after a pull, with its [velocity] in px per second. */
    fun onPullEnd(velocity: Offset) {
        if (closing) return
        if (ChatPhotoTransition.shouldDismiss(pull.value, velocity, container.height, density)) {
            dismiss()
        } else {
            scope.launch {
                if (reduceMotion) pull.snapTo(Offset.Zero) else pull.animateTo(Offset.Zero, spring(DAMPING, STIFFNESS))
            }
        }
    }

    /** Animates the photo back into its bubble, looked up again now, then reports [onClosed]. */
    fun dismiss() {
        if (closing) return
        val size = container
        val open = ChatPhotoTransition.fittedRect(size, content())
        val offset = pull.value
        val t = ChatPhotoTransition.dragProgress(offset, size.height)
        frozen = Frozen(ChatPhotoTransition.draggedRect(open, offset, t), t)
        hasSource = readSource() != null
        closing = true
        scope.launch {
            if (reduceMotion) progress.snapTo(0f) else progress.animateTo(0f, spring(DAMPING, STIFFNESS, 0.001f))
            onClosed()
        }
    }
}

/** One photo of a card stack the viewer pages through: its message, and what it loads in full. */
class ChatPhotoPage(val messageId: Long, val model: ChatPhoto?)

internal const val PHOTO_COUNTER_TAG = "chat_photo_counter"
internal const val PHOTO_PAGER_TAG = "chat_photo_pager"

/**
 * The photo of message [messageId], opened over the chat: it grows out of its bubble in [sources],
 * drags back into it, and goes when it lands. Compose it above the whole screen with the chat
 * still live underneath, only while a photo is open.
 *
 * [onReply] and [onForward] are null when the message cannot be replied to or linked.
 * [onSaveResult] reports whether a save reached the gallery, for the host to tell the user.
 *
 * [pages] is the set a card stack opens, oldest first, [messageId] being the first: the viewer pages
 * through it with a counter, [onPageChange] reports the page on screen so the host can act on its
 * message, and the open and close transition stays anchored to [messageId]'s bubble, the front card.
 * Empty or a single page is the plain viewer.
 *
 * The caller hides the keyboard first, so the bubble the photo grows from is where it will rest.
 */
@Composable
fun ChatPhotoOverlay(
    messageId: Long,
    sources: ChatPhotoSources,
    onClosed: () -> Unit,
    onSaveResult: (saved: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onReact: ((emoji: String) -> Unit)? = null,
    reactionStrip: List<ReactionStrip.Entry> = emptyList(),
    ownReactions: List<String> = emptyList(),
    onOpenPicker: () -> Unit = {},
    onReply: (() -> Unit)? = null,
    onForward: (() -> Unit)? = null,
    reduceMotion: Boolean = rememberReducedMotion(),
    pages: List<ChatPhotoPage> = emptyList(),
    onPageChange: (Int) -> Unit = {},
) {
    val source = remember(messageId) { sources.sourceOf(messageId) }
    if (source == null) {
        LaunchedEffect(messageId) { onClosed() }
        return
    }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val context = LocalContext.current
    val currentOnClosed by rememberUpdatedState(onClosed)
    val pageCount = pages.size.coerceAtLeast(1)
    val zoomStates = remember(messageId, pageCount) { List(pageCount) { ChatMediaZoomState() } }
    val zoomState = zoomStates[0]
    val pagerState = rememberPagerState { pageCount }
    val currentOnPageChange by rememberUpdatedState(onPageChange)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { currentOnPageChange(it) }
    }
    val windowSize = LocalWindowInfo.current.containerSize

    val presentation = remember(messageId) {
        ChatPhotoPresentation(
            scope = scope,
            lookup = { source.boundsInRoot() },
            sourceCorners = source.corners,
            transcript = { sources.transcript },
            content = {
                source.imageSize
                    ?: zoomState.content.takeIf { it.width > 0f && it.height > 0f }
                    ?: Size.Zero
            },
            density = density,
            reduceMotion = reduceMotion,
            onClosed = { currentOnClosed() },
        ).also { it.container = Size(windowSize.width.toFloat(), windowSize.height.toFloat()) }
    }

    // Hidden in the composition that adds the overlay and shown in the one that removes it, so the
    // bubble and the photo are never both drawn, and never both missing.
    DisposableEffect(sources, messageId) {
        sources.hiddenId = messageId
        onDispose { if (sources.hiddenId == messageId) sources.hiddenId = null }
    }
    var painter by remember(messageId) { mutableStateOf<Painter?>(null) }
    DisposableEffect(sources, presentation, painter) {
        val landing = painter?.let { ChatPhotoLanding(it, presentation::frame) { presentation.origin } }
        sources.landing = landing
        onDispose { if (sources.landing === landing) sources.landing = null }
    }
    LaunchedEffect(presentation) { presentation.open() }
    // The photo always lands back on the front card, the one the stack draws in front: from another
    // page it first returns to the front photo, then flies into the card.
    val dismissToFront: () -> Unit = {
        if (pagerState.currentPage == 0) {
            presentation.dismiss()
        } else {
            scope.launch {
                pagerState.scrollToPage(0)
                presentation.dismiss()
            }
        }
    }
    BackHandler { dismissToFront() }

    // The bubble already has the photo cached at its own size: draw that until the full one lands.
    val request = remember(source) {
        ImageRequest.Builder(context)
            .data(source.fullModel)
            .placeholderMemoryCacheKey(source.model.cacheKey)
            .build()
    }
    var fullImageLoaded by remember(messageId) { mutableStateOf(false) }
    // One chrome state for every page, so paging keeps the controls as the viewer left them.
    val chromeVisible = remember(messageId) { mutableStateOf(false) }
    // Save is for the photo on screen, which is the stack's other pages' own models past the first.
    val save = rememberSavePhoto(
        if (pagerState.currentPage == 0) source.fullModel else pages.getOrNull(pagerState.currentPage)?.model,
        onSaveResult,
    )

    // The viewer's black ground fills the window, so the bars draw light icons until it closes.
    if (!presentation.closing) StayDarkSystemBars()

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { presentation.container = Size(it.width.toFloat(), it.height.toFloat()) }
            .onGloballyPositioned { presentation.origin = it.positionInRoot() },
    ) {
        val viewer: @Composable (page: Int) -> Unit = { page ->
            if (page == 0) {
        ChatMediaViewer(
            model = request,
            fullImageLoaded = fullImageLoaded,
            onFullImageLoaded = { fullImageLoaded = true },
            onSave = save,
            // Reply leaves the photo, back into its bubble, as the composer's strip opens.
            onReply = onReply?.let { reply -> { dismissToFront(); reply() } },
            // Forward and the picker, like Reply, leave the photo before their screen opens.
            onForward = onForward?.let { forward -> { dismissToFront(); forward() } },
            onReact = onReact,
            reactionStrip = reactionStrip,
            ownReactions = ownReactions,
            onOpenPicker = { dismissToFront(); onOpenPicker() },
            onDismiss = dismissToFront,
            zoomState = zoomState,
            reduceMotion = reduceMotion,
            frame = presentation::frame,
            onPull = presentation::onPull,
            onPullEnd = presentation::onPullEnd,
            interactive = !presentation.closing,
            onPainter = { painter = it },
            chromeVisible = chromeVisible,
        )
            } else {
                val model = pages[page].model
                val pageRequest = remember(model) { ImageRequest.Builder(context).data(model).build() }
                var loaded by remember(model) { mutableStateOf(false) }
                ChatMediaViewer(
                    model = pageRequest,
                    fullImageLoaded = loaded,
                    onFullImageLoaded = { loaded = true },
                    onSave = save,
                    onReply = onReply?.let { reply -> { dismissToFront(); reply() } },
                    onForward = onForward?.let { forward -> { dismissToFront(); forward() } },
                    onReact = onReact,
                    reactionStrip = reactionStrip,
                    ownReactions = ownReactions,
                    onOpenPicker = { dismissToFront(); onOpenPicker() },
                    onDismiss = dismissToFront,
                    zoomState = zoomStates[page],
                    reduceMotion = reduceMotion,
                    interactive = !presentation.closing,
                    chromeVisible = chromeVisible,
                )
            }
        }
        if (pageCount > 1) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize().testTag(PHOTO_PAGER_TAG),
                // A zoomed photo pans under the finger; the pager waits for it to be back at fit.
                userScrollEnabled = !zoomStates[pagerState.currentPage].isZoomed && !presentation.closing,
                beyondViewportPageCount = 1,
            ) { page -> viewer(page) }
            // Level with the close button, and on a pill of its own: it shows while the rest of the
            // chrome is hidden, so it cannot lean on the chrome's shade to read over a light photo.
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = CodeTheme.dimens.staticGrid.x2)
                    .height(CodeTheme.dimens.staticGrid.x8),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        Res.string.label_chat_media_position,
                        pagerState.currentPage + 1,
                        pageCount,
                    ),
                    style = CodeTheme.typography.textSmall,
                    color = Color.White,
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(Black50)
                        .padding(
                            horizontal = CodeTheme.dimens.staticGrid.x3,
                            vertical = CodeTheme.dimens.staticGrid.x1,
                        )
                        .testTag(PHOTO_COUNTER_TAG),
                )
            }
        } else {
            viewer(0)
        }
    }
}
