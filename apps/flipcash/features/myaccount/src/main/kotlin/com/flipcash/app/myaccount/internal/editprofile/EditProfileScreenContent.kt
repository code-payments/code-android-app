package com.flipcash.app.myaccount.internal.editprofile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.userprofile.UpdateProfileStep
import com.flipcash.core.R
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.shared.common.ui.profile.ProfilePhotoEditor
import com.flipcash.shared.common.ui.settings.ListGroupTopDivider
import com.flipcash.shared.common.ui.settings.ListSectionFooter
import com.flipcash.shared.common.ui.settings.ListValueRow
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.ListRowMetrics

/** Space above the avatar, under the title bar (frame 1.3, node 15559:2346). */
private val PhotoTop = 8.dp

/** Space between the avatar and the first group of rows. */
private val PhotoToRows = 36.dp

/**
 * Edit Profile: the avatar, then Name and Username with the profile link under them, then Minimum
 * to Chat with what it means (frames 1.3 and 1.3b). Each row and the avatar open their own editor,
 * which saves itself, so the page has no Save.
 */
@Composable
internal fun EditProfileScreenContent(
    state: EditProfileViewModel.State,
    dispatch: (EditProfileViewModel.Event) -> Unit,
) {
    val openStep = { step: UpdateProfileStep -> dispatch(EditProfileViewModel.Event.OpenStep(step)) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(top = PhotoTop, bottom = ListRowMetrics.sectionTop),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ProfilePhotoEditor(
            avatar = state.avatar,
            displayName = state.displayName,
            access = BlobAccessContext.Owned,
            contentDescription = stringResource(
                if (state.avatar != null) R.string.action_changePhoto else R.string.action_addProfilePhoto
            ),
            onClick = { openStep(UpdateProfileStep.Photo) },
            modifier = Modifier.padding(bottom = PhotoToRows),
        )

        ListGroupTopDivider()
        ListValueRow(
            label = stringResource(R.string.label_editProfileName),
            value = state.displayName.ifEmpty { stringResource(R.string.placeholder_editProfileName) },
            onClick = { openStep(EditProfileViewModel.nameStep) },
        )
        ListValueRow(
            label = stringResource(R.string.title_username),
            value = EditProfileViewModel.usernameValue(state.username)
                ?: stringResource(R.string.placeholder_editProfileUsername),
            onClick = { dispatch(EditProfileViewModel.Event.UsernameClicked) },
        )
        EditProfileViewModel.profileLinkHandle(state.username)?.let { handle ->
            ListSectionFooter(stringResource(R.string.description_profileLinkFooter, handle))
        }

        ListGroupTopDivider(Modifier.padding(top = ListRowMetrics.sectionTop))
        ListValueRow(
            label = stringResource(R.string.label_minimumToChat),
            value = state.minimumToChat ?: stringResource(R.string.placeholder_minimumToChat),
            onClick = { openStep(UpdateProfileStep.MinimumTip) },
        )
        ListSectionFooter(stringResource(R.string.description_minimumToChatFooter))
    }
}

@Preview(widthDp = 412, heightDp = 780)
@Composable
private fun EditProfileScreenContentPreview() {
    DesignSystem {
        Column(Modifier.background(CodeTheme.colors.backgroundMain)) {
            EditProfileScreenContent(
                state = EditProfileViewModel.State(
                    displayName = "Ted Livingston",
                    username = "ted",
                    usernameNeedsClaim = false,
                    minimumToChat = "$2.00",
                ),
                dispatch = {},
            )
        }
    }
}

@Preview(widthDp = 412, heightDp = 780)
@Composable
private fun EditProfileScreenContentNoHandlePreview() {
    DesignSystem {
        Column(Modifier.background(CodeTheme.colors.backgroundMain)) {
            EditProfileScreenContent(state = EditProfileViewModel.State(), dispatch = {})
        }
    }
}
