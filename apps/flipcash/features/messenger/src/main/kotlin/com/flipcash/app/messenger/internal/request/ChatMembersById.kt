package com.flipcash.app.messenger.internal.request

import com.flipcash.services.models.chat.ChatMember
import com.getcode.opencode.model.core.ID

/**
 * A chat's people by user id, for a request's names and avatars: the group's roster once it has
 * one, otherwise the members this device holds for the chat. A tip DM has no roster, only its
 * counterpart, so without the fallback its tray and details read "Pay Someone" with a blank avatar.
 */
internal fun chatMembersById(roster: List<ChatMember>?, held: List<ChatMember>): Map<ID, ChatMember> =
    (roster?.takeIf { it.isNotEmpty() } ?: held).associateBy { it.userId }
