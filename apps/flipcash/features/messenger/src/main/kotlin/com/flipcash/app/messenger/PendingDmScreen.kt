package com.flipcash.app.messenger

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.messenger.internal.request.PendingDmStart
import com.flipcash.app.messenger.internal.request.PendingDmViewModel
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.features.messenger.R
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.chat.ChatInput
import com.getcode.ui.components.chat.ChatInputSubmit
import com.getcode.ui.theme.CodeScaffold

/**
 * The DM Pay Another Way opens, behind `AppRoute.Messaging.PendingDm`: a conversation with the
 * requester that exists only on this device until the first message is sent.
 *
 * The composer opens with the draft in it and the keyboard up. Send starts the chat and then sends
 * the message; if starting fails the text stays and the row above the composer offers a retry.
 */
@Composable
fun PendingDmScreen(dm: AppRoute.Messaging.PendingDm) {
    val navigator = LocalCodeNavigator.current
    val viewModel = hiltViewModel<PendingDmViewModel, PendingDmViewModel.Factory>(
        creationCallback = { factory -> factory.create(dm) },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val text = rememberTextFieldState(initialText = dm.draft)

    DisposableEffect(viewModel) {
        viewModel.onScreenChanged(true)
        onDispose { viewModel.onScreenChanged(false) }
    }
    // Replaces this screen rather than stacking the chat on it: back from the chat should not land
    // on a draft that has already been sent.
    LaunchedEffect(viewModel) {
        viewModel.open.collect { route -> navigator.replace(route) }
    }

    PendingDmContent(
        recipientName = dm.recipientName,
        state = state,
        text = text,
        onBack = { navigator.pop() },
        onSend = { viewModel.send(text.text.toString()) },
    )
}

@Composable
internal fun PendingDmContent(
    recipientName: String,
    state: PendingDmStart.State,
    text: TextFieldState,
    onBack: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focus = remember { FocusRequester() }
    // The keyboard is up on arrival, as in any chat opened to write in.
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    CodeScaffold(
        modifier = modifier,
        topBar = { AppBarWithTitle(title = recipientName, onBackIconClicked = onBack) },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // The transcript is empty: nothing exists on the server to read.
            Box(modifier = Modifier.weight(1f).fillMaxWidth())
            // The row fades in and out with no movement, so there is nothing to drop for reduced motion.
            AnimatedVisibility(
                visible = state == PendingDmStart.State.Failed,
                enter = fadeIn(tween(NOT_SENT_FADE_MILLIS)),
                exit = fadeOut(tween(NOT_SENT_FADE_MILLIS)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button, onClick = onSend)
                        .padding(horizontal = CodeTheme.dimens.inset, vertical = CodeTheme.dimens.grid.x2),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    Text(
                        text = stringResource(R.string.label_chatReceipt_notSent),
                        style = CodeTheme.typography.caption.copy(fontWeight = FontWeight.Bold),
                        color = CodeTheme.colors.textError,
                    )
                }
            }
            ChatInput(
                enabled = state != PendingDmStart.State.Starting && state != PendingDmStart.State.Started,
                hint = stringResource(R.string.hint_addAMessage),
                state = text,
                focusRequester = focus,
                submit = ChatInputSubmit.Send(perform = onSend),
            )
        }
    }
}

private const val NOT_SENT_FADE_MILLIS = 100

private val previewDraft = "Hey, can I send you the $10.00 another way?"

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Draft() {
    PendingDmContent(
        recipientName = "Maya",
        state = PendingDmStart.State.Idle,
        text = rememberTextFieldState(previewDraft),
        onBack = {},
        onSend = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Starting() {
    PendingDmContent(
        recipientName = "Maya",
        state = PendingDmStart.State.Starting,
        text = rememberTextFieldState(previewDraft),
        onBack = {},
        onSend = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_Started() {
    PendingDmContent(
        recipientName = "Maya",
        state = PendingDmStart.State.Started,
        text = rememberTextFieldState(previewDraft),
        onBack = {},
        onSend = {},
    )
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_NotDelivered() {
    PendingDmContent(
        recipientName = "Maya",
        state = PendingDmStart.State.Failed,
        text = rememberTextFieldState(previewDraft),
        onBack = {},
        onSend = {},
    )
}
