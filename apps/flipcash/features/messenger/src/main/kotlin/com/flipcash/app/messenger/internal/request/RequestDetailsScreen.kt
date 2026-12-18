package com.flipcash.app.messenger.internal.request

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import com.flipcash.shared.chat.ui.request.RequestMotion
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import com.flipcash.shared.chat.ui.ActionCapsuleButton
import com.flipcash.shared.chat.ui.ActionCapsule
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.ui.TokenSelectionPill
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.app.tokens.ui.DepositReceiptHost
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.services.models.paymentrequest.collectionPaid
import com.flipcash.services.models.paymentrequest.statusLine
import com.flipcash.shared.chat.ui.request.RequestProgressBar
import com.flipcash.shared.chat.ui.request.progressText
import com.flipcash.shared.chat.ui.request.requestText
import com.flipcash.shared.chat.ui.request.text
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.profile.chatterName
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Token
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.SlideToConfirm
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.theme.ButtonMetrics
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.theme.CodeScaffold
import com.flipcash.app.messenger.internal.swipepay.SwipePayActions
import com.flipcash.app.messenger.internal.swipepay.SwipePaySheet
import com.flipcash.app.messenger.internal.swipepay.SwipePayUiState
import com.flipcash.app.messenger.internal.swipepay.rememberSwipePaySheetState
import com.flipcash.app.messenger.internal.screens.profile.sheetBarIconProperties
import kotlin.time.Instant
import com.flipcash.app.core.verification.VerificationResult
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.results.NavResultOrCanceled
import com.getcode.navigation.results.navigateForResult

/**
 * Request details (frames 09, 11, 24 and 35): the request, one row per share, the viewer's
 * "Send <share>" button, and the creator's close and mark-paid sheets. Editing is not built.
 */
@Composable
internal fun RequestDetailsScreen(
    chatId: ChatId,
    requestId: String,
    onBack: () -> Unit,
    onOpenScreen: (AppRoute) -> Unit,
    pushed: Boolean = false,
    // Pay Another Way on a DM request: close this screen and put the text in the DM's composer.
    onComposeDraft: (String) -> Unit = {},
) {
    val viewModel = hiltViewModel<RequestDetailsViewModel>()
    val navigator = LocalCodeNavigator.current
    val collections = LocalNavBarShell.current == NavBarShell.GroupMoney
    LaunchedEffect(chatId, requestId) {
        viewModel.open(chatId, requestId, collections)
    }

    // Fetch on open and every 45 s while the screen is visible with the app in the foreground.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(viewModel, requestId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.poll() }
    }
    LaunchedEffect(viewModel) {
        viewModel.effectFlow.collect { effect ->
            when (effect) {
                is RequestDetailsViewModel.Effect.OpenScreen -> onOpenScreen(effect.route)
                is RequestDetailsViewModel.Effect.ComposeDraft -> onComposeDraft(effect.text)
                is RequestDetailsViewModel.Effect.Verify -> navigator.navigateForResult<VerificationResult>(effect.route) { result ->
                    viewModel.onVerified(
                        result is NavResultOrCanceled.ReturnValue && result.value is VerificationResult.Success
                    )
                }
            }
        }
    }

    val state by viewModel.state.collectAsStateWithLifecycle()
    val request by viewModel.request.collectAsStateWithLifecycle()
    val members by viewModel.members.collectAsStateWithLifecycle()
    val token by viewModel.token.collectAsStateWithLifecycle()
    val pay by viewModel.pay.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val unavailable by viewModel.unavailable.collectAsStateWithLifecycle()
    val paidPayers by viewModel.paidPayers.collectAsStateWithLifecycle()
    val viewerId = viewModel.viewerId

    val current = request
    // Group Money on: a collection takes the collection rules; a split keeps the shipped screen.
    // The flag as the view model opened with it, which decides whether payers load.
    val collection = current?.let { collectionDetailsOf(it, state.collections) }
    val isCreatorOnOpen = current != null && viewerId != null &&
        current.creator == viewerId && current.isOpen(now)

    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(R.string.title_requestDetails),
                titleAlignment = Alignment.CenterHorizontally,
                // Pushed from Request Money's history it goes back; opened from the chat it is a
                // sheet of its own, closed the way the share sheet is.
                onBackIconClicked = onBack.takeIf { pushed },
                endContent = {
                    // One capsule for the options and the close, as iOS combines them.
                    val showsClose = !pushed
                    if (isCreatorOnOpen || showsClose) {
                        ActionCapsule {
                            if (isCreatorOnOpen) {
                                ActionCapsuleButton(
                                    icon = Icons.Filled.MoreHoriz,
                                    description = stringResource(R.string.cd_requestOptions),
                                    onClick = viewModel::showOptions,
                                    tag = "request_details_options",
                                )
                            }
                            if (showsClose) {
                                ActionCapsuleButton(
                                    icon = Icons.Filled.Close,
                                    description = stringResource(R.string.cd_close),
                                    onClick = onBack,
                                    tag = "action_close",
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = {
            val each = collection?.let {
                payableCollectionAmount(
                    it,
                    viewerId,
                    now,
                    callerPaid = if (pay.open) false else state.callerPaid,
                    paid = paidPayers,
                    nothingToPay = state.nothingToPay,
                    payUnavailable = state.payUnavailable,
                    paySheetOpen = pay.open,
                )
            }
            if (each != null) {
                val payAmount = if (collection.isDm) each.requestText() else each.inDisplayCurrency().collectionText()
                CollectionPayButton(
                    // "Pay $X", always: the sheet it opens says what is short and what is added. The
                    // retired "Add $5.00 and Pay ..." label and its $5 footnote are not drawn.
                    text = stringResource(R.string.action_payShare, payAmount),
                    footnote = null,
                    isLoading = pay.preparing || (pay.direct && !pay.progress.isIdle),
                    onClick = viewModel::payTapped,
                )
                return@CodeScaffold
            }
            val share = current?.takeIf { collection == null }
                ?.let { sendableShareOf(it, viewerId, now, state.hasPaymentIntent) }
            if (share != null) {
                FlipcashButton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .bottomEdgePadding()
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .testTag("request_details_send"),
                    text = stringResource(R.string.action_payShare, share.amount.requestText()),
                    isLoading = pay.preparing,
                    onClick = viewModel::payTapped,
                )
            }
        },
    ) { padding ->
        if (current == null || (collection != null && state.payUnavailable)) {
            if (unavailable) {
                Box(
                    modifier = Modifier.fillMaxSize().padding(padding).padding(CodeTheme.dimens.inset),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.description_requestUnavailable),
                        style = CodeTheme.typography.textMedium,
                        color = CodeTheme.colors.textSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.testTag("request_details_unavailable"),
                    )
                }
            }
            return@CodeScaffold
        }
        if (collection != null) {
            CollectionDetailsContent(
                request = collection,
                members = members,
                viewerId = viewerId,
                paid = paidPayers,
                now = now,
                contentPadding = padding,
            )
            return@CodeScaffold
        }
        RequestDetailsContent(
            request = current,
            members = members,
            viewerId = viewerId,
            now = now,
            contentPadding = padding,
            onRowTapped = viewModel::rowTapped,
        )
    }

    val unnamed = stringResource(R.string.title_unnamedUser)
    val name = { userId: ID -> memberName(members[userId], unnamed) }
    val collectionCurrencies by viewModel.collectionCurrencies.collectAsStateWithLifecycle()
    val fundingUi by viewModel.fundingUi.collectAsStateWithLifecycle()
    RequestPaySheet(
        pay = pay,
        members = members,
        token = token,
        actions = viewModel.swipePayActions,
        collectionCurrencies = collectionCurrencies,
        onPickCollectionCurrency = viewModel::pickCollectionCurrency,
        funding = fundingUi,
        onAddAndPay = viewModel.onAddAndPay,
        onDepositUsdc = viewModel::depositUsdc,
        onPayAnotherWay = viewModel::payAnotherWay,
        onCancelPaymentMethod = viewModel::cancelPaymentMethod,
    )
    val payTrayFunding by viewModel.payFunding.collectAsStateWithLifecycle()
    PaymentRequestPayTraySheet(
        pay = pay,
        members = members,
        funding = payTrayFunding,
        details = fundingUi?.details,
        resources = viewModel.resources,
        onSwipe = viewModel::swipeToPay,
        onAddAndPay = viewModel.onAddAndPay,
        onPickCurrency = viewModel::pickTrayCurrency,
        onTryAgain = viewModel::tryAgain,
        onDepositUsdc = viewModel::depositUsdcFromTray,
        onPayAnotherWay = viewModel::payAnotherWayFromTray,
        onDismiss = viewModel.swipePayActions.onDismiss,
    )
    // A deposit that lands while the payer is back on the request shows its bill here. Putting it in
    // the wallet leaves them on the request, where the next Pay plans again against the new balance.
    DepositReceiptHost()
    when (val sheet = state.sheet) {
        RequestDetailsViewModel.Sheet.None -> Unit
        RequestDetailsViewModel.Sheet.Options -> ActionSheet(
            title = null,
            body = null,
            action = stringResource(R.string.action_closeRequest),
            working = false,
            onAction = viewModel::askClose,
            onDismiss = viewModel::dismissSheet,
        )
        RequestDetailsViewModel.Sheet.ConfirmClose -> ActionSheet(
            title = stringResource(R.string.title_closeRequestConfirm),
            body = stringResource(R.string.description_closeRequestConfirm),
            action = stringResource(R.string.action_closeRequest),
            working = state.working,
            onAction = viewModel::close,
            onDismiss = viewModel::dismissSheet,
        )
        is RequestDetailsViewModel.Sheet.Member -> {
            val amount = current?.split?.shareOf(sheet.userId)?.amount?.requestText().orEmpty()
            ActionSheet(
                title = name(sheet.userId),
                body = stringResource(R.string.label_shareUnpaidAmount, amount),
                action = stringResource(R.string.action_markAsPaid),
                working = false,
                onAction = { viewModel.askMarkPaid(sheet.userId) },
                onDismiss = viewModel::dismissSheet,
            )
        }
        is RequestDetailsViewModel.Sheet.ConfirmMarkPaid -> {
            val first = firstName(name(sheet.userId))
            ActionSheet(
                title = stringResource(R.string.title_markPaidConfirm, first),
                body = stringResource(R.string.description_markPaidConfirm, first),
                action = stringResource(R.string.action_markAsPaid),
                working = state.working,
                onAction = { viewModel.markPaid(sheet.userId) },
                onDismiss = viewModel::dismissSheet,
            )
        }
    }
}

@Composable
private fun RequestDetailsContent(
    request: PaymentRequest,
    members: Map<ID, ChatMember>,
    viewerId: ID?,
    now: Instant,
    contentPadding: PaddingValues,
    onRowTapped: (ID) -> Unit,
) {
    val split = request.split ?: return
    val open = request.isOpen(now)
    val creator = members[request.creator]
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentPadding = PaddingValues(bottom = CodeTheme.dimens.grid.x4),
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = CodeTheme.dimens.inset)
                    .padding(top = CodeTheme.dimens.grid.x4, bottom = CodeTheme.dimens.grid.x3),
                verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
            ) {
                Text(
                    text = request.deckTitle.orEmpty(),
                    style = CodeTheme.typography.displayCompact,
                    color = CodeTheme.colors.textMain,
                )
                RequestedBy(request, creator, viewerId)
                Text(
                    text = request.progressText(),
                    style = CodeTheme.typography.displaySmall,
                    color = CodeTheme.colors.textMain,
                )
                RequestProgressBar(fraction = split.paidFraction, ended = !open)
                Text(
                    text = request.statusLine(now)?.text().orEmpty(),
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        }
        items(split.shares, key = { it.userId }) { share ->
            val tappable = canMarkPaid(request, share.userId, viewerId, now)
            ShareRow(
                member = members[share.userId],
                isViewer = share.userId == viewerId,
                paid = share.isPaid,
                amount = share.amount.requestText(),
                requestOpen = open,
                onClick = if (tappable) ({ onRowTapped(share.userId) }) else null,
            )
        }
    }
}

/** "Requested by <name>" with the creator's avatar, or "Requested by you". */
@Composable
private fun RequestedBy(request: PaymentRequest, creator: ChatMember?, viewerId: ID?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        if (creator != null) {
            ContactAvatar(
                userProfile = creator.userProfile,
                modifier = Modifier
                    .requiredSize(CodeTheme.dimens.staticGrid.x4)
                    .clip(CircleShape),
            )
        }
        Text(
            text = if (request.creator == viewerId) stringResource(R.string.label_requestedByYou)
            else stringResource(R.string.label_requestedBy, memberName(creator)),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
        )
    }
}

/**
 * Frames 3.1 and 3.3: a collection's details. Its header is what came in and what each member pays,
 * then its paid payers newest first, or "No payments yet". There is no bar, deadline or Mark as Paid.
 */
@Composable
private fun CollectionDetailsContent(
    request: PaymentRequest,
    members: Map<ID, ChatMember>,
    viewerId: ID?,
    paid: List<Payer>,
    now: Instant,
    contentPadding: PaddingValues,
) {
    val collection = request.collection ?: return
    val each = collection.amountEach ?: return
    // A DM request has one payer and never completes, so its header is the amount alone.
    val total = if (request.isDm) null else request.collectionPaid ?: return
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(top = CodeTheme.dimens.grid.x4, bottom = CodeTheme.dimens.grid.x3),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        ) {
            // The creator's title for a group collection, over the summary; a DM has none, and a
            // sealed title that hasn't opened yet draws nothing rather than ciphertext.
            request.collectionTitle()?.let { title ->
                Text(
                    text = title,
                    style = CodeTheme.typography.displayCompact,
                    color = CodeTheme.colors.textMain,
                    modifier = Modifier.testTag("request_details_title"),
                )
            }
            RequestedBy(request, members[request.creator], viewerId)
            Text(
                text = if (total == null) {
                    each.requestText()
                } else {
                    stringResource(
                        R.string.label_collectionHeader,
                        total.inDisplayCurrency().collectionText(),
                        each.inDisplayCurrency().collectionText(),
                    )
                },
                style = CodeTheme.typography.displaySmall,
                color = CodeTheme.colors.textMain,
                modifier = Modifier.testTag("request_details_header"),
            )
            // "Closed" once the creator closes it; an open collection has no status line.
            request.statusLine(now)?.let { line ->
                Text(
                    text = line.text(),
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        }
        if (paid.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = stringResource(
                        if (request.isDm) R.string.label_dmRequest_notPaid else R.string.label_requestNoPayments,
                    ),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textSecondary,
                    modifier = Modifier.testTag("request_details_no_payments"),
                )
            }
            return@Column
        }
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = CodeTheme.dimens.grid.x4),
        ) {
            items(paid, key = { it.userId }) { payer ->
                val paidAmount = payer.amountPaid(collection.currency)
                ShareRow(
                    member = members[payer.userId],
                    isViewer = payer.userId == viewerId,
                    paid = true,
                    amount = if (request.isDm) paidAmount.requestText() else paidAmount.inDisplayCurrency().collectionText(),
                    requestOpen = request.isOpen(now),
                    onClick = null,
                )
            }
        }
    }
}

@Composable
private fun ShareRow(
    member: ChatMember?,
    isViewer: Boolean,
    paid: Boolean,
    amount: String,
    requestOpen: Boolean,
    onClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CodeTheme.dimens.inset)
            .padding(bottom = CodeTheme.dimens.grid.x2)
            .clip(CodeTheme.shapes.medium)
            .background(CodeTheme.colors.surfaceVariant)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(CodeTheme.dimens.grid.x3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
    ) {
        MemberAvatar(member, Modifier.requiredSize(CodeTheme.dimens.staticGrid.x6))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (isViewer) stringResource(R.string.title_you) else memberName(member),
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // Fades to the paid state when the share turns paid while the screen is up.
            Crossfade(
                targetState = if (paid) 2 else if (requestOpen) 1 else 0,
                animationSpec = RequestMotion.change(),
                label = "share state",
            ) { state ->
                Text(
                    text = when (state) {
                        2 -> stringResource(R.string.label_sharePaid)
                        1 -> stringResource(R.string.label_shareUnpaid)
                        else -> stringResource(R.string.label_shareUnpaidEnded)
                    },
                    style = CodeTheme.typography.textSmall,
                    color = if (state == 2) CodeTheme.colors.textSuccess else CodeTheme.colors.textSecondary,
                )
            }
        }
        Text(
            text = amount,
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textMain,
        )
    }
}

/** Frames 28, 29, 33 and 34: an optional title and body, one action, and Cancel. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionSheet(
    title: String?,
    body: String?,
    action: String,
    working: Boolean,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { !working },
    )
    ModalBottomSheet(
        onDismissRequest = { if (!working) onDismiss() },
        sheetState = sheetState,
        containerColor = CodeTheme.colors.backgroundMain,
        properties = sheetBarIconProperties(),
    ) {
        Column(
            modifier = Modifier
                .navigationBarsPadding()
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(bottom = CodeTheme.dimens.grid.x4),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        ) {
            title?.let {
                Text(text = it, style = CodeTheme.typography.screenTitle, color = CodeTheme.colors.textMain)
            }
            body?.let {
                Text(text = it, style = CodeTheme.typography.textMedium, color = CodeTheme.colors.textSecondary)
            }
            FlipcashButton(
                modifier = Modifier.fillMaxWidth().testTag("request_action_primary"),
                text = action,
                isLoading = working,
                onClick = onAction,
            )
            FlipcashButton(
                modifier = Modifier.fillMaxWidth(),
                text = stringResource(R.string.action_cancel),
                style = FlipcashButtonStyle.TextLink,
                enabled = !working,
                onClick = onDismiss,
            )
        }
    }
}

@Composable
internal fun memberName(member: ChatMember?): String =
    memberName(member, stringResource(R.string.title_unnamedUser))

internal fun memberName(member: ChatMember?, fallback: String): String =
    member?.let { chatterName(it.userProfile.displayName, it.userProfile.username, fallback) } ?: fallback

/** A member's avatar, or an empty circle of the same size while the roster loads. */
@Composable
internal fun MemberAvatar(member: ChatMember?, modifier: Modifier) {
    if (member != null) {
        ContactAvatar(userProfile = member.userProfile, modifier = modifier.clip(CircleShape))
    } else {
        Box(modifier.clip(CircleShape).background(CodeTheme.colors.rowSeparator))
    }
}

internal fun firstName(name: String): String = name.trim().substringBefore(' ').ifEmpty { name }

/** A collection's Pay, with the minimum top-up's footnote under it when there is one (frame 2.1). */
@Composable
internal fun CollectionPayButton(
    text: String,
    footnote: String?,
    isLoading: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // With the footnote last the screen ends in text, which keeps clear of the gesture handle.
            .then(
                if (footnote != null) {
                    Modifier.navigationBarsPadding().padding(bottom = ButtonMetrics.BottomEdgeInset)
                } else {
                    Modifier.bottomEdgePadding()
                }
            )
            .padding(horizontal = CodeTheme.dimens.inset),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
    ) {
        FlipcashButton(
            modifier = Modifier.fillMaxWidth().testTag("request_details_send"),
            text = text,
            isLoading = isLoading,
            onClick = onClick,
        )
        if (footnote != null) {
            Text(
                modifier = Modifier.testTag("request_details_send_footnote"),
                text = footnote,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}
