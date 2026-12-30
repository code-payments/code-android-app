package com.flipcash.app.persistence.sources

import com.flipcash.app.persistence.inTransaction
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.converters.mergePointer
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ChatMemberDataSource @Inject constructor(
    private val mapper: ChatEntityMapper,
) {

    private val db: FlipcashDatabase?
        get() = FlipcashDatabase.getInstance()

    /** False while there is no store to read, when a null answer from it means nothing. */
    val isAvailable: Boolean get() = db != null

    fun observeMembers(chatId: ChatId): Flow<List<ChatMember>> =
        db?.chatMemberDao()?.observeMembersForChat(mapper.chatIdHex(chatId))?.map { entities ->
            entities.map { mapper.toMember(it) }
        } ?: emptyFlow()

    fun observeAll(): Flow<Map<String, List<ChatMember>>> =
        db?.chatMemberDao()?.observeAll()?.map { entities ->
            entities.groupBy { it.member.chatIdHex }
                .mapValues { (_, members) -> members.map { mapper.toMember(it) } }
        } ?: emptyFlow()

    /** Resolves the [chatType] DM chat id that [userId] is a member of, or null if none is cached. */
    suspend fun getChatIdForUser(userId: ID, chatType: ChatType): ChatId? {
        val hex = db?.chatMemberDao()
            ?.getChatIdForMember(mapper.userIdHex(userId), chatType.name)
            ?: return null
        return mapper.chatIdFromHex(hex)
    }

    suspend fun getMembersForChat(chatId: ChatId): List<ChatMember> =
        getMembersForChat(mapper.chatIdHex(chatId))

    suspend fun getMembersForChat(chatIdHex: String): List<ChatMember> =
        db?.chatMemberDao()?.getMembersForChat(chatIdHex)?.map { mapper.toMember(it) } ?: emptyList()

    /** The READ pointer [selfId] has already advanced to in [chatId], or 0 if none is cached. */
    suspend fun getSelfReadPointer(chatId: ChatId, selfId: ID): Long =
        getSelfReadPointerOrNull(chatId, selfId) ?: 0L

    /**
     * The READ pointer [selfId] has already advanced to in [chatId]: 0 when the self row carries
     * none, `null` when there is no self row. A group's roster is paged, so a missing row means
     * nothing is known, not that nothing has been read.
     */
    suspend fun getSelfReadPointerOrNull(chatId: ChatId, selfId: ID): Long? =
        // The self row alone. Loading the roster with its profiles to find it cost a chat open
        // most of its unread-boundary time in a large group.
        db?.chatMemberDao()
            ?.getMember(mapper.chatIdHex(chatId), mapper.userIdHex(selfId))
            ?.let { self -> mapper.pointers(self).firstOrNull { it.type == PointerType.READ }?.value ?: 0L }

    /**
     * The READ pointer [selfId]'s row in each chat of [incoming] will hold once that chat's server
     * copy is written over it: the row's own pointer merged with the copy by [mergePointer], the
     * rule the write applies. Null for a chat where neither has one. An older copy is ignored
     * whole, and a copy at the held message only fills a stamp the row lacks, so a row ahead of
     * the server keeps no stamp until its own advance or a later copy brings one. One read covers
     * every chat.
     */
    suspend fun selfReadPointersAfterWrite(
        selfId: ID,
        incoming: Map<ChatId, MessagePointer?>,
    ): Map<ChatId, MessagePointer?> {
        if (incoming.isEmpty()) return emptyMap()
        val held = db?.chatMemberDao()
            ?.getMembersForUser(mapper.userIdHex(selfId))
            .orEmpty()
            .associate { row -> row.chatIdHex to row.pointersJson?.firstOrNull { it.type == PointerType.READ.name } }
        return incoming.mapValues { (chatId, copy) ->
            val own = held[mapper.chatIdHex(chatId)]
            val kept = if (copy == null) own else mergePointer(own, mapper.pointerSerialized(copy))
            kept?.let(mapper::pointer)
        }
    }

    /**
     * [getSelfReadPointerOrNull] as a stream, so the pointer the read reporter advances is the one
     * observers see. Pointer values only: a profile or roster write touches the self row without
     * moving the pointer, and must not wake anyone downstream. Resolved through
     * [FlipcashDatabase.observeInstance], so a subscriber that starts before the per-user DB exists
     * sees `null` until it does, and follows an account switch onto the new DB.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSelfReadPointer(chatId: ChatId, selfId: ID): Flow<Long?> =
        FlipcashDatabase.observeInstance().flatMapLatest { database ->
            database?.chatMemberDao()
                ?.observeMember(mapper.chatIdHex(chatId), mapper.userIdHex(selfId))
                ?.map { self ->
                    self?.let { mapper.pointers(it).firstOrNull { p -> p.type == PointerType.READ }?.value ?: 0L }
                }
                ?: flowOf(null)
        }.distinctUntilChanged()

    suspend fun upsert(chatId: ChatId, members: List<ChatMember>) {
        val database = db ?: return
        val hex = mapper.chatIdHex(chatId)
        // Member rows and their normalized profiles are written in one transaction so a
        // member never observes a missing profile mid-write. Profiles go first (the
        // @Relation reads them).
        database.inTransaction {
            database.userProfileDao().upsertMembers(profileRows(members))
            database.chatMemberDao().upsert(members.map { mapper.toEntity(hex, it) })
        }
    }

    /**
     * Moves [pointer]'s member forward in [chatId], whether or not that member has synced yet.
     * A pointer already ahead of [pointer] stays where it is.
     *
     * The read-merge-write runs inside the DAO so a feed sync landing between the two halves
     * cannot be lost.
     */
    suspend fun updatePointers(chatId: ChatId, pointer: MessagePointer, store: AccountStore? = null) {
        store.orOpen {
            it.chatMemberDao().advancePointer(
                chatIdHex = mapper.chatIdHex(chatId),
                userIdHex = mapper.userIdHex(pointer.userId),
                pointer = mapper.pointerSerialized(pointer),
            )
        }
    }

    /**
     * Replaces a chat's membership with [members], keeping the rows that survive instead of
     * clearing the table first. A wipe takes each member's pointers with it, and the refresh
     * that follows can only restore what the server knew at fetch time — so a read the client
     * has advanced locally but not yet reported would be lost.
     */
    suspend fun replaceMembers(chatId: ChatId, members: List<ChatMember>) {
        if (members.isEmpty()) {
            deleteForChat(chatId)
            return
        }

        val database = db ?: return
        val hex = mapper.chatIdHex(chatId)
        database.inTransaction {
            database.userProfileDao().upsertMembers(profileRows(members))
            database.chatMemberDao().upsert(members.map { mapper.toEntity(hex, it) })
            database.chatMemberDao().deleteMembersNotIn(
                chatIdHex = hex,
                keepUserIdHexes = members.map { mapper.userIdHex(it.userId) },
            )
        }
    }

    /**
     * Drops one member of [chatId]. What a `MemberLeft` roster change applies — [replaceMembers]
     * cannot, because a roster change names who left rather than who remains.
     */
    suspend fun deleteMember(chatId: ChatId, userId: ID) {
        db?.chatMemberDao()?.deleteMember(
            chatIdHex = mapper.chatIdHex(chatId),
            userIdHex = mapper.userIdHex(userId),
        )
    }

    suspend fun deleteForChat(chatId: ChatId) {
        db?.chatMemberDao()?.deleteForChat(mapper.chatIdHex(chatId))
    }

    suspend fun clear() {
        db?.chatMemberDao()?.deleteAll()
    }

    /**
     * The `user_profiles` rows [members] can vouch for.
     *
     * A member can arrive with no name, picture or handle — the mapper builds a profile whether or
     * not the server sent one. Writing that as a full-row replace would wipe whatever a `GetProfile`
     * had already filled in, and leave a blank row the transcript cannot tell from a nameless one. Left out instead: the member row still lands, and a sender with no profile row is
     * what makes the transcript fetch one.
     */
    private fun profileRows(members: List<ChatMember>) = members
        .filter { member ->
            val profile = member.userProfile
            profile.displayName.isNotBlank() ||
                profile.profilePicture != null ||
                !profile.username.isNullOrBlank()
        }
        .map { mapper.toProfileEntity(it) }
}
