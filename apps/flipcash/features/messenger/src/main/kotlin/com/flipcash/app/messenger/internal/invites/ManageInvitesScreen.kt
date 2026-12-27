package com.flipcash.app.messenger.internal.invites

import android.os.Parcelable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.InviteLinkAction
import com.flipcash.app.core.chat.NewInviteLinkChoice
import com.flipcash.app.messenger.internal.screens.openInviteLinkShare
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.HostInvite
import com.flipcash.shared.chat.InviteExpiry
import com.flipcash.shared.chat.InviteSettings
import com.flipcash.shared.chat.InviteUses
import com.flipcash.shared.chat.ui.media.rememberReducedMotion
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.rememberFlowNavigator
import com.getcode.navigation.results.NavResultOrCanceled
import com.getcode.navigation.results.navigateForResult
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.ChoiceRow
import com.getcode.ui.components.SlidingChipRow
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.ui.theme.CodeScaffold
import kotlinx.coroutines.launch

/**
 * Frames 2a to 2e: the host's invite links, Active then Inactive, with New Link and a row menu.
 * A pushed step of the chat flow, reached from the invite sheet.
 */
@Composable
internal fun ManageInvitesScreen(chatId: ChatId?, viewer: InviteAccessKey?) {
    val viewModel = hiltViewModel<ManageInvitesViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val flowNavigator = rememberFlowNavigator<ChatStep, Parcelable>()
    val navigator = LocalCodeNavigator.current

    // Bound before the list loads, so a `DENIED` is recorded against the state it was refused under.
    LaunchedEffect(viewModel, viewer) { viewModel.onViewer(viewer) }
    LaunchedEffect(chatId) { chatId?.let(viewModel::open) }

    LaunchedEffect(viewModel) {
        viewModel.effects.collect { effect ->
            when (effect) {
                // Back to the profile that opened this, with any sheet this list has up.
                ManageInvitesViewModel.Effect.LostAccess -> navigator.leaveManageInvites()
            }
        }
    }

    ManageInvitesContent(
        state = state,
        onBack = { flowNavigator.back() },
        onRow = { invite ->
            // The row sheet is a step of its own; the pick comes back here, where the list is.
            navigator.navigateForResult<InviteLinkAction>(
                ChatStep.InviteLinkActions(invite.invite.id.toHex())
            ) { result ->
                if (result !is NavResultOrCanceled.ReturnValue) return@navigateForResult
                when (result.value) {
                    // The row's sheet can sit open while the permission goes.
                    InviteLinkAction.Share -> if (viewModel.mayAct()) navigator.openInviteLinkShare(invite.invite.id.toHex())
                    InviteLinkAction.Revoke -> viewModel.confirmRevoke(invite)
                }
            }
        },
        onNewLink = {
            // The settings sheet is a step of its own and closes on Create Link; this screen makes
            // the link and shows the creating state.
            if (viewModel.mayAct()) navigator.navigateForResult<NewInviteLinkChoice>(ChatStep.NewInviteLink) { result ->
                if (result is NavResultOrCanceled.ReturnValue) viewModel.create(result.value.toSettings())
            }
        },
        onRetry = viewModel::refresh,
    )
}

/** Frames 2a and 2e, with no navigation or view model, so the previews and tests can draw them. */
@Composable
internal fun ManageInvitesContent(
    state: ManageInvitesViewModel.State,
    onBack: () -> Unit,
    onRow: (HostInvite) -> Unit,
    onNewLink: () -> Unit,
    onRetry: () -> Unit = {},
) {
    val creating = state.creating
    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(R.string.title_inviteLinks),
                titleAlignment = Alignment.CenterHorizontally,
                onBackIconClicked = onBack,
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .testTag("manage_invites_screen"),
        ) {
            if (state.loading && state.active.isEmpty() && state.inactive.isEmpty()) {
                // First load: not an empty list, which would read as "no links".
                CodeCircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .testTag("manage_invites_loading"),
                )
            } else if (state.failed) {
                LoadFailed(modifier = Modifier.align(Alignment.Center), onRetry = onRetry)
            } else if (state.isEmpty) {
                EmptyInvites(modifier = Modifier.align(Alignment.Center), creating = creating, onNewLink = onNewLink)
            } else {
                // The pinned button and the gap under it, which the navigation mode changes.
                val density = LocalDensity.current
                var pinnedHeight by remember { mutableStateOf(0.dp) }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = CodeTheme.dimens.inset,
                        end = CodeTheme.dimens.inset,
                        top = CodeTheme.dimens.grid.x3,
                        bottom = pinnedHeight + CodeTheme.dimens.grid.x3,
                    ),
                ) {
                    if (state.active.isNotEmpty()) {
                        item(key = "active") {
                            InviteSection(
                                header = stringResource(R.string.header_inviteLinksActive),
                                invites = state.active,
                                current = state.current,
                                onRow = onRow,
                            )
                        }
                    }
                    if (state.inactive.isNotEmpty()) {
                        item(key = "inactive") {
                            InviteSection(
                                modifier = Modifier.padding(top = CodeTheme.dimens.grid.x5),
                                header = stringResource(R.string.header_inviteLinksInactive),
                                invites = state.inactive,
                                current = null,
                                onRow = null,
                            )
                        }
                    }
                }
                FlipcashButton(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { pinnedHeight = with(density) { it.height.toDp() } }
                        .bottomEdgePadding()
                        .padding(horizontal = CodeTheme.dimens.inset),
                    text = stringResource(R.string.action_newInviteLink),
                    isLoading = creating,
                    enabled = !creating,
                    onClick = onNewLink,
                )
            }
        }
    }
}

@Composable
private fun InviteSection(
    header: String,
    invites: List<HostInvite>,
    current: HostInvite?,
    onRow: ((HostInvite) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            modifier = Modifier.padding(start = CodeTheme.dimens.grid.x2, bottom = CodeTheme.dimens.grid.x1),
            text = header,
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.chat.quiet,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CodeTheme.shapes.small)
                .background(CodeTheme.colors.backgroundRow),
        ) {
            invites.forEachIndexed { index, invite ->
                if (index > 0) HorizontalDivider(color = CodeTheme.colors.rowSeparator)
                InviteRow(
                    invite = invite,
                    isCurrent = current != null && current.invite.id == invite.invite.id,
                    onClick = onRow?.let { { it(invite) } },
                )
            }
        }
    }
}

/**
 * One link. An inactive row is greyed and has no click. A link this device can't rebuild says so
 * and still opens its menu, which then offers only Revoke.
 */
@Composable
private fun InviteRow(invite: HostInvite, isCurrent: Boolean, onClick: (() -> Unit)?) {
    val clickable = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        modifier = Modifier
            .testTag("manage_invites_row")
            .fillMaxWidth()
            .then(clickable)
            .alpha(if (invite.isActive) 1f else InactiveAlpha)
            .padding(horizontal = CodeTheme.dimens.grid.x3, vertical = CodeTheme.dimens.grid.x3),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.label_inviteCreated, shortDate(invite.invite.createdAt)),
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
            Text(
                text = invite.detailLine(),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.chat.quiet,
            )
        }
        if (isCurrent) CurrentChip()
        if (onClick != null) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = CodeTheme.colors.chat.quiet,
            )
        }
    }
}

@Composable
private fun CurrentChip() {
    Text(
        modifier = Modifier
            .clip(CircleShape)
            .background(CodeTheme.colors.backgroundRow)
            .padding(horizontal = CodeTheme.dimens.grid.x2, vertical = 2.dp),
        text = stringResource(R.string.label_inviteCurrent),
        style = CodeTheme.typography.textSmall,
        color = CodeTheme.colors.textMain,
    )
}

/** The first load failed: say so, and offer to try again rather than showing a blank list. */
@Composable
private fun LoadFailed(onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .padding(horizontal = CodeTheme.dimens.inset)
            .testTag("manage_invites_failed"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        Text(
            text = stringResource(R.string.title_inviteLinksNotLoaded),
            style = CodeTheme.typography.textLarge,
            color = CodeTheme.colors.textMain,
            textAlign = TextAlign.Center,
        )
        Text(
            modifier = Modifier.widthIn(max = 280.dp),
            text = stringResource(R.string.description_inviteLinksNotLoaded),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        FlipcashButton(
            modifier = Modifier.padding(top = CodeTheme.dimens.grid.x3),
            text = stringResource(R.string.action_retry),
            style = FlipcashButtonStyle.Subtle,
            size = FlipcashButtonSize.Compact,
            onClick = onRetry,
        )
    }
}

/** Frame 2e. */
@Composable
private fun EmptyInvites(creating: Boolean, onNewLink: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(horizontal = CodeTheme.dimens.inset),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
    ) {
        Text(
            text = stringResource(R.string.title_noInviteLinks),
            style = CodeTheme.typography.textLarge,
            color = CodeTheme.colors.textMain,
            textAlign = TextAlign.Center,
        )
        Text(
            modifier = Modifier.widthIn(max = 280.dp),
            text = stringResource(R.string.subtitle_noInviteLinks),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        FlipcashButton(
            modifier = Modifier.padding(top = CodeTheme.dimens.grid.x3),
            text = stringResource(R.string.action_newInviteLink),
            isLoading = creating,
            enabled = !creating,
            style = FlipcashButtonStyle.Subtle,
            size = FlipcashButtonSize.Compact,
            onClick = onNewLink,
        )
    }
}

/** Frame 2b: Share Link and Revoke Link, in the mute sheet's style. A link that can't be shared gets Revoke only. */
@Composable
internal fun InviteLinkActions(
    invite: HostInvite,
    onShare: () -> Unit,
    onRevoke: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
        AppBarWithTitle(
            title = stringResource(R.string.title_inviteLink),
            titleAlignment = Alignment.CenterHorizontally,
            endContent = { AppBarDefaults.Close(onClick = onDismiss) },
        )
        Text(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CodeTheme.dimens.inset),
            text = "${stringResource(R.string.label_inviteCreated, shortDate(invite.invite.createdAt))} · ${invite.detailLine()}",
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.textSecondary,
            textAlign = TextAlign.Center,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(vertical = CodeTheme.dimens.grid.x4),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        ) {
            if (invite.canShare) {
                ChoiceRow(
                    label = stringResource(R.string.action_shareLink),
                    icon = R.drawable.ic_send_outlined,
                    onClick = onShare,
                )
            }
            ChoiceRow(
                label = stringResource(R.string.action_revokeLink),
                icon = rememberVectorPainter(Icons.Outlined.Block),
                contentColor = CodeTheme.colors.textError,
                onClick = onRevoke,
            )
        }
    }
}

/** Frame 2d: expiry and use-limit presets, and Create Link. Returns the pick; the caller creates. */
@Composable
internal fun NewInviteLinkContent(
    onCreate: (InviteSettings) -> Unit,
    onDismiss: () -> Unit,
    initial: InviteSettings = InviteSettings.Default,
) {
    var expiry by remember { mutableStateOf(initial.expiry) }
    var uses by remember { mutableStateOf(initial.uses) }
    val reducedMotion = rememberReducedMotion()
    Column(modifier = Modifier.fillMaxWidth().navigationBarsPadding()) {
        AppBarWithTitle(
            title = stringResource(R.string.title_newInviteLink),
            titleAlignment = Alignment.CenterHorizontally,
            endContent = { AppBarDefaults.Close(onClick = onDismiss) },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CodeTheme.dimens.inset),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        ) {
        Text(
            text = stringResource(R.string.label_inviteExpiresHeader),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.chat.quiet,
        )
        SlidingChipRow(
            options = InviteExpiry.entries,
            selected = expiry,
            onSelect = { expiry = it },
            label = { stringResource(it.labelRes()) },
            reducedMotion = reducedMotion,
        )
        Text(
            text = stringResource(R.string.label_inviteWhoCanJoin),
            style = CodeTheme.typography.textSmall,
            color = CodeTheme.colors.chat.quiet,
        )
        SlidingChipRow(
            options = InviteUses.entries,
            selected = uses,
            onSelect = { uses = it },
            label = { stringResource(it.labelRes()) },
            reducedMotion = reducedMotion,
        )
        FlipcashButton(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = CodeTheme.dimens.grid.x2, bottom = CodeTheme.dimens.grid.x3),
            text = stringResource(R.string.action_createInviteLink),
            onClick = { onCreate(InviteSettings(expiry, uses)) },
        )
        }
    }
}

internal fun InviteSettings.toChoice() = NewInviteLinkChoice(expiry = expiry.name, uses = uses.name)

internal fun NewInviteLinkChoice.toSettings() =
    InviteSettings(expiry = InviteExpiry.valueOf(expiry), uses = InviteUses.valueOf(uses))

private fun InviteExpiry.labelRes(): Int = when (this) {
    InviteExpiry.OneDay -> R.string.label_inviteExpiry_oneDay
    InviteExpiry.SevenDays -> R.string.label_inviteExpiry_sevenDays
    InviteExpiry.ThirtyDays -> R.string.label_inviteExpiry_thirtyDays
    InviteExpiry.Never -> R.string.label_inviteExpiry_never
}

private fun InviteUses.labelRes(): Int = when (this) {
    InviteUses.One -> R.string.label_inviteUses_one
    InviteUses.Five -> R.string.label_inviteUses_five
    InviteUses.Ten -> R.string.label_inviteUses_ten
    InviteUses.TwentyFive -> R.string.label_inviteUses_twentyFive
    InviteUses.NoLimit -> R.string.label_inviteUses_noLimit
}

/** Inactive rows are greyed (frame 2a). */
private const val InactiveAlpha = 0.5f
