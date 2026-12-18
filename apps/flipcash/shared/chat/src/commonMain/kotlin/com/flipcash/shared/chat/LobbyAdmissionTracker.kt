package com.flipcash.shared.chat

import com.flipcash.analytics.JoinMethod
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.GroupEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coordinates pending lobby requests with incoming group memberships so `Group: Joined` with
 * `Join Method` Approved fires once per approved request, and never on denial, cancel, or invite
 * join.
 */
interface LobbyAdmissionSink {
    suspend fun beginInviteJoin(chatId: ChatId)
    suspend fun endInviteJoin(chatId: ChatId)
    suspend fun clear(chatId: ChatId)
    suspend fun clearAll()
    suspend fun onLeftLobby(chatId: ChatId, metadata: ChatMetadata? = null)
    suspend fun onMemberChatObserved(metadata: ChatMetadata)
    suspend fun onGroupFeedSynced(chats: List<ChatMetadata>)

    companion object {
        val None: LobbyAdmissionSink = object : LobbyAdmissionSink {
            override suspend fun beginInviteJoin(chatId: ChatId) = Unit
            override suspend fun endInviteJoin(chatId: ChatId) = Unit
            override suspend fun clear(chatId: ChatId) = Unit
            override suspend fun clearAll() = Unit
            override suspend fun onLeftLobby(chatId: ChatId, metadata: ChatMetadata?) = Unit
            override suspend fun onMemberChatObserved(metadata: ChatMetadata) = Unit
            override suspend fun onGroupFeedSynced(chats: List<ChatMetadata>) = Unit
        }
    }
}

@Singleton
class LobbyAdmissionTracker @Inject constructor(
    private val store: LobbyRequestStore,
    private val metadataDataSource: ChatMetadataDataSource,
    private val messageDataSource: ChatMessageDataSource,
    private val userManager: UserManager,
    private val analytics: FlipcashAnalytics,
) : LobbyAdmissionSink {

    private val mutex = Mutex()

    /**
     * Requests removed from [store] when `inLobby` went false or `AlreadyMember` returned, waiting
     * for the triggered feed sync to confirm admission vs denial. Value is remaining sync passes
     * before a missing chat is treated as denied (2 covers an in-flight sync plus its trailing run).
     */
    private val awaitingFeedAdmission = mutableMapOf<ChatId, Int>()

    /** Chats with an invite join currently in flight, suppressed from firing as Approved. */
    private val inviteJoinsInFlight = mutableSetOf<ChatId>()

    override suspend fun beginInviteJoin(chatId: ChatId) {
        mutex.withLock { inviteJoinsInFlight += chatId }
    }

    override suspend fun endInviteJoin(chatId: ChatId) {
        mutex.withLock { inviteJoinsInFlight -= chatId }
    }

    override suspend fun clear(chatId: ChatId) {
        mutex.withLock {
            inviteJoinsInFlight -= chatId
            awaitingFeedAdmission -= chatId
            store.remove(chatId)
        }
    }

    override suspend fun clearAll() {
        mutex.withLock {
            inviteJoinsInFlight.clear()
            awaitingFeedAdmission.clear()
        }
    }

    override suspend fun onLeftLobby(chatId: ChatId, metadata: ChatMetadata?) {
        mutex.withLock {
            val wasPending = chatId in store.observe().first() || chatId in awaitingFeedAdmission
            store.remove(chatId)
            if (!wasPending || chatId in inviteJoinsInFlight) return

            if (metadataDataSource.isMember(chatId)) {
                awaitingFeedAdmission -= chatId
                val memberCount = metadata?.rosterSummary?.memberCount?.takeIf { it > 0L }
                    ?: runCatching { metadataDataSource.observeById(chatId).firstOrNull()?.memberCount }.getOrNull()
                    ?: 0L
                val approvedBy = findSelfUserJoined(chatId, metadata)?.admittedBy
                emitApprovedJoin(chatId, memberCount, approvedBy)
            } else {
                awaitingFeedAdmission[chatId] = FEED_SYNC_PASSES
            }
        }
    }

    override suspend fun onMemberChatObserved(metadata: ChatMetadata) {
        mutex.withLock {
            val chatId = metadata.chatId
            if (chatId in inviteJoinsInFlight) return
            val wasPending = chatId in store.observe().first() || chatId in awaitingFeedAdmission
            if (!wasPending) return

            store.remove(chatId)
            awaitingFeedAdmission -= chatId
            val approvedBy = findSelfUserJoined(chatId, metadata)?.admittedBy
            emitApprovedJoin(chatId, metadata.rosterSummary.memberCount, approvedBy)
        }
    }

    override suspend fun onGroupFeedSynced(chats: List<ChatMetadata>) {
        mutex.withLock {
            val stored = store.observe().first()
            val pending = (stored.keys + awaitingFeedAdmission.keys) - inviteJoinsInFlight
            if (pending.isEmpty()) return

            val byId = chats.associateBy { it.chatId }
            for (chatId in pending) {
                val chat = byId[chatId]
                if (chat != null) {
                    store.remove(chatId)
                    awaitingFeedAdmission -= chatId
                    val approvedBy = findSelfUserJoined(chatId, chat)?.admittedBy
                    emitApprovedJoin(chatId, chat.rosterSummary.memberCount, approvedBy)
                } else if (chatId in awaitingFeedAdmission) {
                    val remaining = (awaitingFeedAdmission[chatId] ?: 1) - 1
                    if (remaining <= 0) awaitingFeedAdmission -= chatId
                    else awaitingFeedAdmission[chatId] = remaining
                }
            }
        }
    }

    private suspend fun findSelfUserJoined(
        chatId: ChatId,
        metadata: ChatMetadata?,
    ): MessageContent.SystemEvent.UserJoined? =
        findSelfUserJoinedEvent(chatId, metadata, userManager.accountId, messageDataSource)

    private fun emitApprovedJoin(chatId: ChatId, memberCount: Long, approvedBy: ID?) {
        analytics.track(
            GroupEvents.joined(
                state = AnalyticsState.SUCCESS,
                error = null,
                memberCount = (memberCount - 1).coerceAtLeast(0).toInt(),
                gated = false,
                chatId = chatId.analyticsId,
                joinMethod = JoinMethod.APPROVED,
                source = null,
                inviterId = null,
                approvedBy = approvedBy?.analyticsId,
            )
        )
    }

    private companion object {
        const val FEED_SYNC_PASSES = 2
    }
}

/**
 * Finds the viewer's own [MessageContent.SystemEvent.UserJoined] notice from [metadata]'s last
 * message or the stored messages for [chatId], newest first. Returns null if the viewer's id is
 * unknown or no matching notice is loaded.
 */
internal suspend fun findSelfUserJoinedEvent(
    chatId: ChatId,
    metadata: ChatMetadata?,
    selfId: ID?,
    messageDataSource: ChatMessageDataSource,
): MessageContent.SystemEvent.UserJoined? {
    selfId ?: return null
    val fromLast = metadata?.lastMessage?.content
        ?.asSequence()
        ?.mapNotNull { (it as? MessageContent.System)?.event as? MessageContent.SystemEvent.UserJoined }
        ?.lastOrNull { it.userId == selfId }
    if (fromLast != null) return fromLast
    val messages = runCatching { messageDataSource.observeMessages(chatId).firstOrNull() }.getOrNull().orEmpty()
    return messages
        .asSequence()
        .flatMap { it.content.asSequence() }
        .mapNotNull { (it as? MessageContent.System)?.event as? MessageContent.SystemEvent.UserJoined }
        .lastOrNull { it.userId == selfId }
}
