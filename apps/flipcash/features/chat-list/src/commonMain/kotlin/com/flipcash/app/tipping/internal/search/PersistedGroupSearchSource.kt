package com.flipcash.app.tipping.internal.search

import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.utils.hexEncodedString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.firstOrNull
import javax.inject.Inject

/** The stored messages and members of the chats being searched, read from the database. */
internal class PersistedGroupSearchSource @Inject constructor(
    private val messages: ChatMessageDataSource,
    private val members: ChatMemberDataSource,
    private val chatCoordinator: ChatCoordinator,
) : GroupSearchSource {

    override suspend fun read(listed: List<ChatId>): GroupSearchData {
        // A closed database has no flow to read: that is a failed read, not a chat without members.
        val roster = checkNotNull(members.observeAll().firstOrNull()) { "database is not open" }
            .mapKeys { (chatIdHex, _) -> ChatId(chatIdHex) }
        val profiles = chatCoordinator.currentSenderProfiles().orEmpty()
        // Every stored message of the listed chats, not the newest few: the search must not call a
        // stored message "No results". Read after the roster, so a failure here still leaves the
        // members to match.
        val stored = try {
            messages.getSearchableIn(listed)
                .map { (chatIdHex, message) -> StoredMessage(ChatId(chatIdHex), message) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportSearchReadFailure(e)
            null
        }
        return GroupSearchData(
            messages = stored,
            members = roster,
            knownName = { id -> profiles[id.hexEncodedString()]?.displayName?.takeIf { it.isNotBlank() } },
        )
    }
}
