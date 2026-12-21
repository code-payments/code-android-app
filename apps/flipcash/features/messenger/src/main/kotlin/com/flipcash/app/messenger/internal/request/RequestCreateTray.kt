package com.flipcash.app.messenger.internal.request

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.analytics.ChatKind
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.amountentry.AmountEntryTrayContent
import com.flipcash.shared.chat.ui.request.PaymentRequestTicket
import com.flipcash.shared.chat.ui.request.LocalRequestSendFlight
import com.flipcash.shared.chat.ui.request.PaymentRequestTicketCard
import com.flipcash.shared.chat.ui.request.PaymentRequestTicketDefaults
import com.flipcash.shared.chat.ui.request.PaymentRequestTicketHead
import com.flipcash.shared.chat.ui.request.PaymentRequestTicketType
import com.flipcash.shared.chat.ui.request.text
import com.flipcash.shared.chat.ui.request.RequestSendFlight
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.SwipeControlFailure
import com.getcode.ui.components.tray.LocalTraySharedElements
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.ui.core.rememberAnimationScale

/** The creation tray's pages: a tip DM skips [Title]. */
internal enum class RequestCreateStep {
    Amount,
    Title,
    Review;

    fun next(asksForTitle: Boolean): RequestCreateStep? = when (this) {
        Amount -> if (asksForTitle) Title else Review
        Title -> Review
        Review -> null
    }
}

/**
 * The request creation tray (iOS `PaymentRequestCreateTray`): Request Amount, What's It For? in a
 * private group, then New Request with the draft ticket and Swipe to Request. One Create per
 * completed swipe; a failure returns the thumb and shows its copy under the ticket, keeping every
 * field. The swipe's check, then [onClose], is the only way out after a send.
 */
@Composable
internal fun RequestCreateTray(
    chatId: ChatId,
    counterpartName: String?,
    chatKind: ChatKind,
    onRetryRequestMessage: ((ChatId, ID, String) -> Unit)?,
    onClose: () -> Unit,
) {
    val viewModel = hiltViewModel<RequestMoneyViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(chatId) {
        viewModel.open(
            chatId = chatId,
            collections = true,
            counterpartName = counterpartName,
            chatKind = chatKind,
            onRetryMessage = onRetryRequestMessage,
        )
    }
    val config by viewModel.amountDelegate.config.collectAsStateWithLifecycle()
    val keypad by viewModel.amountDelegate.state.collectAsStateWithLifecycle()
    val amount = remember(keypad.enteredAmount, keypad.currency) { viewModel.enteredAmount() }
    val asksForTitle = state.asksForTitle

    val flow = rememberTrayFlow(root = RequestCreateStep.Amount)
    val flight = LocalRequestSendFlight.current
    val reduceMotion = rememberAnimationScale().value == 0f
    val handoff = remember { ReviewTicketHandoff() }
    val keyboard = LocalSoftwareKeyboardController.current
    var error by remember { mutableStateOf<RequestMoneyViewModel.ErrorCopy?>(null) }
    // Leaving the review page clears its error, as on iOS.
    LaunchedEffect(flow.current) { if (flow.current != RequestCreateStep.Review) error = null }

    fun advance(from: RequestCreateStep) {
        val next = from.next(asksForTitle) ?: return
        if (next == RequestCreateStep.Review) {
            if (!viewModel.reviewCollection()) return
            keyboard?.hide()
        }
        flow.push(next)
    }

    val nextLabel = stringResource(R.string.action_next)
    val swipeLabel = stringResource(R.string.action_swipeToRequest)
    val amountTitle = stringResource(R.string.title_requestAmount)
    val titleTitle = stringResource(R.string.title_whatsItFor)
    val reviewTitle = stringResource(R.string.title_newRequest)

    TrayStack(
        flow = flow,
        onClose = onClose,
        // The amount and the ticket's head carry from one step to the next (see [requestSharedParts]).
        sharesElements = true,
        showsKeyboard = { step -> step == RequestCreateStep.Title },
        headerTitle = { step ->
            when (step) {
                RequestCreateStep.Amount -> amountTitle
                RequestCreateStep.Title -> titleTitle
                RequestCreateStep.Review -> reviewTitle
            }
        },
        actions = { step ->
            when (step) {
                RequestCreateStep.Amount -> listOf(
                    TrayAction(title = nextLabel, enabled = config.canConfirm, testTag = RequestCreateNextTag) {
                        advance(step)
                    },
                )
                RequestCreateStep.Title -> listOf(
                    TrayAction(title = nextLabel, enabled = state.canContinueFromTitle, testTag = RequestCreateNextTag) {
                        advance(step)
                    },
                )
                RequestCreateStep.Review -> listOf(
                    TrayAction.swipe(
                        title = swipeLabel,
                        enabled = amount != null && state.canContinueFromTitle,
                        testTag = RequestCreateSwipeTag,
                        action = {
                            error = null
                            when (val outcome = viewModel.sendFromTray()) {
                                is RequestMoneyViewModel.CreateOutcome.Sent -> {
                                    // The tray leaves and the ticket flies to its row (R6). The
                                    // dismissal is programmatic, so the sending lock lets it through.
                                    val launched = flight != null && handoff.launch(
                                        flight = flight,
                                        requestId = outcome.requestId,
                                        reducedMotion = reduceMotion,
                                    )
                                    if (launched) flow.finish(onClose)
                                }
                                is RequestMoneyViewModel.CreateOutcome.Failed -> {
                                    error = outcome.copy
                                    throw SwipeControlFailure()
                                }
                                // Nothing went out: the thumb returns without a cross.
                                RequestMoneyViewModel.CreateOutcome.Skipped -> throw IllegalStateException("request not sent")
                            }
                        },
                        // Without a flight (no host above the tray) the check holds, then the tray closes.
                        completion = { if (!handoff.flown) flow.finish(onClose) },
                    ),
                )
            }
        },
    ) { step ->
        when (step) {
            RequestCreateStep.Amount -> TrayPage(title = null) {
                AmountEntryTrayContent(
                    controller = viewModel.amountDelegate,
                    caption = if (asksForTitle) stringResource(R.string.label_perPerson) else null,
                    amountModifier = amount?.let { Modifier.shared(step, RequestSharedPart.Value, RequestShareKey.Value(it.ticketAmount())) }
                        ?: Modifier,
                )
            }
            RequestCreateStep.Title -> TrayPage(title = null) {
                RequestTitleCard(
                    step = step,
                    amount = amount,
                    title = state.collectionTitle,
                    onTitleChange = viewModel::collectionTitleChanged,
                    onDone = { if (state.canContinueFromTitle) advance(step) },
                )
            }
            RequestCreateStep.Review -> TrayPage(title = null) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    val draft = state.collection
                    if (draft != null) {
                        val dm = counterpartName != null
                        val ticket = draftTicket(draft.amount, draft.title, dm = dm)
                        PaymentRequestTicketCard(
                            ticket = ticket,
                            head = PaymentRequestTicketHead(
                                label = Modifier.shared(step, RequestSharedPart.Label, RequestShareKey.Label),
                                // A tip DM's headline is the amount alone; a group's reads "each" after it.
                                headline = if (dm) {
                                    Modifier.shared(step, RequestSharedPart.Value, RequestShareKey.Value(draft.amount.ticketAmount()))
                                } else {
                                    Modifier.shared(step, RequestSharedPart.Headline, RequestShareKey.Headline(ticket.headline.text()))
                                },
                                title = draft.title?.let { Modifier.shared(step, RequestSharedPart.Title, RequestShareKey.Title(it)) }
                                    ?: Modifier,
                            ),
                            // The chat's card fill is the tray's own surface in the light theme, so
                            // the draft takes the tray's row fill to stand out from it.
                            fill = CodeTheme.colors.backgroundRow,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { handoff.sourceChanged(ticket, it.boundsInWindow()) }
                                // The flying copy takes over from here; this one is hidden under it.
                                .graphicsLayer { alpha = if (handoff.flown) 0f else 1f }
                                // The title card's band grows into the ticket, whose foot fades in.
                                .then(Modifier.shared(step, RequestSharedPart.Surface, RequestShareKey.Surface, covers = true)),
                        )
                    }
                    error?.let { RequestCreateError(it) }
                }
            }
        }
    }
}

/**
 * The review page's ticket as the swipe sends it: its bounds in the window and its content, held so
 * the flight (R6) can start from where the ticket sits. [flown] hides the tray's own copy once the
 * flying one has taken over.
 */
@Stable
internal class ReviewTicketHandoff {
    private var ticket: PaymentRequestTicket? = null
    private var bounds: Rect? = null
    var flown by mutableStateOf(false)
        private set

    fun sourceChanged(ticket: PaymentRequestTicket, bounds: Rect) {
        this.ticket = ticket
        this.bounds = bounds
    }

    /** Starts [flight] from the review ticket; false when the ticket was never measured. */
    fun launch(flight: RequestSendFlight, requestId: ID, reducedMotion: Boolean): Boolean {
        val source = bounds ?: return false
        if (!flight.launch(requestId, source, reducedMotion, ticket)) return false
        flown = true
        return true
    }
}

/** Node 16439:18980's band: radius 22. */
private val TitleBandRadius = 22.dp

/** The ticket's top half with the title typed into it (iOS `PaymentRequestTitleCard`). */
@Composable
private fun RequestTitleCard(
    step: RequestCreateStep,
    amount: Fiat?,
    title: String,
    onTitleChange: (String) -> Unit,
    onDone: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // The ticket's own title scale, so the typed title is the one the ticket draws.
    val titleStyle = PaymentRequestTicketType.title.copy(color = CodeTheme.colors.textMain)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // The band under the review's ticket, so it stays opaque while the ticket fades in on it.
            .then(Modifier.shared(step, RequestSharedPart.Surface, RequestShareKey.Surface))
            .background(CodeTheme.colors.backgroundRow, RoundedCornerShape(TitleBandRadius))
            .padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(PaymentRequestTicketDefaults.HeadGap),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.label_paymentRequest_card),
                style = PaymentRequestTicketType.label,
                color = CodeTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).then(Modifier.shared(step, RequestSharedPart.Label, RequestShareKey.Label)),
            )
            if (amount != null) TitleCardHeadline(step, amount)
        }
        val placeholder = stringResource(R.string.title_whatsItFor)
        BasicTextField(
            value = title,
            onValueChange = { onTitleChange(cappedTitle(it)) },
            modifier = Modifier
                .fillMaxWidth()
                .then(if (title.isNotEmpty()) Modifier.shared(step, RequestSharedPart.Title, RequestShareKey.Title(title)) else Modifier)
                .focusRequester(focus)
                .testTag(RequestCreateTitleFieldTag),
            textStyle = titleStyle,
            cursorBrush = SolidColor(CodeTheme.colors.textMain),
            minLines = 1,
            maxLines = 2,
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Sentences,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onDone() }),
            decorationBox = { field ->
                Box {
                    if (title.isEmpty()) {
                        Text(text = placeholder, style = titleStyle, color = CodeTheme.colors.textSecondary)
                    }
                    field()
                }
            },
        )
    }
}

/**
 * The title card's "$5.00 each". The value is its own text, so the keypad's amount lands on the value
 * alone while "each" stays put; to the review the whole headline moves, as the ticket draws it. It
 * reads as one text, as the single line it replaced did.
 */
@Composable
private fun TitleCardHeadline(step: RequestCreateStep, amount: Fiat) {
    val value = amount.ticketAmount()
    val headline = stringResource(R.string.label_requestEachAmount, value)
    val style = PaymentRequestTicketType.headline
    val color = CodeTheme.colors.textMain
    val split = splitHeadline(headline, value)
    val modifier = Modifier.shared(step, RequestSharedPart.Headline, RequestShareKey.Headline(headline))
    if (split == null) {
        Text(text = headline, style = style, color = color, maxLines = 1, modifier = modifier)
        return
    }
    Row(modifier.clearAndSetSemantics { text = AnnotatedString(headline) }) {
        if (split.before.isNotEmpty()) Text(text = split.before, style = style, color = color, maxLines = 1)
        Text(
            text = split.value,
            style = style,
            color = color,
            maxLines = 1,
            modifier = Modifier.shared(step, RequestSharedPart.Value, RequestShareKey.Value(value)),
        )
        if (split.after.isNotEmpty()) Text(text = split.after, style = style, color = color, maxLines = 1)
    }
}

/**
 * [part]'s shared modifier on [step]'s page: shared under [key] with the page across the tray's
 * transition, none with reduced motion, and kept in place but matching nothing at rest or when the
 * other page shows no such part.
 */
@Composable
private fun Modifier.shared(
    step: RequestCreateStep,
    part: RequestSharedPart,
    key: RequestShareKey,
    covers: Boolean = false,
): Modifier {
    val shared = LocalTraySharedElements.current ?: return this
    val enabled = { part in requestSharedParts(step, shared.other as? RequestCreateStep) }
    return with(shared) {
        when (part) {
            RequestSharedPart.Value -> sharedValue(key, enabled)
            RequestSharedPart.Surface -> sharedSurface(key, covers, enabled)
            RequestSharedPart.Label, RequestSharedPart.Headline, RequestSharedPart.Title -> sharedText(key, enabled)
        }
    }
}

/** A failed send's copy under the ticket, in place of the alert the full-screen flow shows. */
@Composable
private fun RequestCreateError(copy: RequestMoneyViewModel.ErrorCopy) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(RequestCreateErrorTag)
            .semantics(mergeDescendants = true) {},
    ) {
        Text(text = copy.title, style = CodeTheme.typography.textMedium, color = CodeTheme.colors.textError)
        Spacer(Modifier.height(2.dp))
        Text(text = copy.message, style = CodeTheme.typography.textSmall, color = CodeTheme.colors.textError)
    }
}

/** The draft the review page shows: nobody has paid, and a group's collection holds nothing yet. */
@Composable
private fun draftTicket(amount: Fiat, title: String?, dm: Boolean): PaymentRequestTicket =
    if (dm) {
        PaymentRequestTicket(
            audience = PaymentRequestTicket.Audience.Dm,
            headline = PaymentRequestTicket.Headline.Amount(amount.ticketAmount()),
            title = null,
            from = null,
            status = PaymentRequestTicket.Status.Dm(isPaid = false),
            action = PaymentRequestTicket.Action.None,
        )
    } else {
        PaymentRequestTicket(
            audience = PaymentRequestTicket.Audience.Group,
            headline = PaymentRequestTicket.Headline.Amount(
                stringResource(R.string.label_requestEachAmount, amount.ticketAmount()),
            ),
            title = title,
            from = null,
            status = PaymentRequestTicket.Status.Group(paidCount = 0, paidPayers = emptyList()),
            action = PaymentRequestTicket.Action.Collected(
                total = Fiat(quarks = 0, currencyCode = amount.currencyCode).ticketAmount(),
            ),
        )
    }

/** Two decimals always, as the ticket in the chat reads. */
internal fun Fiat.ticketAmount(): String = formatted(Fiat.FormattingRule.None)

/** No line breaks, and at most [RequestMoneyViewModel.MAX_TITLE] scalars, as on iOS. */
internal fun cappedTitle(input: String): String {
    val flat = input.replace("\r", "").replace("\n", "")
    val scalars = flat.codePointCount(0, flat.length)
    if (scalars <= RequestMoneyViewModel.MAX_TITLE) return flat
    return flat.substring(0, flat.offsetByCodePoints(0, RequestMoneyViewModel.MAX_TITLE))
}

internal const val RequestCreateNextTag = "request_create_next"
internal const val RequestCreateSwipeTag = "request_create_swipe"
internal const val RequestCreateTitleFieldTag = "request_create_title"
internal const val RequestCreateErrorTag = "request_create_error"
