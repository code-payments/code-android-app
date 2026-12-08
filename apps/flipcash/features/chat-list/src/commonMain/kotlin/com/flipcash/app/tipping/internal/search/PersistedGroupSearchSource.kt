package com.flipcash.app.tipping.internal.search

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.utils.hexEncodedString
import kotlinx.coroutines.flow.firstOrNull
import javax.inject.Inject

/** The stored messages and members of the chats being searched, read from the database. */
internal class PersistedGroupSearchSource @Inject constructor(
    private val messages: ChatMessageDataSource,
    private val members: ChatMemberDataSource,
    private val chatCoordinator: ChatCoordinator,
) : GroupSearchSource {

    override suspend fun read(listed: List<ChatId>): GroupSearchData {
        val stored = messages.getSearchableIn(listed, MESSAGE_LIMIT)
            .map { (chatIdHex, message) -> StoredMessage(ChatId(chatIdHex), message) }
        // A closed database has no flow to read: that is a failed read, not a chat without members.
        val roster = checkNotNull(members.observeAll().firstOrNull()) { "database is not open" }
            .mapKeys { (chatIdHex, _) -> ChatId(chatIdHex) }
        val profiles = chatCoordinator.currentSenderProfiles().orEmpty()
        return GroupSearchData(
            messages = stored,
            members = roster,
            knownName = { id -> profiles[id.hexEncodedString()]?.displayName?.takeIf { it.isNotBlank() } },
        )
    }

    companion object {
        /** The newest messages read, across the listed chats. As global search caps them. */
        const val MESSAGE_LIMIT = 5000
    }
}
