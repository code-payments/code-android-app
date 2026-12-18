package com.flipcash.app.messenger.internal.screens.profile.edit

import android.os.Parcelable
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.shared.common.ui.ContactAvatar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.invites.InviteHostViewModel
import com.flipcash.app.messenger.internal.invites.inviteAuthorized
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.StateFlow
import com.flipcash.app.messenger.internal.invites.manageInvitesKey
import com.flipcash.app.messenger.internal.screens.profile.GroupBalanceRequirements
import com.flipcash.app.messenger.internal.screens.profile.holdingLabel
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.GroupBalanceRole
import com.flipcash.shared.chat.isBalanceEditable
import com.flipcash.shared.common.ui.profile.BalanceRequirementsCard
import com.flipcash.shared.common.ui.profile.CoverAndPhoto
import com.flipcash.shared.common.ui.profile.FieldCard
import com.getcode.navigation.flow.rememberFlowNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.theme.CodeScaffold

/**
 * The group's edit screen: its cover and picture, then a card for each text field, then the
 * balance requirements.
 *
 * The requirements' Join and Chat rows open [EditGroupBalanceRequirementScreen] only where
 * `EditChatRequest.rules` would be accepted: a public group created with a listener minimum
 * ([isBalanceEditable]). Anywhere else the card is shown and not editable. Without a speaker rule,
 * the Chat row shows the Join minimum, as the profile does.
 *
 * Every field opens its own editor and saves on its own, so nothing is held here. The screen is
 * the door to those editors and leaves the moment the viewer stops being allowed through it: if
 * `canEdit` goes false while it is open (a role change arriving on the stream), it pops. The
 * server re-checks on every write regardless.
 *
 * A private group the viewer has joined edits only its photo and name: the cover, description and
 * rules stay as the server holds them, since each field saves on its own and nothing here sends
 * them.
 */
@Composable
internal fun EditGroupScreen(chatViewModel: ChatViewModel) {
    val flowNavigator = rememberFlowNavigator<ChatStep, Parcelable>()
    val state by chatViewModel.stateFlow.collectAsStateWithLifecycle()
    val group = state.subject as? ChatSubject.Group
    val canEdit = state.viewerState?.permissions?.canEdit

    LaunchedEffect(canEdit) {
        if (canEdit == false) flowNavigator.back()
    }

    val requirements = remember(group?.rules) { GroupBalanceRequirements.from(group?.rules) }
    val tokens = state.ruleTokens
    val balanceEditable = group != null && isBalanceEditable(group.rules, group.isPrivate)
    val joinedPrivate = isJoinedPrivateEditor(group, wrongKey = state.wrongKey)
    val grid = CodeTheme.dimens.staticGrid

    CodeScaffold(
        topBar = {
            AppBarWithTitle(
                title = stringResource(R.string.title_editGroup),
                titleAlignment = Alignment.CenterHorizontally,
                onBackIconClicked = { flowNavigator.back() },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(vertical = if (joinedPrivate) grid.x3 else grid.x5),
        ) {
            if (joinedPrivate) {
                JoinedPrivateGroupFields(
                    chat = chatViewModel.stateFlow,
                    viewerId = chatViewModel::viewerId,
                    host = hiltViewModel(),
                    onManageInvites = { flowNavigator.navigateTo(ChatStep.ManageInvites) },
                    name = group?.groupTitle.orEmpty(),
                    picture = group?.picture,
                    onChangePhoto = { flowNavigator.navigateTo(ChatStep.EditGroupPicture) },
                    onName = { flowNavigator.navigateTo(ChatStep.EditGroupName) },
                )
                return@Column
            }

            CoverAndPhoto(
                cover = group?.coverPicture,
                avatar = group?.picture,
                displayName = group?.groupTitle.orEmpty(),
                access = BlobAccessContext.Owned,
                changeCoverLabel = stringResource(R.string.action_changeCover),
                changePhotoLabel = stringResource(R.string.action_changePhoto),
                onChangeCover = { flowNavigator.navigateTo(ChatStep.EditGroupCover) },
                onChangePhoto = { flowNavigator.navigateTo(ChatStep.EditGroupPicture) },
            )

            Column(
                modifier = Modifier.padding(top = grid.x4),
                verticalArrangement = Arrangement.spacedBy(grid.x2),
            ) {
                FieldCard(
                    title = stringResource(R.string.label_editGroupName),
                    value = group?.groupTitle?.takeIf { it.isNotEmpty() },
                    placeholder = stringResource(R.string.placeholder_editGroupName),
                    onClick = { flowNavigator.navigateTo(ChatStep.EditGroupName) },
                )
                FieldCard(
                    title = stringResource(R.string.label_editGroupDescription),
                    value = group?.description?.takeIf { it.isNotEmpty() },
                    placeholder = stringResource(R.string.placeholder_editGroupDescription),
                    onClick = { flowNavigator.navigateTo(ChatStep.EditGroupDescription) },
                    maxLines = 3,
                )
            }

            if (requirements != null) {
                BalanceRequirementsCard(
                    modifier = Modifier.padding(top = grid.x6),
                    join = requirements.join?.let { holdingLabel(it, tokens) },
                    chat = requirements.chat?.let { holdingLabel(it, tokens) },
                    yourBalance = null,
                    compact = true,
                    footnote = stringResource(R.string.footer_groupBalanceRequirements),
                    onJoinClick = if (balanceEditable) {
                        { flowNavigator.navigateTo(ChatStep.EditGroupBalanceRequirement(GroupBalanceRole.Join)) }
                    } else null,
                    onChatClick = if (balanceEditable) {
                        { flowNavigator.navigateTo(ChatStep.EditGroupBalanceRequirement(GroupBalanceRole.Chat)) }
                    } else null,
                )
            }
        }
    }
}

/** Whether the editor trims to photo and name: a private group the viewer is in, with its key. */
internal fun isJoinedPrivateEditor(group: ChatSubject.Group?, wrongKey: Boolean): Boolean =
    group?.isPrivate == true && group.isMember == true && !wrongKey

@Composable
internal fun JoinedPrivateGroupFields(
    chat: StateFlow<ChatViewModel.State>,
    viewerId: () -> ID?,
    host: InviteHostViewModel,
    onManageInvites: () -> Unit,
    name: String,
    picture: MediaItem?,
    onChangePhoto: () -> Unit,
    onName: () -> Unit,
) {
    val grid = CodeTheme.dimens.staticGrid
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            modifier = Modifier
                .clip(CodeTheme.shapes.medium)
                .clickable(role = Role.Button, onClick = onChangePhoto)
                .testTag("edit-group-picture"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            ContactAvatar(
                image = picture,
                displayName = name,
                access = BlobAccessContext.Owned,
                modifier = Modifier
                    .size(88.dp)
                    .clip(CircleShape)
                    .border(3.dp, CodeTheme.colors.backgroundRow, CircleShape),
            )
            Text(
                text = stringResource(R.string.action_changePhotoTitle),
                style = CodeTheme.typography.textMedium.copy(fontWeight = FontWeight.Medium),
                color = CodeTheme.colors.textMain,
            )
        }
        Text(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 48.dp),
            text = stringResource(R.string.label_editJoinedGroupName),
            style = CodeTheme.typography.textSmall.copy(fontWeight = FontWeight.SemiBold),
            color = CodeTheme.colors.textSecondary,
        )
        EditGroupRow(
            text = name.ifEmpty { stringResource(R.string.placeholder_editGroupName) },
            tag = "edit-group-name",
            placeholder = name.isEmpty(),
            onClick = onName,
        )
        val state by chat.collectAsStateWithLifecycle()
        val key = state.manageInvitesKey(viewerId())
        var confirmed by remember(key) { mutableStateOf(false) }
        val access by host.access.collectAsStateWithLifecycle()
        val answered by host.answeredFor.collectAsStateWithLifecycle()
        LaunchedEffect(key) {
            confirmed = key != null && host.confirmGroupInfoAccess(key)
        }
        if (confirmed && inviteAuthorized(key, answered, access)) {
            EditGroupRow(
                text = stringResource(R.string.action_manageInvites),
                tag = "edit-group-manage-invites",
                onClick = {
                    val now = chat.value.manageInvitesKey(viewerId())
                    if (now == key && host.isAuthorized(now)) onManageInvites()
                },
            )
        }
    }
}

@Composable
private fun EditGroupRow(text: String, tag: String, placeholder: Boolean = false, onClick: () -> Unit) {
    val grid = CodeTheme.dimens.staticGrid
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 61.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(grid.x2),
    ) {
        Text(
            modifier = Modifier.weight(1f),
            text = text,
            style = CodeTheme.typography.textMedium.copy(fontWeight = FontWeight.Medium),
            color = if (placeholder) CodeTheme.colors.textSecondary else CodeTheme.colors.textMain,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            modifier = Modifier
                .size(16.dp)
                .padding(3.dp),
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = CodeTheme.colors.textSecondary.copy(alpha = 0.6f),
        )
    }
}
