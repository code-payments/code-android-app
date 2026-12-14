package com.flipcash.app.messenger.internal.screens.components

import android.net.Uri
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import com.flipcash.core.R as CoreR
import com.flipcash.shared.chat.media.ChatMediaUploadState
import com.flipcash.shared.chat.ui.media.AttachPhase
import com.flipcash.shared.chat.ui.media.AttachSurface
import com.flipcash.shared.chat.ui.media.AttachRow
import com.flipcash.shared.chat.ui.media.ComposerPhotoChip
import com.flipcash.shared.chat.ui.media.ComposerPhotoChipState
import com.flipcash.shared.chat.ui.media.ComposerPhotoChips
import com.flipcash.shared.chat.ui.media.MAX_STAGED_PHOTOS
import com.flipcash.shared.chat.ui.media.attachRows
import com.flipcash.shared.chat.ui.media.rememberChatPhotoPicker
import com.flipcash.shared.chat.ui.media.composerImageReceiver
import com.flipcash.shared.chat.ui.media.deleteLeftoverCaptures
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import com.getcode.ui.components.chat.ChatInputDefaults
import androidx.compose.foundation.layout.size
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.runtime.Stable
import androidx.compose.ui.unit.dp
import com.getcode.ui.components.FlipcashIcon
import com.getcode.util.resources.icons.CentralIcon
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import com.flipcash.shared.chat.ui.ChatAnimations
import com.flipcash.shared.chat.ui.ChatStyle
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.invites.mention.MentionInviteOffers
import com.flipcash.app.messenger.internal.balanceRequirement
import com.flipcash.app.messenger.internal.mention.mentionListHeight
import com.flipcash.app.messenger.internal.mention.mentionRowCap
import com.flipcash.app.messenger.internal.requiresStaff
import com.flipcash.app.messenger.internal.screens.profile.GateFunding
import com.flipcash.features.messenger.R
import com.getcode.ui.components.toast.ToastBottomClearance
import com.getcode.ui.components.toast.ToastHorizontalInset
import com.flipcash.shared.chat.models.ChatActionHandler
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.chat.ChatInput
import com.getcode.ui.components.chat.ChatInputSubmit
import com.getcode.ui.core.drawWithGradient
import com.getcode.ui.core.measured
import com.getcode.ui.utils.rememberKeyboardController
import dev.chrisbanes.haze.HazeState

/** The ramp's shape: clear for most of its height, then a late rise into the background. */
private val ComposerFadeCurve = CubicBezierEasing(0.42f, 0.18f, 0.17f, 1.04f)

/** Short of opaque, so a bubble behind the bar's bottom edge still shows faintly. */
private const val ComposerFadeEndAlpha = 0.9f

private const val ComposerFadeSamples = 32

/** Sampled once: the curve has no gradient-stop equivalent, so it is laid down as stops. */
private val ComposerFadeStops: List<Pair<Float, Float>> = (0..ComposerFadeSamples).map { i ->
    val t = i / ComposerFadeSamples.toFloat()
    t to (ComposerFadeEndAlpha * ComposerFadeCurve.transform(t)).coerceIn(0f, 1f)
}

/** The dissolve from the transcript into [color] behind the composer, from [startY] to [endY]. */
private fun composerFade(color: Color, startY: Float, endY: Float): Brush = Brush.verticalGradient(
    colorStops = ComposerFadeStops.map { (t, alpha) -> t to color.copy(alpha = alpha) }.toTypedArray(),
    startY = startY,
    endY = endY,
)

@Composable
internal fun UserControlBottomBar(
    state: ChatViewModel.State,
    hazeState: HazeState,
    onAction: ChatActionHandler,
    dispatch: (ChatViewModel.Event) -> Unit,
    topBarHeight: Dp = 0.dp,
    insets: ComposerInsets = rememberComposerInsets(),
    onMoneyAnchor: (LayoutCoordinates) -> Unit = {},
    dismissMoneyMenu: () -> Unit = {},
    mentionInvites: MentionInviteOffers? = null,
) {
    if (state.isAnonymous) {
        DeactivatedChatBottomBar()
        return
    }

    // The same shape as the block above it, and for the same reason: there is no composer to
    // configure when the viewer cannot post. `replacesComposer` holds for every viewer outside the
    // group — including an eligible one reading the transcript sharp, and the frames before the gate
    // has decided anything — and for as long as the gate holds its join confirmation.
    if (state.replacesComposer) {
        // Undetermined draws nothing: no composer, and no panel naming a verdict that is a guess.
        if (!state.showsGatePanel) return
        GroupGateBar(
            access = state.groupAccess,
            // The chat's own rule, read the same way the info card at the head of the transcript
            // reads it, so the two lines about this group cannot state different requirements.
            requirement = (state.subject as? ChatSubject.Group)?.rules.balanceRequirement(),
            staffOnly = (state.subject as? ChatSubject.Group)?.rules.requiresStaff() == true,
            currency = state.ruleCurrency,
            shortfall = state.profileStanding?.shortfall,
            funding = state.profileStanding?.funding ?: GateFunding.Buy,
            hazeState = hazeState,
            onAction = onAction,
            joinProgress = state.joinProgress,
        )
        return
    }

    // A member whose invite key failed its checks cannot read the group, so there is nothing they
    // could usefully send into. The banner above the transcript carries the way out.
    if (state.wrongKey) {
        SpeakerGateBar(
            requirement = ChatRuleRequirement.Never,
            hazeState = hazeState,
            currencyName = null,
            textOverride = stringResource(R.string.hint_cantSendHere),
        )
        return
    }

    // A silenced member can still read and react, so the pill stands where the composer would and
    // says so. It wins over the speaker rules: a deadline is the more specific thing to tell them.
    state.silence?.takeIf { state.isReadOnlySpeaker }?.let { silence ->
        SpeakerGateBar(
            silence = silence,
            hazeState = hazeState,
            currencyName = null,
        )
        return
    }

    // A member the speaker rules keep from speaking: nothing to type into, so the panel stands
    // where the composer would. Checked after the join gate, which owns every viewer outside.
    state.speakerBlock?.takeIf { state.isReadOnlySpeaker }?.let { block ->
        val rules = (state.subject as? ChatSubject.Group)?.rules
        val ruleMint = rules.balanceRequirement()?.mints?.firstOrNull()
        val blockMint = (block as? ChatRuleRequirement.MinimumBalance)?.mints?.firstOrNull()
        // The resolved currency describes the chat's stated balance rule; only name it when
        // that is the mint this requirement is about.
        val currency = state.ruleCurrency
            ?.takeIf { blockMint != null && ruleMint?.bytes == blockMint.bytes }
        if (block is ChatRuleRequirement.MinimumBalance) {
            ChatMinimumGateBar(
                requirement = block,
                currency = currency,
                shortfall = state.profileStanding?.shortfall,
                funding = state.profileStanding?.funding ?: GateFunding.Buy,
                hazeState = hazeState,
                onAction = onAction,
            )
        } else {
            SpeakerGateBar(
                requirement = block,
                hazeState = hazeState,
                currencyName = currency?.nameInRequirement,
            )
        }
        return
    }

    val keyboard = rememberKeyboardController()
    val focusRequester = remember { FocusRequester() }
    var buttonHeight by remember { mutableStateOf(0.dp) }
    var mentionListHeight by remember { mutableStateOf(0.dp) }

    // The attach menu and the camera are one surface over the keyboard, which stays up behind it.
    var attachPhase by remember { mutableStateOf(AttachPhase.Collapsed) }
    // The camera file staged at the shutter and not written yet, to drop its chip if the write fails.
    var pendingCapture by remember { mutableStateOf<Uri?>(null) }
    var plusCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // While the attach surface is out it draws "+" itself; this one hides so the two never stack.
    var plusCovered by remember { mutableStateOf(false) }
    // A capture's card leaves the + for the chip, so the + is back as the landing starts, popping in
    // on the swap spring. A closing menu hands the + back as it starts to close: this one is back at
    // full strength under the shrinking surface, which stops drawing its own, so the two never stack.
    val plusShown = !plusCovered || attachPhase == AttachPhase.Landing
    val plusPresence = remember { Animatable(1f) }
    LaunchedEffect(plusShown) {
        when {
            !plusShown -> plusPresence.snapTo(0f)
            attachPhase == AttachPhase.Landing -> plusPresence.animateTo(1f, ChatAnimations.swap)
            else -> plusPresence.snapTo(1f)
        }
    }
    // The newest staged chip, which a capture shrinks onto.
    var newestChipCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }

    // Picked photos are staged to go with a caption, so the composer takes focus once the picker
    // sheet has handed the window back, as it does after a capture.
    var focusAfterPick by remember { mutableStateOf(false) }
    val pickPhotos = rememberChatPhotoPicker(
        remaining = MAX_STAGED_PHOTOS - state.stagedPhotos.size,
        onPicked = { uris ->
            dispatch(ChatViewModel.Event.StagePhotos(uris))
            if (uris.isNotEmpty()) focusAfterPick = true
        },
    )

    val context = LocalContext.current
    LaunchedEffect(Unit) { deleteLeftoverCaptures(context) }

    // Collected rather than keyed on: a key read here would recompose the whole bar on the first
    // frame of every keyboard animation.
    val latestDispatch by rememberUpdatedState(dispatch)
    LaunchedEffect(keyboard) {
        snapshotFlow { keyboard.visible }.collect { visible ->
            if (!visible) {
                // Back with the keyboard up goes to the keyboard, not the menu: closing the keyboard
                // closes the menu with it rather than leaving it floating over the bar. The camera
                // card stays: asking for the camera permission takes the keyboard down for a moment.
                if (attachPhase == AttachPhase.Menu) attachPhase = AttachPhase.Collapsed
                latestDispatch(ChatViewModel.Event.OnStopMessageInput)
            }
        }
    }

    // Edit mode is text only, and a send ends the staging: the panel and menu have nothing to do.
    LaunchedEffect(state.acceptsMedia) {
        if (!state.acceptsMedia) {
            attachPhase = AttachPhase.Collapsed
        }
    }

    // The bar is measured against the whole screen (the scaffold overlays it), so this is the
    // height the mention list's row cap weighs the transcript's share against.
    BoxWithConstraints {
        val screenHeight = maxHeight
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Images dropped anywhere on the bar (strip and field included), pasted, or sent by a
                // keyboard are staged like picked photos; a chat that takes no media refuses them.
                .composerImageReceiver(
                    acceptsMedia = state.acceptsMedia,
                    remaining = MAX_STAGED_PHOTOS - state.stagedPhotos.size,
                    onImages = { uris ->
                        dispatch(ChatViewModel.Event.StagePhotos(uris, captured = true))
                        focusAfterPick = true
                    },
                ),
        ) {
            // Compact at rest: with the keyboard down the composer sits narrower and a little lower, into
            // the navigation bar's inset, and opens out to the normal margins as the keyboard comes up.
            // Only once there is a composer; the full-width Send Cash button keeps its width. The
            // margins and the drop follow the keyboard frame by frame through [insets], read while
            // laying out, so the bar does not recompose as the keyboard moves.
            val hasComposer = state.typingConstraints.enabled
            DisposableEffect(insets, hasComposer) {
                insets.sinksIntoNavigation = hasComposer
                onDispose { insets.sinksIntoNavigation = false }
            }
            // Toasts rest above the composer and as wide as its row, rather than the tab bar's. The
            // bar's measured height includes the padding above the composer, which the host's own
            // gap replaces. The host reads the row's margin while laying out, so the toast widens and
            // narrows with the composer through the keyboard's frames without recomposing.
            val density = LocalDensity.current
            ToastBottomClearance((buttonHeight - composerBarVerticalPadding).coerceAtLeast(0.dp))
            ToastHorizontalInset { with(insets) { sidePx(hasComposer) } }
            ChatUpdateToast(enabled = hasComposer, keyboardUp = { keyboard.visible })
            Box {
                // The transcript runs under the bar and dissolves into the background here, from the
                // bar's top edge to the bottom of the screen (or the keyboard's top edge). The bar has no
                // surface of its own and floats over it.
                //
                // Sized to the bar rather than to its last measured height: the Box takes the larger of
                // its children, so a height read back from the previous frame held the bar one frame
                // taller whenever it shrank. The scaffold bottom-aligns the bar from that height, so the
                // composer stepped off its rest position and back as a card above it left.
                //
                // The bar keeps its resting height whatever the keyboard does and reaches behind it
                // while it is up, so the fade is cut to the part above the keyboard.
                val fadeColor = CodeTheme.colors.backgroundMain
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .layout { measurable, constraints ->
                            val height = with(insets) { fadeHeightPx(constraints.maxHeight) }
                            val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                            layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, 0) }
                        }
                        .drawWithGradient(
                            brush = { startY, endY -> composerFade(fadeColor, startY, endY) },
                            startY = { 0f },
                        ),
                )
                AnimatedContent(
                    modifier = Modifier
                        .measured { buttonHeight = it.height }
                        // Reports itself shorter by the resting drop and lets the controls run past its
                        // bottom edge, so at rest the bar sits that far into the navigation bar's inset.
                        // The height stays the same while the keyboard moves: the screen lifts the bar
                        // by [ComposerInsets.liftPx], which gives the drop back as the keyboard opens.
                        .layout { measurable, constraints ->
                            val drop = with(insets) { restDropPx(insets.sinksIntoNavigation) }
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, (placeable.height - drop).coerceAtLeast(0)) {
                                placeable.place(0, 0)
                            }
                        }
                        .padding(vertical = composerBarVerticalPadding)
                        .navigationBarsPadding()
                        // For a contact DM, typingConstraints.enabled starts false and resolves once Room
                        // confirms whether the chat has a cash message. Rendering the default false
                        // layout first showed a full-width "Send $" button that then scaled down to the
                        // pill + input box. Hold the bar invisible (but measured, so the message list
                        // keeps correct padding) until resolved, then reveal the final layout directly.
                        // A group or tip DM is resolved as soon as its subject is known
                        // ([ChatViewModel.State.composerAlwaysOpen]), so its bar measures in its final
                        // form from the first frame and the rows above it do not move.
                        //
                        // The chat kind starts UNKNOWN and, for tip DMs, SendCashButton would otherwise
                        // read a not-yet-resolved chat as a non-tip chat and show the white expanded pill
                        // before condensing — a visible flash. Wait until the kind is known (chatType is
                        // CONTACT_DM or TIP_DM) so the bar reveals already in its final presentation.
                        // chatType resolves from a local contact lookup, not the network profile, so this
                        // adds no perceptible delay; a tip chat whose identity never resolves flips to the
                        // deactivated bar instead, so this can't hide it forever.
                        //
                        // A group with speaker rules is held until they are checked, so a member they
                        // keep from speaking never sees the composer before the gate takes its place.
                        .alpha(if (state.composerRevealed) 1f else 0f),
                    targetState = state.typingConstraints.enabled,
                    // The layout only ever changes on the initial async resolution, which is hidden by
                    // the alpha gate above, so snap rather than crossfade. The SendCashButton's own
                    // color/label springs still animate the typing interaction.
                    transitionSpec = {
                        ContentTransform(
                            targetContentEnter = EnterTransition.None,
                            initialContentExit = ExitTransition.None,
                            sizeTransform = null,
                        )
                    },
                ) { canType ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // Cards above the input row: mention suggestions, then the reply strip. A reply
                        // is a banner, unlike an edit, which swaps the leading control instead. The two
                        // differ in what the user needs to see: an edit's subject is already in front of
                        // them as the composer's text, while a reply's subject is a different message
                        // that is very likely scrolled off screen.
                        val accessories = composerAccessories(state, canType)
                        val divider = CodeTheme.dimens.border
                        // The keyboard's share of the screen, at the end it is held at or headed for
                        // rather than frame by frame: the cap changes once per show or hide.
                        val keyboardLift = with(density) { with(insets) { heldLiftPx() }.toDp() }
                        val mentionRows = mentionRowCap(
                            replyOpen = accessories.any { it is ComposerAccessory.Reply },
                            // What the transcript and the list share: the screen less the top bar, the
                            // keyboard and the rest of this bar (the reply strip, input row and their
                            // padding).
                            roomAboveComposer = screenHeight - topBarHeight -
                                (buttonHeight + keyboardLift - mentionListHeight),
                            listHeight = { rows -> mentionListHeight(rows, divider) },
                        )
                        ComposerAccessoryStack(
                            accessories = accessories,
                            sidePadding = Modifier.composerSidePadding(insets, hasComposer),
                            mentionRows = mentionRows,
                            hazeState = hazeState,
                            dispatch = dispatch,
                            mentionListModifier = Modifier.measured { mentionListHeight = it.height },
                        )
                        if (mentionInvites != null && canType) {
                            MentionInviteStripSlot(
                                offers = mentionInvites,
                                yields = { trayOpen ->
                                    mentionInviteStripYields(state, attachPhase != AttachPhase.Collapsed, trayOpen)
                                },
                                modifier = Modifier
                                    .composerSidePadding(insets, hasComposer)
                                    .padding(bottom = CodeTheme.dimens.grid.x2),
                            )
                        }
                        // Editing swaps the send-cash button for a cancel control on the other side of
                        // the field rather than adding a banner above the bar: send-cash is not
                        // reachable mid-edit anyway, and cancel is what the leading slot is for while
                        // the edit is open.
                        val cancelEdit: @Composable () -> Unit = {
                            CancelEditButton(onClick = { dispatch(ChatViewModel.Event.CancelEdit) })
                        }
                        val sendCash: @Composable () -> Unit = {
                            Row {
                                SendCashButton(
                                    state = state,
                                    modifier = Modifier.onGloballyPositioned(onMoneyAnchor),
                                    // Same button as an ordinary DM. A pending DM pays through the same
                                    // flow; its chat is resolved only when the amount is confirmed. It is
                                    // held only while that first send is already running.
                                    enabled = state.pending?.takesFirstContent != false,
                                    onClick = {
                                        if (state.sendsToMembers && state.pending == null) {
                                            if (attachPhase == AttachPhase.Menu) attachPhase = AttachPhase.Collapsed
                                            dispatch(ChatViewModel.Event.OnSendCash)
                                        } else {
                                            keyboard.hideIfVisible { dispatch(ChatViewModel.Event.OnSendCash) }
                                        }
                                    }
                                )
                            }
                        }
                        // Without a composer the send-cash button is the whole bar.
                        if (!canType) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .composerSidePadding(insets, hasComposer),
                            ) { if (state.editing != null) cancelEdit() else sendCash() }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .composerSidePadding(insets, hasComposer),
                        ) {
                            if (canType) {
                                val linkCard = state.composerLink
                                val chips = remember(state.composerPhotos, state.uploadStates) {
                                    state.composerPhotos.map { photo ->
                                        ComposerPhotoChip(
                                            id = photo.id,
                                            model = photo.preview ?: photo.source,
                                            state = when (val upload = state.uploadStates[photo.id]) {
                                                is ChatMediaUploadState.Failed -> ComposerPhotoChipState.Failed(upload.retryable)
                                                is ChatMediaUploadState.Uploading -> ComposerPhotoChipState.Uploading
                                                is ChatMediaUploadState.Processing,
                                                is ChatMediaUploadState.Uploaded -> ComposerPhotoChipState.Uploaded
                                                is ChatMediaUploadState.Preparing -> ComposerPhotoChipState.Preparing
                                                // A pending DM's photos are local until Send, with no upload to wait on.
                                                null -> if (state.pending != null) ComposerPhotoChipState.Uploaded else ComposerPhotoChipState.Preparing
                                            },
                                        )
                                    }
                                }
                                ChatInput(
                                    modifier = Modifier.testTag("chat_message_input"),
                                    containerColor = ChatInputDefaults.TonalContainer,
                                    rim = null,
                                    textStyle = ChatStyle.body,
                                    outside = if (state.editing != null) cancelEdit else null,
                                    trailingOutside = if (state.editing == null) sendCash else null,
                                    focusRequester = focusRequester,
                                    // A first send in flight (or done) locks the field, so text typed while the
                                    // chat starts is not cleared by the send; a failed start stays editable.
                                    enabled = state.pending?.locked != true,
                                    hint = stringResource(
                                        if (state.replyingTo != null) R.string.hint_chatReply
                                        else R.string.hint_chatMessage
                                    ),
                                    state = state.chatInputState,
                                    hasAttachments = chips.isNotEmpty(),
                                    sendEnabled = !state.hasFailedPhoto,
                                    // A pending DM draws the same "+". Its photos stay on the device until
                                    // Send, which resolves or starts the chat; it is held only while that
                                    // first send runs.
                                    leading = if (state.editing == null && (state.chatId != null || state.pending != null)) {
                                        {
                                            Box {
                                                Box(
                                                    modifier = Modifier
                                                        .testTag("chat_attach_button")
                                                        .size(ChatInputDefaults.AccessorySize)
                                                        // Measured outside the hide/pop scale below, so the
                                                        // surface always collapses onto the full-size "+".
                                                        .onGloballyPositioned { plusCoordinates = it }
                                                        .graphicsLayer {
                                                            val p = plusPresence.value
                                                            alpha = p.coerceIn(0f, 1f) * if (state.pending?.takesFirstContent != false) 1f else PendingAccessoryAlpha
                                                            val scale = lerp(ChatAnimations.reactionEnterScale, 1f, p)
                                                            scaleX = scale
                                                            scaleY = scale
                                                        }
                                                        .clip(CircleShape)
                                                        .background(CodeTheme.colors.fillSubtle, CircleShape)
                                                        .clickable(enabled = state.pending?.takesFirstContent != false) {
                                                            dismissMoneyMenu()
                                                            attachPhase = if (attachPhase == AttachPhase.Menu) {
                                                                AttachPhase.Collapsed
                                                            } else {
                                                                AttachPhase.Menu
                                                            }
                                                        },
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    FlipcashIcon(
                                                        icon = CentralIcon.plusLarge,
                                                        contentDescription = stringResource(CoreR.string.description_chatAttachMenu),
                                                        size = 22.dp,
                                                        tint = CodeTheme.colors.textMain,
                                                    )
                                                }
                                                AttachSurface(
                                                    phase = attachPhase,
                                                    plus = { plusCoordinates },
                                                    landing = { newestChipCoordinates },
                                                    // The $ button beside the field stays the way to send cash.
                                                    rows = attachRows(
                                                        cashOffered = false,
                                                        acceptsMedia = state.acceptsMedia,
                                                        stagedCount = state.stagedPhotos.size,
                                                    ),
                                                    onRowClick = { row ->
                                                        when (row) {
                                                            AttachRow.Camera -> attachPhase = AttachPhase.Camera
                                                            AttachRow.Photos -> {
                                                                attachPhase = AttachPhase.Collapsed
                                                                pickPhotos()
                                                            }
                                                            AttachRow.Cash -> attachPhase = AttachPhase.Collapsed
                                                        }
                                                    },
                                                    // Back steps out: the camera to the menu, the menu to the field.
                                                    onBack = {
                                                        attachPhase = if (attachPhase == AttachPhase.Camera) {
                                                            AttachPhase.Menu
                                                        } else {
                                                            AttachPhase.Collapsed
                                                        }
                                                    },
                                                    onDismissRequest = { attachPhase = AttachPhase.Collapsed },
                                                    // The shot is staged at the shutter, so its chip is there to
                                                    // land on while the file is still being written.
                                                    onShutter = { preview, uri ->
                                                        pendingCapture = uri
                                                        dispatch(ChatViewModel.Event.CaptureStarted(uri, preview?.asAndroidBitmap()))
                                                        attachPhase = AttachPhase.Landing
                                                        focusRequester.requestFocus()
                                                        keyboard.show()
                                                    },
                                                    onCaptured = { uri ->
                                                        if (pendingCapture == uri) pendingCapture = null
                                                        dispatch(ChatViewModel.Event.CaptureFinished(uri, saved = true))
                                                    },
                                                    onCameraError = {
                                                        pendingCapture?.let { dispatch(ChatViewModel.Event.CaptureFinished(it, saved = false)) }
                                                        pendingCapture = null
                                                        attachPhase = AttachPhase.Collapsed
                                                    },
                                                    onCoverChange = { plusCovered = it },
                                                    onGone = {
                                                        if (attachPhase == AttachPhase.Landing) attachPhase = AttachPhase.Collapsed
                                                    },
                                                )
                                            }
                                        }
                                    } else null,
                                    header = if (chips.isNotEmpty() || linkCard != null) {
                                        {
                                            Column {
                                                if (chips.isNotEmpty()) {
                                                    ComposerPhotoChips(
                                                        chips = chips,
                                                        onRemove = { dispatch(ChatViewModel.Event.RemovePhoto(it)) },
                                                        onRetry = { dispatch(ChatViewModel.Event.RetryPhoto(it)) },
                                                        modifier = Modifier,
                                                        newestChipModifier = Modifier.onGloballyPositioned { newestChipCoordinates = it },
                                                    )
                                                }
                                                // Under the photos, as on iOS, inset like the first chip. Like the
                                                // photos it has no animation of its own: the field eases its height
                                                // whenever the header's changes, which slides the card in and out with it.
                                                linkCard?.let { card ->
                                                    ComposerLinkCard(
                                                        state = card,
                                                        onRemove = { dispatch(ChatViewModel.Event.RemoveLinkPreview) },
                                                        modifier = Modifier.padding(
                                                            start = CodeTheme.dimens.staticGrid.x3,
                                                            top = if (chips.isNotEmpty()) CodeTheme.dimens.staticGrid.x2 else 0.dp,
                                                        ),
                                                    )
                                                }
                                            }
                                        }
                                    } else null,
                                    // One read of the edit state decides both the glyph and what the tap
                                    // does, so the composer cannot show a checkmark and send a new message.
                                    submit = if (state.editing != null) {
                                        ChatInputSubmit.ConfirmEdit {
                                            dispatch(ChatViewModel.Event.SubmitEdit)
                                            keyboard.restartInput()
                                        }
                                    } else {
                                        ChatInputSubmit.Send {
                                            dispatch(ChatViewModel.Event.SendMessage)
                                            keyboard.restartInput()
                                        }
                                    },
                                )

                                // An edit starts from a long-press, which leaves the keyboard down, so the
                                // composer has to claim focus itself or the pre-filled text sits unreachable.
                                LaunchedEffect(state.editing?.messageId) {
                                    if (state.editing != null) {
                                        focusRequester.requestFocus()
                                        keyboard.show()
                                    }
                                }

                                // A reply starts from a long-press or a swipe, neither of which raises the
                                // keyboard, so the composer claims focus for the same reason.
                                LaunchedEffect(state.replyingTo?.messageId) {
                                    if (state.replyingTo != null) {
                                        focusRequester.requestFocus()
                                        keyboard.show()
                                    }
                                }

                                // Restores the pre-#1075 behavior: when OnStartMessageInput raises
                                // state.messageInputRequested (returning from amount entry after a send, or a
                                // post-tip open), focus the input and show the keyboard. Co-located with
                                // ChatInput so focusRequester is guaranteed attached; consumes the request so
                                // it fires once and a later manual dismiss doesn't re-open it.
                                LaunchedEffect(focusAfterPick) {
                                    if (focusAfterPick) {
                                        focusRequester.requestFocus()
                                        keyboard.show()
                                        focusAfterPick = false
                                    }
                                }

                                LaunchedEffect(state.messageInputRequested) {
                                    if (state.messageInputRequested) {
                                        focusRequester.requestFocus()
                                        keyboard.show()
                                        dispatch(ChatViewModel.Event.OnMessageInputConsumed)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Leaves edit mode. Sized to the send-cash button it stands in for so the bar doesn't reflow. */
@Composable
private fun CancelEditButton(onClick: () -> Unit) {
    val shape = CircleShape
    Box(
        modifier = Modifier
            .size(ChatInputDefaults.OutsideSize)
            .clip(shape)
            .background(ChatInputDefaults.TonalContainer, shape)
            .clickable(onClick = onClick)
            .testTag("chat_cancel_edit"),
        contentAlignment = Alignment.Center,
    ) {
        FlipcashIcon(
            icon = CentralIcon.crossMedium,
            contentDescription = stringResource(R.string.action_cancelEdit),
            size = 22.dp,
            tint = CodeTheme.colors.textMain,
        )
    }
}

@Composable
private fun DeactivatedChatBottomBar() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = CodeTheme.dimens.inset)
            .padding(vertical = CodeTheme.dimens.staticGrid.x3),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.subtitle_chatNoLongerAvailable),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

/** The bar's padding above and below its controls; the `$` circle's top sits this far under the bar's top. */
internal val composerBarVerticalPadding: Dp
    @Composable get() = CodeTheme.dimens.staticGrid.x3

/**
 * Where the composer sits as the keyboard moves, readable in the layout and draw phases.
 *
 * The screen is not inset by the keyboard: the bar keeps one height whatever the keyboard does and
 * is lifted by [liftPx] instead, and the transcript's bottom padding grows by the same amount. A
 * keyboard frame then moves the bar, the list's content and the jump-to-bottom button by placement
 * and measurement alone, with nothing recomposing; an inset that shrank the screen changed the
 * scaffold's constraints every frame, which recomposed the bar and the transcript with it.
 *
 * Every value here reads the keyboard at the call site's phase, so read them while laying out or
 * drawing, never in composition, or the reader recomposes on every frame of the animation.
 */
@Stable
internal class ComposerInsets(
    private val ime: WindowInsets,
    private val imeSource: WindowInsets,
    private val imeTarget: WindowInsets,
    private val navigation: WindowInsets,
    private val compact: Dp,
    private val normal: Dp,
    private val restDrop: Dp,
) {
    /**
     * Whether the bar on screen is the composer, which sinks [restDrop] into the navigation bar's
     * inset while the keyboard is down. Set by the composer while it is composed; the gate and
     * deactivated bars sit on the inset instead.
     */
    var sinksIntoNavigation by mutableStateOf(false)

    /**
     * How far open the keyboard is, from 0 (down) to 1 (fully up), following its show and hide
     * animations frame by frame. The bar changes in step with the keyboard's own motion this way:
     * not ahead of it (a flag that flips as the hide starts), and not after it (one that waits for
     * the hide to finish).
     */
    fun Density.openFraction(): Float {
        val now = ime.getBottom(this)
        val full = maxOf(imeSource.getBottom(this), imeTarget.getBottom(this), now)
        return if (full <= 0) 0f else now.toFloat() / full
    }

    /**
     * The margin either side of the bar, in px. Compact at rest once there is a composer, opening
     * out to the normal inset as the keyboard comes up. The `$` button's trailing edge sits this far
     * from the screen edge.
     */
    fun Density.sidePx(hasComposer: Boolean): Int {
        if (!hasComposer) return normal.roundToPx()
        return lerp(compact, normal, openFraction()).roundToPx()
    }

    /** How far the composer reports itself shorter than its controls, at rest. */
    fun Density.restDropPx(hasComposer: Boolean): Int =
        if (hasComposer) minOf(restDrop.roundToPx(), navigation.getBottom(this)) else 0

    /**
     * How far the composer sits into the navigation bar's inset right now: [restDrop] with the
     * keyboard down, none with it up, and never more than the part of the inset the keyboard isn't
     * covering, so the bar only sinks into it once the keyboard has cleared it.
     */
    fun Density.dropPx(hasComposer: Boolean): Int {
        if (!hasComposer) return 0
        val uncovered = (navigation.getBottom(this) - ime.getBottom(this)).coerceAtLeast(0)
        return minOf(lerp(restDrop, 0.dp, openFraction()).roundToPx(), uncovered)
    }

    /** How far the bar is lifted off its resting place right now, in px. See [composerLiftPx]. */
    fun Density.liftPx(): Int = composerLiftPx(
        ime = ime.getBottom(this),
        navigation = navigation.getBottom(this),
        restDrop = restDropPx(sinksIntoNavigation),
        drop = dropPx(sinksIntoNavigation),
    )

    /**
     * How much of a bar [barHeight] px tall, lifted by [liftPx], is above the keyboard. The bar
     * keeps its resting height, so while the keyboard is up it reaches down behind it.
     */
    fun Density.fadeHeightPx(barHeight: Int): Int =
        (barHeight + liftPx() - ime.getBottom(this)).coerceIn(0, barHeight)

    /**
     * How far the bar and the content it covers reach up from the bottom of the screen: the bar's
     * resting [barHeight] plus its [liftPx]. The transcript pads its bottom by this much.
     */
    fun Density.coveredPx(barHeight: Int): Int = barHeight + liftPx()

    /**
     * How far the composer row's bottom edge sits above the bottom of the screen, less the bar's own
     * vertical padding, for a screen that pads the row instead of lifting a fixed-height bar (the
     * pending DM). It is where the chat's composer rests: the navigation bar's inset less the
     * [restDrop] it sinks into with the keyboard down, and the keyboard's own height with it up,
     * following the keyboard frame by frame. Read while laying out.
     */
    fun Density.composerBottomPx(): Int {
        val navigation = navigation.getBottom(this)
        val restDrop = restDropPx(true)
        return navigation - restDrop + composerLiftPx(
            ime = ime.getBottom(this),
            navigation = navigation,
            restDrop = restDrop,
            drop = dropPx(true),
        )
    }

    /** The keyboard's height right now, in px. */
    fun Density.keyboardPx(): Int = ime.getBottom(this)

    /**
     * The lift the bar has with the keyboard fully up, or with it down once it is closing or closed:
     * the larger end of the current animation, so a closing keyboard still counts until it is gone.
     * Changes when an animation starts or ends rather than every frame, so it can be read in
     * composition.
     */
    @OptIn(ExperimentalLayoutApi::class)
    fun Density.heldLiftPx(): Int {
        val held = maxOf(imeSource.getBottom(this), imeTarget.getBottom(this))
        val restDrop = restDropPx(sinksIntoNavigation)
        return composerLiftPx(
            ime = held,
            navigation = navigation.getBottom(this),
            restDrop = restDrop,
            drop = if (held > 0) 0 else restDrop,
        )
    }
}

/**
 * How far the bar is lifted off the bottom of the screen, in px.
 *
 * The bar reports its resting height: its controls, its padding and the whole navigation bar's
 * inset, less the [restDrop] it sinks into that inset. Above the keyboard it needs the keyboard's
 * height instead of the navigation bar's, so the lift is how far the keyboard rises past the
 * navigation bar, plus whatever of the resting drop the bar has given back ([restDrop] − [drop]).
 *
 * The bar then sits exactly where it sat when the screen was inset by the keyboard: there it was
 * pushed up by [ime] and padded for the uncovered part of the navigation bar, `max(navigation − ime,
 * 0)`, less [drop]. Resting height plus lift comes to the same total.
 */
internal fun composerLiftPx(ime: Int, navigation: Int, restDrop: Int, drop: Int): Int =
    maxOf(ime, navigation) - navigation + restDrop - drop

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun rememberComposerInsets(): ComposerInsets {
    val ime = WindowInsets.ime
    val source = WindowInsets.imeAnimationSource
    val target = WindowInsets.imeAnimationTarget
    val navigation = WindowInsets.navigationBars
    val compact = CodeTheme.dimens.staticGrid.x6.coerceAtLeast(CodeTheme.dimens.inset)
    val normal = CodeTheme.dimens.inset
    val restDrop = CodeTheme.dimens.staticGrid.x2
    return remember(ime, source, target, navigation, compact, normal, restDrop) {
        ComposerInsets(ime, source, target, navigation, compact, normal, restDrop)
    }
}

/** Places the bar [ComposerInsets.liftPx] above its resting place, resolved while placing. */
internal fun Modifier.liftedWithKeyboard(insets: ComposerInsets): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            placeable.place(0, -with(insets) { liftPx() })
        }
    }

/** Bottom padding of [ComposerInsets.composerBottomPx], resolved while laying out. */
internal fun Modifier.composerBottomClearance(insets: ComposerInsets): Modifier =
    layout { measurable, constraints ->
        val bottom = with(insets) { composerBottomPx() }
        val placeable = measurable.measure(constraints.offset(vertical = -bottom))
        layout(placeable.width, (placeable.height + bottom).coerceIn(constraints.minHeight, constraints.maxHeight)) {
            placeable.place(0, 0)
        }
    }

/** Horizontal padding of [ComposerInsets.sidePx], resolved while laying out. */
internal fun Modifier.composerSidePadding(insets: ComposerInsets, hasComposer: Boolean): Modifier =
    layout { measurable, constraints ->
        val side = with(insets) { sidePx(hasComposer) }
        val placeable = measurable.measure(constraints.offset(horizontal = -2 * side))
        layout((placeable.width + 2 * side).coerceIn(constraints.minWidth, constraints.maxWidth), placeable.height) {
            placeable.place(side, 0)
        }
    }

/**
 * Moves a bottom-end aligned child so it is centred over the `$` button's column: the bar's margin
 * plus half the difference between the column and the child, or just
 * [plainInset] when no `$` sits beside a composer.
 */
internal fun Modifier.alignedToDollarColumn(
    insets: ComposerInsets,
    dollarColumn: Boolean,
    columnWidth: Dp,
    plainInset: Dp,
): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val end = if (dollarColumn) {
        with(insets) { sidePx(hasComposer = true) } + (columnWidth.roundToPx() - placeable.width) / 2
    } else {
        plainInset.roundToPx()
    }
    layout(placeable.width, placeable.height) {
        placeable.place(if (layoutDirection == LayoutDirection.Rtl) end else -end, 0)
    }
}
