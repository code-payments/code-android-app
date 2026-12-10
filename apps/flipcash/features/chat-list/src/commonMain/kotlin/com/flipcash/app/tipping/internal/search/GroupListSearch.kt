package com.flipcash.app.tipping.internal.search

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.shared.chat.ui.labelInviteLinks
import com.getcode.opencode.model.core.ID
import java.text.BreakIterator
import java.text.Normalizer
import kotlin.time.Instant

/** A half-open range of UTF-16 units in the string it was found in. */
internal data class Span(val start: Int, val end: Int)

/** A stored message and the chat it is in. */
internal data class StoredMessage(val chatId: ChatId, val message: ChatMessage)

/** A message whose text matched the query. [text] is the whole text, invite links already labelled. */
internal data class MessageHit(
    val chatId: ChatId,
    val messageId: Long,
    val senderId: ID?,
    val isFromSelf: Boolean,
    val text: String,
    val sentAt: Instant,
)

/** A chat the query found: by its own name when [person] is null, otherwise by that person. */
internal data class ChatMatch<T>(val chat: T, val person: String?)

/** Who a result row names as the author of a message. */
internal sealed interface Author {
    data object None : Author
    data object Self : Author
    data class Named(val name: String) : Author
}

/** A message hit's line on its row. [match] is the first match, indexing [text]. */
internal data class Snippet(val author: Author, val text: String, val match: Span?)

/**
 * What a Groups list query finds among the listed chats: the chats it names and the messages it
 * matches. Pure, so it runs on the JVM against `test-vectors/group_list_search.json`.
 */
internal object GroupListSearch {

    /** How many characters of a hit's text show before the match, at most, once it is cut. */
    const val EXCERPT_LEAD = 24

    /**
     * The [raw] text without the Unicode White_Space at its ends, or null when nothing is left and
     * the full list shows. U+0085 and U+001C-U+001F stay: iOS keeps U+0085, and Kotlin's
     * `isWhitespace()` would otherwise trim the four separators that Unicode does not call space.
     */
    fun normalize(raw: String): String? = raw.trim(::isTrimmed).takeIf { it.isNotEmpty() }

    private fun isTrimmed(c: Char) = c.isWhitespace() && c !in '\u001C'..'\u001F'

    /** Whether [query] matches [text]; see [match]. */
    fun matches(text: String?, query: String): Boolean = match(text, query) != null

    /**
     * Where [query] first matches in [text], as a range of [text] itself. Both sides are folded one
     * character (extended grapheme cluster) at a time: decomposed, accents dropped, each scalar
     * lowercased. A match starts and ends on a character boundary, so 👩 is not in 👩‍💻, 👍 is not in
     * 👍🏽 and 하 is not in 한; a hit that misses the boundary is skipped and the search goes on. A
     * match takes the combining marks that follow its last letter, so a bold never splits a letter
     * from its accent.
     */
    fun match(text: String?, query: String): Span? {
        text ?: return null
        val needle = fold(query, mapped = false).text
        if (needle.isEmpty()) return null
        val folded = fold(text, mapped = true)
        var at = folded.text.indexOf(needle)
        if (at < 0) return null
        val size = folded.text.length
        var characters: BreakIterator? = null
        while (at >= 0) {
            val last = at + needle.length
            val startsCharacter = at == 0 || folded.starts[at] != folded.starts[at - 1]
            val endsCharacter = last == size || folded.starts[last] != folded.starts[last - 1]
            if (startsCharacter && endsCharacter) {
                val span = Span(folded.starts[at], folded.ends[last - 1])
                val boundaries = characters ?: characterBreaks(text).also { characters = it }
                if (boundaries.isBoundary(span.start) && boundaries.isBoundary(span.end)) return span
            }
            at = folded.text.indexOf(needle, at + 1)
        }
        return null
    }

    private fun characterBreaks(text: String): BreakIterator =
        BreakIterator.getCharacterInstance().apply { setText(text) }

    /** Whether the folded [text] holds the folded [needle] anywhere, boundaries aside: a cheap reject. */
    private fun mayContain(text: String, needle: String) = fold(text, mapped = false).text.contains(needle)

    /**
     * The chats of [listed] whose [name] or [people] match [query], in the order given. A name
     * match wins; otherwise the first matching person is the one the row shows.
     */
    fun <T> chats(
        listed: List<T>,
        query: String,
        name: (T) -> String?,
        people: (T) -> List<String>,
    ): List<ChatMatch<T>> {
        val needle = fold(query, mapped = false).text
        if (needle.isEmpty()) return emptyList()
        fun hit(text: String?) = text != null && mayContain(text, needle) && match(text, query) != null
        return listed.mapNotNull { chat ->
            if (hit(name(chat))) return@mapNotNull ChatMatch(chat, person = null)
            val person = people(chat).firstOrNull(::hit) ?: return@mapNotNull null
            ChatMatch(chat, person)
        }
    }

    /**
     * The names and @handles of a chat's [members] and of its [senders], the viewer left out. A
     * member's name is tried before their handle; a sender counts only when [knownName] has a name
     * for them, never their handle.
     */
    fun people(
        members: List<ChatMember>,
        viewerId: ID?,
        senders: Set<ID>,
        knownName: (ID) -> String?,
    ): List<String> {
        val others = members.filter { viewerId == null || it.userId != viewerId }
        val memberNames = others.flatMap {
            listOfNotNull(it.userProfile.displayName, it.userProfile.username?.let { handle -> "@$handle" })
        }
        val senderNames = senders.filter { it != viewerId }.mapNotNull(knownName)
        return (memberNames + senderNames).filter { it.isNotEmpty() }
    }

    private data class Latest(val at: Instant, val messageId: Long) : Comparable<Latest> {
        override fun compareTo(other: Latest): Int =
            compareValuesBy(this, other, Latest::at, Latest::messageId)
    }

    /**
     * The senders of [messages], by chat, newest latest message first (the higher message id when
     * two share an instant), so the order does not depend on how the store returned them. The
     * viewer is left out.
     */
    fun senders(messages: List<StoredMessage>): Map<ChatId, Set<ID>> {
        val latest = LinkedHashMap<ChatId, MutableMap<ID, Latest>>()
        for ((chatId, message) in messages) {
            val sender = message.senderId ?: continue
            if (message.isFromSelf) continue
            val mark = Latest(message.timestamp, message.messageId)
            val bySender = latest.getOrPut(chatId) { HashMap() }
            val seen = bySender[sender]
            if (seen == null || mark > seen) bySender[sender] = mark
        }
        return latest.mapValues { (_, bySender) ->
            bySender.entries.sortedByDescending { it.value }.mapTo(LinkedHashSet()) { it.key }
        }
    }

    /**
     * The text of [content] that a search reads: a message's text, a reply's own text, a photo's
     * caption and the handle a shared profile carries. Deleted, cash, payment request, system and
     * undecrypted content has none.
     */
    fun searchableText(content: List<MessageContent>): String? =
        content.mapNotNull(::searchableText).joinToString(" ").takeIf { it.isNotBlank() }

    private fun searchableText(content: MessageContent): String? = when (content) {
        is MessageContent.Text -> content.text
        is MessageContent.Reply -> searchableText(content.content)
        is MessageContent.Media -> content.caption?.text
        is MessageContent.Widget -> when (val widget = content.widget) {
            is WidgetContent.ShareProfile -> widget.username
            is WidgetContent.PaymentRequest, WidgetContent.Unsupported -> null
        }
        else -> null
    }

    /**
     * Every message of [messages] containing [query], newest first. An invite link reads as
     * [inviteLinkLabel], for matching and in the hit's text: its fragment is the group's key.
     * [checkpoint] runs before each message, so a caller can stop the scan by throwing from it.
     */
    fun hits(
        messages: List<StoredMessage>,
        query: String,
        inviteLinkLabel: String,
        checkpoint: () -> Unit = {},
    ): List<MessageHit> {
        val needle = fold(query, mapped = false).text
        if (needle.isEmpty()) return emptyList()
        return messages.mapNotNull { (chatId, message) ->
            checkpoint()
            val text = searchableText(message.content)
                ?.let { labelInviteLinks(it, inviteLinkLabel) }
                ?: return@mapNotNull null
            if (!mayContain(text, needle) || match(text, query) == null) return@mapNotNull null
            MessageHit(
                chatId = chatId,
                messageId = message.messageId,
                senderId = message.senderId,
                isFromSelf = message.isFromSelf,
                text = text,
                sentAt = message.timestamp,
            )
        }.sortedWith(compareByDescending<MessageHit> { it.sentAt }.thenByDescending { it.messageId })
    }

    /** The [hits] that sit in one of the [listed] chats, in the order given. */
    fun listedHits(hits: List<MessageHit>, listed: Set<ChatId>): List<MessageHit> =
        hits.filter { it.chatId in listed }

    /**
     * A message hit's line, naming the author as the chat preview would: "You" for the viewer, in
     * a group the member's name or else a name known from elsewhere, and no one in a one-to-one chat.
     */
    fun snippet(
        hit: MessageHit,
        isGroup: Boolean,
        viewerId: ID?,
        memberName: (ID) -> String?,
        knownName: (ID) -> String?,
        query: String,
    ): Snippet {
        val senderId = hit.senderId
        val author = when {
            hit.isFromSelf || (senderId != null && senderId == viewerId) -> Author.Self
            isGroup && senderId != null ->
                listOf(memberName(senderId), knownName(senderId))
                    .firstOrNull { !it.isNullOrEmpty() }
                    ?.let(Author::Named)
                    ?: Author.None
            else -> Author.None
        }
        val excerpt = excerpt(hit.text, query)
        return Snippet(author, excerpt.text, excerpt.match)
    }

    /** [text] on one line, cut shortly before a match, with the match's range in it. */
    data class Excerpt(val text: String, val match: Span?)

    /**
     * [text] on one line, cut at a word shortly before [query]'s first match and marked with "…".
     * Line breaks read as single spaces. The lead counts characters (grapheme clusters), not UTF-16
     * units, and the cut never splits one.
     */
    fun excerpt(text: String, query: String): Excerpt {
        val line = text.split(LineBreak).filter { it.isNotEmpty() }.joinToString(" ")
        val match = match(line, query) ?: return Excerpt(line, null)
        val characters = characterBreaks(line)
        var start = match.start
        repeat(EXCERPT_LEAD) {
            val before = characters.preceding(start)
            if (before == BreakIterator.DONE) return Excerpt(line, match)
            start = before
        }
        if (start == 0) return Excerpt(line, match)
        // Forward to the next word, so the cut never splits one.
        val space = line.indexOf(' ', start)
        if (space in start until match.start) start = space + 1
        if (!characters.isBoundary(start)) start = characters.following(start)
        val shift = 1 - start
        return Excerpt("…" + line.substring(start), Span(match.start + shift, match.end + shift))
    }

    private val LineBreak = Regex("\r\n|[\n\r\u000B\u000C\u0085  ]")

    private class Folded(val text: String, val starts: IntArray, val ends: IntArray)

    private val NoOffsets = IntArray(0)

    /**
     * [raw] folded for comparison: decomposed, accents dropped, lowercased. With [mapped], each
     * folded char also records the span of the original it came from (a letter and the marks that
     * follow it), so a match can be mapped back.
     */
    private fun fold(raw: String, mapped: Boolean): Folded {
        val out = StringBuilder(raw.length)
        var starts = if (mapped) IntArray(raw.length + 1) else NoOffsets
        var ends = if (mapped) IntArray(raw.length + 1) else NoOffsets
        var size = 0
        var i = 0
        while (i < raw.length) {
            val clusterStart = i
            i += Character.charCount(raw.codePointAt(i))
            while (i < raw.length && isMark(raw.codePointAt(i))) i += Character.charCount(raw.codePointAt(i))
            val piece = stripMarks(Normalizer.normalize(raw.substring(clusterStart, i), Normalizer.Form.NFD))
                .lowercase()
            if (mapped) {
                if (size + piece.length > starts.size) {
                    starts = starts.copyOf((starts.size + piece.length) * 2)
                    ends = ends.copyOf(starts.size)
                }
                for (k in piece.indices) {
                    starts[size + k] = clusterStart
                    ends[size + k] = i
                }
            }
            size += piece.length
            out.append(piece)
        }
        return Folded(out.toString(), starts, ends)
    }

    private fun isMark(codePoint: Int) = Character.getType(codePoint) == Character.NON_SPACING_MARK.toInt()

    private fun stripMarks(s: String): String {
        var i = 0
        while (i < s.length && !isMark(s.codePointAt(i))) i += Character.charCount(s.codePointAt(i))
        if (i == s.length) return s
        val out = StringBuilder(s.length)
        i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (!isMark(cp)) out.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        return out.toString()
    }
}
