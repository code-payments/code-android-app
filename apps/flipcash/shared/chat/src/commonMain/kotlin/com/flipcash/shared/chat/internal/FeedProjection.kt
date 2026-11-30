package com.flipcash.shared.chat.internal

import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.services.models.chat.isDmAddressable
import com.getcode.opencode.model.core.ID

/**
 * The two rules a conversation row has to pass to be shown, kept apart from the delegate so the
 * list and its paged form apply exactly the same ones.
 */

private fun isSelf(member: ChatMember, selfId: ID?, selfPhone: String?): Boolean =
    member.userId == selfId ||
        (selfPhone != null && member.userProfile.verifiedPhoneNumber == selfPhone)

/**
 * Whether [metadata] belongs in the conversation list.
 *
 * A DM is its counterparty — with no addressable other member there is no name to draw, so it is
 * dropped. A group carries its own title and picture and is renderable on its own, however much of
 * its roster the device happens to hold.
 */
internal fun isRenderable(metadata: ChatMetadata, selfId: ID?, selfPhone: String?): Boolean {
    // Hidden chats (e.g. a DM the user blocked) must not surface in the feed.
    if (metadata.isHidden) return false
    if (metadata.type == ChatType.GROUP) return true

    val otherMember = metadata.members.firstOrNull { !isSelf(it, selfId, selfPhone) } ?: return false
    // Contact DMs require a resolvable identity (phone / display name). Tip DMs are identified by
    // user id and have no phone by design, so they are never dropped.
    return isDmAddressable(metadata.type, otherMember.userProfile)
}

/** The signed-in user's READ pointer in [metadata], or null when there is none. */
internal fun selfReadPointer(metadata: ChatMetadata, selfId: ID?): MessagePointer? =
    metadata.members
        .firstOrNull { it.userId == selfId }
        ?.pointers
        ?.firstOrNull { it.type == PointerType.READ }

/**
 * The rules an unread count is settled by, tried in this order. iOS applies the same ones;
 * `test-vectors/unread_count.json` holds both to them and numbers them 1 to 4.
 */
internal enum class UnreadRule {
    /** 1. No READ pointer: nothing has been read, so the newest message's stamp is the count. */
    NoPointer,

    /** 2. The pointer is at or past the newest message: nothing is unread. */
    PointerAtLatest,

    /** 3. The pointer carries the stamp of the message it names. */
    PointerStamp,

    /**
     * 4. The pointer carries no stamp, having last moved before the server recorded one, so the
     * stamp is read off the message it names.
     */
    LookedUpStamp,
}

internal fun unreadRule(latestId: Long, pointer: MessagePointer?): UnreadRule = when {
    pointer == null -> UnreadRule.NoPointer
    pointer.value >= latestId -> UnreadRule.PointerAtLatest
    pointer.unreadSeq != null -> UnreadRule.PointerStamp
    else -> UnreadRule.LookedUpStamp
}

/**
 * How many messages up to the newest one ([latestId], stamped [latestUnreadSeq]) are unread past
 * [pointer], never below 0.
 *
 * The server stamps each message with a running count of unread-eligible messages (`unreadSeq`),
 * so the count is the newest stamp less the stamp at the pointer, which [unreadRule] says where to
 * find. Only [UnreadRule.LookedUpStamp] calls [unreadSeqAt], and a null from it leaves the count
 * unknown.
 */
internal fun countUnread(
    latestId: Long,
    latestUnreadSeq: Long,
    pointer: MessagePointer?,
    unreadSeqAt: (messageId: Long) -> Long?,
): Long? {
    val readStamp = when (unreadRule(latestId, pointer)) {
        UnreadRule.NoPointer -> 0L
        UnreadRule.PointerAtLatest -> return 0L
        UnreadRule.PointerStamp -> pointer?.unreadSeq
        UnreadRule.LookedUpStamp -> pointer?.let { unreadSeqAt(it.value) }
    } ?: return null
    return (latestUnreadSeq - readStamp).coerceAtLeast(0L)
}

/**
 * How many messages past the signed-in user's READ pointer the chat holds: 0 when it's read, null
 * when it's unread but the number can't be known. [countUnread] does the counting; this decides
 * which message it counts up to.
 *
 * The chat is read when the newest visible message is the user's own. A group's roster is paged:
 * the members the device holds are a slice, and the signed-in user's own row may not be in it.
 * Falling back to no pointer there would mark every group unread until the slice caught up, so an
 * absent self row means "not known yet" for a group. On a DM both members always arrive together,
 * so absence means nothing has been read.
 */
internal fun unreadCount(
    metadata: ChatMetadata,
    selfId: ID?,
    basis: UnreadBasis? = null,
    unreadSeqAt: (messageId: Long) -> Long?,
): Int? {
    if (metadata.type == ChatType.GROUP && metadata.members.none { it.userId == selfId }) return 0

    // The preview and the unread check part ways on a share payment the viewer did not receive: it
    // is the row's preview and never unread.
    val lastMessage = (if (basis != null) basis.latest else metadata.lastMessage) ?: return 0
    if (lastMessage.senderId == selfId) return 0

    val counted = countUnread(
        latestId = lastMessage.messageId,
        latestUnreadSeq = lastMessage.unreadSeq,
        pointer = selfReadPointer(metadata, selfId),
        unreadSeqAt = unreadSeqAt,
    ) ?: return null
    if (counted == 0L) return 0
    // The message being counted is itself past the pointer, so at least one is unread whatever the
    // stamps say about the share payments between.
    return (counted.toInt() - (basis?.uncounted ?: 0)).coerceAtLeast(1)
}

/**
 * What the unread check reads when it can't read the preview: a chat whose unread range holds share
 * payments the viewer did not receive. Those are previews and drawn rows for every member, unread
 * only for the request's creator.
 *
 * [latest] is the newest message that may count, null when there is none. [uncounted] is how many
 * such share payments sit past the READ pointer up to [latest]; the server stamps them like any
 * cash message, so they come back off the stamp difference.
 */
data class UnreadBasis(val latest: ChatMessage?, val uncounted: Int)

/**
 * Whether [message] is a share payment someone other than [selfId] received. Mirrors the DAO's
 * `COUNTS_AS_UNREAD`.
 */
internal fun ChatMessage.isShareForSomeoneElse(selfId: ID?): Boolean =
    content.any { it is MessageContent.Cash && it.paymentRequestId != null && it.receiver != selfId }
