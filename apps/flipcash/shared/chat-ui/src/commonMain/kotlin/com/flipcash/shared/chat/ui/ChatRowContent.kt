package com.flipcash.shared.chat.ui

import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_chat_preview_inviteToStart
import com.flipcash.core.resources.label_chat_preview_noMessages
import com.flipcash.core.resources.label_isTyping
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.getcode.theme.CodeTheme
import kotlin.time.Instant

/**
 * Trailing cluster of a chat row's title line, reusable by any conversation-style row (contacts,
 * tip chats, …): the last activity's time, in the unread colour and followed by an [UnreadDot]
 * while the chat has unread messages. A null [unreadCount] is unread by a number that can't be
 * known; the row shows no count either way (the Chats tab's badge carries it).
 */
@Composable
fun ChatRowTrailing(
    lastActivity: Instant?,
    unreadCount: Int?,
) {
    val hasUnread = unreadCount != 0
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ChatListRowMetrics.accessoryGap),
    ) {
        if (lastActivity != null) {
            val activityTextColor by animateColorAsState(
                if (hasUnread) CodeTheme.colors.unreadIndicator else CodeTheme.colors.textSecondary
            )
            Text(
                text = formatLastActivity(lastActivity),
                style = ChatRowTextStyles.time,
                color = activityTextColor,
                maxLines = 1,
            )
        }
        if (hasUnread) {
            UnreadDot(Modifier.testTag(UNREAD_DOT_TAG))
        }
    }
}

/** Test tag on a chat row's [UnreadDot]. */
const val UNREAD_DOT_TAG = "chat_row_unread_dot"

/** The text styles of a conversation row's secondary lines. */
object ChatRowTextStyles {
    /** The subtitle and join-request lines: 14sp Regular with 0.16sp tracking (iOS RecipientRow v2). */
    val secondary
        @Composable get() = CodeTheme.typography.textSmall.copy(
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.16.sp,
        )

    /** The trailing time: 14sp Regular, untracked (iOS RecipientRowAccessory). */
    val time
        @Composable get() = CodeTheme.typography.textSmall.copy(fontWeight = FontWeight.Normal)
}

/**
 * Subtitle line of a chat row: the typing indicator, else the message [preview], else a placeholder
 * when the chat has no messages at all ([hasMessages]), else the caller's [fallback] (e.g. a phone
 * number or a "joined" line for a contact).
 *
 * The placeholder is keyed on [hasMessages] rather than on the absent [preview] because the two are
 * not the same thing: a chat whose newest message is media or a system event previews as nothing
 * but is not empty, and telling the viewer it is would be a lie. Rows that cannot tell the
 * difference leave [hasMessages] alone and keep their own fallback.
 *
 * An empty group that [awaitsInvites] says so instead of "Nothing yet", to encourage the first invites.
 */
@Composable
fun ChatRowSubtitle(
    isTyping: Boolean,
    preview: String?,
    hasMessages: Boolean = true,
    awaitsInvites: Boolean = false,
    fallback: @Composable () -> Unit = {},
) {
    // Cross-fades when it changes, notably the "Typing…" and last-message swap, and a fresh preview
    // replacing the one before. A fade only, so it stays under reduced motion.
    Crossfade(
        targetState = SubtitleContent(isTyping, preview, hasMessages, awaitsInvites),
        animationSpec = ChatAnimations.rowSubtitleFade,
        label = "chat row subtitle",
    ) { content ->
        when {
            content.isTyping -> SubtitleText(stringResource(Res.string.label_isTyping))
            !content.preview.isNullOrEmpty() -> SubtitleText(content.preview)
            !content.hasMessages -> SubtitleText(
                text = stringResource(
                    if (content.awaitsInvites) Res.string.label_chat_preview_inviteToStart
                    else Res.string.label_chat_preview_noMessages,
                ),
                // Italic marks it as the row talking about itself rather than quoting a message —
                // the same distinction the tombstone bubble draws.
                fontStyle = FontStyle.Italic,
            )
            else -> fallback()
        }
    }
}

/** What a chat row's subtitle shows; a change to it cross-fades the line. */
private data class SubtitleContent(
    val isTyping: Boolean,
    val preview: String?,
    val hasMessages: Boolean,
    val awaitsInvites: Boolean,
)

/** Secondary text for chat and contact row subtitles: up to [maxLines] lines, then an ellipsis. */
@Composable
fun SubtitleText(text: String, fontStyle: FontStyle = FontStyle.Normal, maxLines: Int = 2) {
    Text(
        text = text,
        style = ChatRowTextStyles.secondary,
        color = CodeTheme.colors.textSecondary,
        fontStyle = fontStyle,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * Subtitle of a hosted group's row while someone waits to join: [request] in the unread colour,
 * then, when the chat also has unread messages, " · " and the last message [preview] in the
 * secondary colour. One line, cut off at the end, so the request is what stays readable.
 */
@Composable
fun JoinRequestSubtitle(request: String, preview: String?) {
    val requestColor = CodeTheme.colors.unreadIndicator
    val previewColor = CodeTheme.colors.textSecondary
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = requestColor)) { append(request) }
            if (!preview.isNullOrEmpty()) {
                withStyle(SpanStyle(color = previewColor)) {
                    append(" · ")
                    append(preview)
                }
            }
        },
        style = ChatRowTextStyles.secondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
