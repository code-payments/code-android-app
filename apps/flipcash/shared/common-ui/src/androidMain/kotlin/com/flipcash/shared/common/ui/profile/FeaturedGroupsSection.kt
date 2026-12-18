package com.flipcash.shared.common.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.R
import com.getcode.theme.CodeTheme

private val PictureSize = 48.dp

/** One group as the picker draws it. */
data class FeaturedGroupItem(
    val chatId: ChatId,
    val title: String,
    /** The group's description, or its member count when it has none. */
    val subtitle: String,
    val picture: MediaItem?,
)

/** A group and its optional trailing control in the featured groups picker. */
@Composable
fun FeaturedGroupRow(
    group: FeaturedGroupItem,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x3),
    ) {
        ContactAvatar(
            image = group.picture,
            displayName = group.title,
            access = BlobAccessContext.ChatProfile(group.chatId),
            modifier = Modifier
                .requiredSize(PictureSize)
                .clip(CircleShape),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x1 / 2),
        ) {
            Text(
                text = group.title,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = group.subtitle,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

/**
 * [groups] as the rows draw them. An untitled group reads "Group Chat", and a group with no
 * description shows how many people are in it instead.
 */
@Composable
fun rememberFeaturedGroupItems(groups: List<ChatMetadata>): List<FeaturedGroupItem> {
    val untitled = stringResource(R.string.label_linkCard_untitledGroup)
    val counts = groups.map {
        pluralStringResource(
            R.plurals.subtitle_chatMemberCount,
            it.rosterSummary.memberCount.toInt(),
            it.rosterSummary.memberCount.toString(),
        )
    }
    return remember(groups, counts, untitled) {
        groups.mapIndexed { index, group ->
            FeaturedGroupItem(
                chatId = group.chatId,
                title = group.title?.trim().takeUnless { it.isNullOrEmpty() } ?: untitled,
                subtitle = group.description?.trim().takeUnless { it.isNullOrEmpty() } ?: counts[index],
                picture = group.picture,
            )
        }
    }
}
