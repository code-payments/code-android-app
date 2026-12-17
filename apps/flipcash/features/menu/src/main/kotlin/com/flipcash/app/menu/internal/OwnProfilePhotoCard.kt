package com.flipcash.app.menu.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.core.R as CoreR
import com.flipcash.features.menu.R
import com.getcode.theme.CodeTheme

/**
 * You's "Add a Profile Photo" card (s3 1.4): a camera disc, the title and its line, and a close at
 * the trailing edge. A tap on the card opens the photo step; the close is its own 44dp target over
 * the card's end, so a tap there never reaches the card (D77). Mirrors iOS `YouPhotoCard`.
 */
@Composable
internal fun OwnProfilePhotoCard(
    onAddPhoto: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxWidth().testTag("you-photo-card")) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CodeTheme.shapes.medium)
                .background(CodeTheme.colors.backgroundRow)
                .clickable(role = Role.Button, onClick = onAddPhoto)
                .padding(CodeTheme.dimens.grid.x3)
                // Leaves the close's 44dp target clear of the copy.
                .padding(end = CloseTarget - CodeTheme.dimens.grid.x3),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(CodeTheme.colors.backgroundRow),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_central_camera_1),
                    contentDescription = null,
                    tint = CodeTheme.colors.textMain,
                    modifier = Modifier.size(22.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(CoreR.string.title_addProfilePhoto),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                )
                Text(
                    text = stringResource(CoreR.string.subtitle_addProfilePhoto),
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                )
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = CodeTheme.dimens.grid.x1)
                .size(CloseTarget)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDismiss)
                .testTag("you-photo-card-dismiss"),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(CodeTheme.colors.backgroundRow),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_central_cross_medium),
                    contentDescription = stringResource(CoreR.string.action_dismiss),
                    tint = CodeTheme.colors.textSecondary,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

/** The close's touch target (D77: 28dp visual in a 44dp target). */
private val CloseTarget = 44.dp

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_OwnProfilePhotoCard() {
    OwnProfilePhotoCard(onAddPhoto = {}, onDismiss = {}, modifier = Modifier.padding(16.dp))
}
