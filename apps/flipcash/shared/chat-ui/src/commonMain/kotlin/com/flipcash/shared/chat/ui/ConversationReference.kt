package com.flipcash.shared.chat.ui

import com.getcode.opencode.model.core.ID
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.LobbyMember
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.ViewerState
import com.flipcash.services.models.nameOrHandle
import kotlin.time.Instant

/** Presentation state derived from an existing DM with a contact. */
data class ConversationReference(
    val chatId: ChatId,
    /**
     * Counterparty account id, when the chat has a resolved member. Rows need it to re-mint
     * [image]'s download URL: the picture is not the caller's, so only that user's profile
     * authorizes reading it.
     */
    val userId: ID? = null,
    /** Counterparty display name — used when the row has no separate contact (e.g. tip DMs). */
    val displayName: String? = null,
    /**
     * Counterparty public `@handle`, or null when they haven't claimed one. Only tip DMs carry
     * one — a contact DM's counterparty is addressed by phone number.
     */
    val handle: String? = null,
    /** Counterparty avatar media; resolve a URL via [MediaItem.url]. */
    val image: MediaItem? = null,
    /** The chat's own title. Only groups have one; a DM is named by its counterparty. */
    val title: String? = null,
    /** Whether this row is a group. Decides where the name and the avatar's authority come from. */
    val isGroup: Boolean = false,
    /** The chat's type, for what the row hands on — the mute sheet's analytics need a DM's kind. */
    val chatType: ChatType = if (isGroup) ChatType.GROUP else ChatType.UNKNOWN,
    val lastMessagePreview: String? = null,
    /**
     * Whether the chat has any message at all.
     *
     * Separate from [lastMessagePreview] being null, which a chat with messages can also be — media
     * and system events have no preview line yet. Only this says the chat was created and never
     * spoken in, which is the one case a row can call empty.
     */
    val hasMessages: Boolean = true,
    /**
     * Whether this is a group still waiting for its first guests (see [groupAwaitsInvites]). Only
     * changes what an empty row says: a chat with messages has something better to show.
     */
    val awaitsInvites: Boolean = false,
    /** The chat's last-activity timestamp; drives recency sorting and the row's trailing timestamp. */
    val lastActivity: Instant? = null,
    /** Messages past the viewer's READ pointer: 0 when read, null when unread with no number to show (a dot). */
    val unreadCount: Int? = 0,
    val isTyping: Boolean = false,
    /**
     * The viewer's own state on this chat, which is where the row's mute comes from.
     *
     * The state itself rather than a muted flag: a timed mute lapses with nothing sent to say so,
     * so a boolean resolved when the row was built would go stale in place. [MutedIndicator] holds
     * the deadline and stops drawing at it.
     */
    val viewerState: ViewerState? = null,
    /**
     * Who waits to join, newest first, when this is a private group the viewer hosts; empty
     * otherwise. Requests read as unread on the row: they add to its count and move its time.
     */
    val joinRequests: List<LobbyMember> = emptyList(),
    /** Marked unread on this device ([com.flipcash.shared.chat.ChatMarkedUnreadStore]). */
    val markedUnread: Boolean = false,
) {
    /** Unread messages, or marked unread: what the read actions and Read All go by. */
    val isUnread: Boolean get() = unreadCount != 0 || markedUnread

    /** The time the row shows and sorts by: the later of [lastActivity] and the newest request. */
    val rowActivity: Instant?
        get() {
            val newestRequest = joinRequests.maxOfOrNull { it.enteredAt } ?: return lastActivity
            return if (lastActivity == null || newestRequest > lastActivity) newestRequest else lastActivity
        }

    /**
     * The row's unread pill: unread messages plus pending requests. A null [unreadCount] stays
     * null (unread by an unknown count), since adding to an unknown number gives an unknown one,
     * and so does a [markedUnread] chat with nothing to count.
     */
    val rowUnreadCount: Int?
        get() {
            val count = unreadCount?.plus(joinRequests.size) ?: return null
            // A marked chat with nothing counted draws the no-count dot; a known count wins.
            return if (count == 0 && markedUnread) null else count
        }

    /**
     * What to call this row: the chat's [title] for a group, otherwise the counterparty's
     * [displayName], or their [handle] when they have no name.
     *
     * The same rule [com.flipcash.app.core.chat.ChatParticipant.name] applies in the messenger, so a
     * tip DM reads the same in the list as it does once opened.
     */
    val name: String? get() = if (isGroup) title else nameOrHandle(displayName, handle)

    /**
     * What authorizes re-minting [image]'s download URL.
     *
     * A group's picture hangs off the chat's public profile, not a member's — passing a user id for
     * it resolves nothing and the row falls back to initials. Answered here rather than at the call
     * site so a row cannot get it wrong.
     */
    val avatarAccess: BlobAccessContext
        get() = if (isGroup) {
            BlobAccessContext.ChatProfile(chatId)
        } else {
            BlobAccessContext.profile(userId)
        }
}