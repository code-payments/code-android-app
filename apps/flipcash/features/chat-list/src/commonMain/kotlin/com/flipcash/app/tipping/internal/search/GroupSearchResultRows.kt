package com.flipcash.app.tipping.internal.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import com.flipcash.app.tipping.internal.components.TipChatRow
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_searchChats
import com.flipcash.core.resources.label_searchMessageFrom
import com.flipcash.core.resources.label_searchMessageFromYou
import com.flipcash.core.resources.label_searchMessages
import com.flipcash.core.resources.subtitle_noSearchResults
import com.flipcash.core.resources.title_noSearchResults
import com.flipcash.shared.chat.ui.ChatListRow
import com.flipcash.shared.chat.ui.ChatListRowMetrics
import com.flipcash.shared.chat.ui.ChatRowTextStyles
import com.flipcash.shared.chat.ui.ChatRowTrailing
import com.flipcash.shared.chat.ui.ConversationReference
import com.flipcash.shared.common.ui.ContactAvatar
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.text.SectionHeader
import org.jetbrains.compose.resources.stringResource

internal const val SEARCH_NO_RESULTS_TAG = "group_search_no_results"
internal const val SEARCH_CHAT_RESULT_TAG = "group_search_chat_result"
internal const val SEARCH_MESSAGE_RESULT_TAG = "group_search_message_result"

/**
 * The rows a search with a query shows: the chats it names under "Chats", then the messages it
 * matches under "Messages". An empty section leaves out its header too. A search that settled on
 * nothing shows the no-results state instead.
 *
 * Neither kind of row swipes or long-presses: a result is only opened.
 */
internal fun LazyListScope.searchResultItems(
    results: SearchResults,
    onOpenChat: (ConversationReference) -> Unit,
    onOpenMessage: (ConversationReference, Long) -> Unit,
) {
    if (results.showsNoResults) {
        item(key = "search_none", contentType = "search_none") {
            NoSearchResults(results.query, Modifier.fillParentMaxSize())
        }
        return
    }
    if (results.chats.isNotEmpty()) {
        item(key = "search_chats_header", contentType = "search_header") {
            ResultsHeader(stringResource(Res.string.label_searchChats))
        }
        items(
            count = results.chats.size,
            key = { "search_chat_" + results.chats[it].chat.chatId.bytes.joinToString(",") },
            contentType = { "search_chat" },
        ) { index ->
            val result = results.chats[index]
            ChatResultRow(
                result = result,
                showDivider = index < results.chats.lastIndex,
                onClick = { onOpenChat(result.chat) },
            )
        }
    }
    if (results.messages.isNotEmpty()) {
        item(key = "search_messages_header", contentType = "search_header") {
            ResultsHeader(stringResource(Res.string.label_searchMessages))
        }
        items(
            count = results.messages.size,
            key = { "search_message_" + results.messages[it].hit.chatId.bytes.joinToString(",") + "_" + results.messages[it].hit.messageId },
            contentType = { "search_message" },
        ) { index ->
            val result = results.messages[index]
            MessageResultRow(
                result = result,
                showDivider = index < results.messages.lastIndex,
                onClick = { onOpenMessage(result.chat, result.hit.messageId) },
            )
        }
    }
}

@Composable
private fun ResultsHeader(title: String) {
    SectionHeader(
        title = title,
        modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset),
    )
}

/** A chat found by name shows as it does in the list; one found by a person names them instead. */
@Composable
private fun ChatResultRow(result: ChatResult, showDivider: Boolean, onClick: () -> Unit) {
    val person = result.person
    TipChatRow(
        chat = result.chat,
        modifier = Modifier.testTag(SEARCH_CHAT_RESULT_TAG),
        showDivider = showDivider,
        subtitleOverride = person?.let {
            { PersonSubtitle(it, result.personMatch) }
        },
        onClick = onClick,
    )
}

@Composable
private fun PersonSubtitle(person: String, match: Span?) {
    Text(
        text = highlighted(person, match),
        style = ChatRowTextStyles.secondary,
        color = CodeTheme.colors.textSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** The chat's avatar and name, when the message was sent, and one line: "Sender: text". */
@Composable
private fun MessageResultRow(result: MessageResult, showDivider: Boolean, onClick: () -> Unit) {
    val chat = result.chat
    ChatListRow(
        modifier = Modifier.testTag(SEARCH_MESSAGE_RESULT_TAG),
        avatar = {
            ContactAvatar(
                modifier = Modifier.requiredSize(ChatListRowMetrics.avatarSize).clip(CircleShape),
                image = chat.image,
                displayName = chat.name.orEmpty(),
                access = chat.avatarAccess,
            )
        },
        title = {
            Text(
                modifier = Modifier.weight(1f),
                text = chat.name.orEmpty(),
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            ChatRowTrailing(lastActivity = result.hit.sentAt, unreadCount = 0)
        },
        subtitle = {
            Text(
                text = messageLine(result.snippet),
                style = ChatRowTextStyles.secondary,
                color = CodeTheme.colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        showDivider = showDivider,
        onClick = onClick,
    )
}

/**
 * "Sender: text" or "You: text", with the author and the first match emphasised. The prefix is the
 * existing search strings formatted around nothing, so the wording and its order stay theirs.
 */
@Composable
private fun messageLine(snippet: Snippet): AnnotatedString {
    val prefix: String
    val author: String?
    when (val who = snippet.author) {
        Author.None -> { prefix = ""; author = null }
        Author.Self -> {
            prefix = stringResource(Res.string.label_searchMessageFromYou, "")
            author = prefix.trimEnd().trimEnd(':', '：')
        }
        is Author.Named -> {
            prefix = stringResource(Res.string.label_searchMessageFrom, who.name, "")
            author = who.name
        }
    }
    return buildAnnotatedString {
        val at = if (author.isNullOrEmpty()) -1 else prefix.indexOf(author)
        if (at < 0) {
            append(prefix)
        } else {
            append(prefix.substring(0, at))
            withStyle(MatchEmphasis) { append(author) }
            append(prefix.substring(at + author!!.length))
        }
        append(highlighted(snippet.text, snippet.match))
    }
}

/**
 * One emphasis for every match and author: Semibold against the regular secondary line, as on iOS,
 * with no colour change.
 */
private val MatchEmphasis = SpanStyle(fontWeight = FontWeight.SemiBold)

private fun highlighted(
    text: String,
    match: Span?,
): AnnotatedString = buildAnnotatedString {
    append(text)
    if (match != null && match.start in 0 until match.end && match.end <= text.length) {
        addStyle(MatchEmphasis, match.start, match.end)
    }
}

/** Nothing matched: the existing no-results wording, quoting the text as typed. */
@Composable
private fun NoSearchResults(query: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier.testTag(SEARCH_NO_RESULTS_TAG), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(CodeTheme.dimens.inset),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
        ) {
            Text(
                text = stringResource(Res.string.title_noSearchResults, query),
                style = CodeTheme.typography.textLarge,
                color = CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(Res.string.subtitle_noSearchResults),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}
