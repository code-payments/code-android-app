package com.flipcash.app.persistence.sources

import androidx.paging.PagingSource
import com.flipcash.app.persistence.inTransaction
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.dao.ChatMessageDao
import com.flipcash.app.persistence.dao.StoredMessageRow
import com.flipcash.app.persistence.entities.ChatHistoryGapEntity
import com.flipcash.app.persistence.entities.ChatMessageEntity
import com.flipcash.app.persistence.sources.mapper.chat.ChatEntityMapper
import com.flipcash.services.chat.MessageEncryption
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.app.persistence.entities.MessageStatus
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.persistence.PagingDataSource
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.RandomId
import com.getcode.utils.TraceType
import com.getcode.utils.base58
import com.getcode.utils.hexEncodedString
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class PendingMessage(
    val message: ChatMessage,
    val clientMessageId: ClientMessageId,
)

/** Ids per `IN` query, under SQLite's bound-variable limit. */
private const val EXISTING_IDS_CHUNK = 500

/** Messages already opened by [ChatMessageDataSource.prepare], ready for one write. */
class PreparedMessages internal constructor(internal val byChat: Map<ChatId, List<ChatMessage>>)

@Singleton
class ChatMessageDataSource @Inject constructor(
    private val mapper: ChatEntityMapper,
    private val userManager: UserManager,
    private val opener: IncomingMessageOpener,
) : PagingDataSource<Long, ChatMessage, List<ChatMessage>, Int, ChatMessageEntity> {

    private val db: FlipcashDatabase?
        get() = FlipcashDatabase.getInstance()

    private var activeChatId: ChatId? = null

    /**
     * Client ids of pending rows that only a copy echoing the id may settle, by the account that
     * sent them: another account's rows are not these ids' rows, even under the same id.
     */
    private val pairedByEchoOnly = MutableStateFlow<Set<Pair<ID, String>>>(emptySet())

    private fun echoOnlyOf(account: ID?): Set<String> =
        pairedByEchoOnly.value.mapNotNullTo(mutableSetOf()) { (owner, hex) -> hex.takeIf { owner == account } }

    /**
     * What a send's answer does to its pending row, kept because [owner]'s database had been
     * replaced when the answer arrived. Applied once [owner] is signed in again.
     */
    private class HeldSettlement(
        val owner: ID,
        val clientIdHex: String,
        val write: suspend (FlipcashDatabase) -> Unit,
    )

    /** Oldest first. Written under [settlements]. */
    private val heldSettlements = MutableStateFlow<List<HeldSettlement>>(emptyList())

    /** Orders held settlements against the login sweep that would otherwise fail their rows. */
    private val settlements = Mutex()

    fun setActiveChatId(chatId: ChatId) {
        activeChatId = chatId
    }

    // region PagingDataSource

    override fun observe(): PagingSource<Int, ChatMessageEntity> {
        val id = activeChatId ?: return emptyPagingSource()
        return db?.chatMessageDao()?.observeMessagesPaged(mapper.chatIdHex(id))
            ?: emptyPagingSource()
    }

    override suspend fun getById(id: Long): ChatMessage? {
        val hex = activeChatId?.let { mapper.chatIdHex(it) } ?: return null
        return db?.chatMessageDao()?.getLatest(hex)?.let { toChatMessage(it) }
    }

    override suspend fun get(): List<ChatMessage> {
        val hex = activeChatId?.let { mapper.chatIdHex(it) } ?: return emptyList()
        return db?.chatMessageDao()?.observeMessages(hex)
            ?.firstOrNull()
            ?.map { toChatMessage(it) }
            ?: emptyList()
    }

    override suspend fun getMostRecent(): ChatMessage? {
        val hex = activeChatId?.let { mapper.chatIdHex(it) } ?: return null
        return getLatest(hex)
    }

    override suspend fun query(whereClause: String): List<ChatMessage> = emptyList()

    override suspend fun upsert(value: List<ChatMessage>) {
        val chatId = activeChatId ?: return
        upsert(chatId, value)
    }

    override suspend fun clear() {
        db?.chatMessageDao()?.deleteAll()
        // A gap describes stored rows; with none left it would only hide the next page's history.
        db?.chatHistoryGapDao()?.deleteAll()
    }

    // endregion

    fun observeForChat(chatId: ChatId): PagingSource<Int, ChatMessageEntity> {
        return db?.chatMessageDao()?.observeMessagesPaged(mapper.chatIdHex(chatId))
            ?: emptyPagingSource()
    }

    fun observeMessages(chatId: ChatId): Flow<List<ChatMessage>> =
        db?.chatMessageDao()?.observeMessages(mapper.chatIdHex(chatId))?.map { entities ->
            entities.map { toChatMessage(it) }
        } ?: emptyFlow()

    /** The newest [limit] confirmed messages [selfId] sent in [chatId], newest first. */
    suspend fun getRecentSentBy(chatId: ChatId, selfId: ID, limit: Int): List<ChatMessage> =
        db?.chatMessageDao()
            ?.getRecentSentBy(mapper.chatIdHex(chatId), selfId.hexEncodedString(), limit)
            .orEmpty()
            .map { toChatMessage(it) }

    /**
     * The row of [clientMessageId], whatever its status. A confirmed or echoed send keeps its
     * client id, so this returns it as `SENT`; null once the row was dropped.
     */
    suspend fun getPending(
        chatId: ChatId,
        clientMessageId: ClientMessageId,
        store: AccountStore? = null,
    ): ChatMessage? {
        // A send's row is read to learn whether it was sent; an answer held for it says so.
        store?.let { applyHeldSettlements(it) }
        return store.orOpen {
            it.chatMessageDao().getByClientId(mapper.chatIdHex(chatId), mapper.clientMessageIdHex(clientMessageId))
        }?.let { toChatMessage(it) }
    }

    suspend fun getLatest(chatIdHex: String): ChatMessage? =
        db?.chatMessageDao()?.getLatest(chatIdHex)?.let { toChatMessage(it) }

    /**
     * The newest [limit] messages Search can read, across every chat, each with its chat id hex.
     * Newest first. See [ChatMessageDao.getSearchable].
     */
    suspend fun getSearchable(limit: Int): List<Pair<String, ChatMessage>> =
        db?.chatMessageDao()?.getSearchable(limit)
            ?.map { it.chatIdHex to toChatMessage(it) }
            .orEmpty()

    /**
     * [getSearchable] over [chatIds] only, with no cap: every message Search can read in them.
     * Throws when the database isn't open, so a caller can't mistake that for "no messages".
     *
     * The rows are decoded on [Dispatchers.Default], whatever thread calls this: with no cap, a long
     * history's decode would otherwise hold a caller on the main thread. Each row checks for
     * cancellation first, so a search that ends stops decoding.
     */
    suspend fun getSearchableIn(chatIds: List<ChatId>): List<Pair<String, ChatMessage>> {
        val dao = checkNotNull(db) { "database is not open" }.chatMessageDao()
        if (chatIds.isEmpty()) return emptyList()
        val rows = dao.getSearchableIn(chatIds.map { it.bytes.toList().hexEncodedString() })
        return withContext(Dispatchers.Default) {
            rows.map {
                ensureActive()
                it.chatIdHex to toChatMessage(it)
            }
        }
    }

    /** The newest message that isn't a tombstone — what the conversation list previews. */
    suspend fun getLatestVisible(chatIdHex: String): ChatMessage? =
        db?.chatMessageDao()?.getLatestVisible(chatIdHex)?.let { toChatMessage(it) }

    /**
     * The newest message the unread check may read for [selfId]: [getLatestVisible] less the share
     * payments someone else received.
     */
    suspend fun getLatestCountable(chatIdHex: String, selfId: ID): ChatMessage? =
        db?.chatMessageDao()?.getLatestCountable(chatIdHex, selfId.base58)?.let { toChatMessage(it) }

    /** Ids of the share payments past [afterId], up to [throughId], that [selfId] did not receive. */
    suspend fun getUncountedShareIds(chatIdHex: String, selfId: ID, afterId: Long, throughId: Long): List<Long> =
        db?.chatMessageDao()?.getUncountedShareIds(chatIdHex, selfId.base58, afterId, throughId)
            ?.map { it.messageId }
            .orEmpty()

    /** [getLatestVisible] for every chat, keyed by chat id hex; chats with none are absent. */
    suspend fun getLatestVisibleByChat(): Map<String, ChatMessage> =
        db?.chatMessageDao()?.getLatestVisibleForAllChats()
            ?.associate { it.chatIdHex to toChatMessage(it) }
            .orEmpty()

    /**
     * [getLatestVisibleByChat] as a stream: emits when some chat's newest visible message changes,
     * not on every message write.
     */
    fun observeLatestVisibleByChat(): Flow<Map<String, ChatMessage>> =
        db?.chatMessageDao()?.observeLatestVisibleForAllChats()
            ?.distinctUntilChanged()
            ?.map { rows -> rows.associate { it.chatIdHex to toChatMessage(it) } }
            ?: emptyFlow()

    /**
     * The server's unread stamp on one stored message, or null when that message isn't stored —
     * the running count of unread-eligible messages, so two stamps subtract to the count between.
     */
    suspend fun getUnreadSeq(chatIdHex: String, messageId: Long): Long? =
        db?.chatMessageDao()?.getUnreadSeq(chatIdHex, messageId)

    /** [getUnreadSeq] for many (chat id hex, message id) keys; keys with no stamp are absent. */
    suspend fun getUnreadSeqs(keys: Collection<Pair<String, Long>>): Map<Pair<String, Long>, Long> =
        db?.chatMessageDao()?.getUnreadSeqs(keys).orEmpty()

    suspend fun hasMessages(chatId: ChatId): Boolean =
        db?.chatMessageDao()?.getLatest(mapper.chatIdHex(chatId)) != null

    /** The highest stored server message id in [chatId]; see [ChatMessageDao.getNewestMessageId]. */
    suspend fun getLatestMessageId(chatId: ChatId): Long? =
        db?.chatMessageDao()?.getNewestMessageId(mapper.chatIdHex(chatId))

    /** The ids of the newest [limit] stored server messages in [chatId], newest first. */
    suspend fun getNewestMessageIds(chatId: ChatId, limit: Int): List<Long> =
        db?.chatMessageDao()?.getNewestMessageIds(mapper.chatIdHex(chatId), limit).orEmpty()

    /** The locally-stored copy of a single message, or `null` if this device has never seen it. */
    suspend fun getMessage(chatId: ChatId, messageId: Long): ChatMessage? =
        db?.chatMessageDao()?.getMessage(mapper.chatIdHex(chatId), messageId)?.let { toChatMessage(it) }

    /** The lowest message id stored for [chatId], or `null` when none is. */
    suspend fun oldestMessageId(chatId: ChatId): Long? =
        db?.chatMessageDao()?.getOldestMessageId(mapper.chatIdHex(chatId))

    /** The lowest server message id stored for [chatId], pending sends skipped, or `null` when none is. */
    suspend fun oldestServerMessageId(chatId: ChatId): Long? =
        db?.chatMessageDao()?.getOldestServerMessageId(mapper.chatIdHex(chatId))

    // region history gap

    /** The hole recorded under [chatId]'s newest page, or `null` when its stored history is unbroken. */
    suspend fun historyGap(chatId: ChatId, store: AccountStore? = null): ChatHistoryGapEntity? =
        store.orOpen { it.chatHistoryGapDao().get(mapper.chatIdHex(chatId)) }

    /**
     * The stored rows below [pageOldest] that decide where a newest page's hole starts: the newest
     * one [heldCursor] vouches for and the newest of any kind. Those two are all the lower bound
     * reads, so the rest of the transcript stays on disk.
     */
    suspend fun storedRowsBelow(
        chatId: ChatId,
        pageOldest: Long,
        heldCursor: Long,
        store: AccountStore? = null,
    ): List<StoredMessageRow> {
        val hex = mapper.chatIdHex(chatId)
        return store.orOpen { database ->
            val dao = database.chatMessageDao()
            listOfNotNull(
                dao.getNewestVouchedBelow(hex, pageOldest, heldCursor),
                dao.getNewestBelow(hex, pageOldest),
            ).distinct()
        }.orEmpty()
    }

    /**
     * Records the hole `after + 1 until before` under a newest page. A hole already open keeps its
     * lower bound and takes the new upper bound, and the stored rows between its old upper bound and
     * [before] are dropped: they now sit inside one hole, which is all a chat tracks. Joins a
     * transaction the caller already holds.
     */
    suspend fun openHistoryGap(chatId: ChatId, after: Long, before: Long, store: AccountStore? = null) {
        val hex = mapper.chatIdHex(chatId)
        store.orOpen { database ->
            database.inTransaction {
                val gaps = database.chatHistoryGapDao()
                val open = gaps.get(hex)
                if (open != null) database.chatMessageDao().deleteIdRange(hex, open.beforeId, before)
                gaps.upsert(ChatHistoryGapEntity(hex, afterId = open?.afterId ?: after, beforeId = before))
            }
        }
    }

    /** Closes [chatId]'s hole, for a newest page that reaches the stored rows under it. */
    suspend fun closeHistoryGap(chatId: ChatId, store: AccountStore? = null) {
        store.orOpen { it.chatHistoryGapDao().delete(mapper.chatIdHex(chatId)) }
    }

    /**
     * Stores an older page fetched below [requestedBefore] and moves [chatId]'s hole with it, in one
     * transaction so the read floor never shows the page's rows under a stale bound.
     *
     * Only a fetch made below the hole's current upper bound moves it; one made before a newer page
     * moved the hole up stores its rows and leaves the hole alone. A page reaching the rows under the
     * hole closes it. A page with nothing below the hole closes it too and drops the rows under it: the
     * server holds no message below [requestedBefore], so the stored ones there are no longer vouched
     * for.
     */
    suspend fun storeOlderPage(chatId: ChatId, requestedBefore: Long?, messages: List<ChatMessage>) {
        val database = db ?: return
        val hex = mapper.chatIdHex(chatId)
        val prepared = prepare(mapOf(chatId to messages))
        database.inTransaction {
            writePrepared(prepared)
            val gaps = database.chatHistoryGapDao()
            val gap = gaps.get(hex)?.takeIf { it.beforeId == requestedBefore } ?: return@inTransaction
            // Only ids below the hole count: a page with none there is an empty answer.
            val pageOldest = messages.filter { it.messageId in 1 until gap.beforeId }.minOfOrNull { it.messageId }
            when {
                pageOldest == null -> {
                    database.chatMessageDao().deleteIdRange(hex, fromId = 1, untilId = gap.beforeId)
                    gaps.delete(hex)
                }
                pageOldest <= gap.afterId + 1 -> gaps.delete(hex)
                else -> gaps.upsert(gap.copy(beforeId = pageOldest))
            }
        }
        afterWrite(prepared)
    }

    // endregion

    /** How far back [messageId] sits from the newest message in [chatId], or `null` if unknown. */
    suspend fun distanceFromNewest(chatId: ChatId, messageId: Long): Int? {
        val dao = db?.chatMessageDao() ?: return null
        val hex = mapper.chatIdHex(chatId)
        val stored = dao.getMessage(hex, messageId) ?: return null
        return dao.countNewerThan(hex, stored.timestampEpochMs)
    }

    /** Stored, non-deleted messages in [chatId] past [afterId] that someone other than [selfId] sent. */
    suspend fun countInboundAfter(chatId: ChatId, selfId: ID, afterId: Long): Int =
        db?.chatMessageDao()?.countInboundAfter(
            chatIdHex = mapper.chatIdHex(chatId),
            selfIdHex = mapper.userIdHex(selfId),
            selfReceiver = selfId.base58,
            afterId = afterId,
        ) ?: 0

    /** Returns once the per-user database exists; reads that must not mistake "not open yet" for "empty" call this first. */
    suspend fun awaitDatabase() {
        FlipcashDatabase.observeInstance().filterNotNull().first()
    }

    /** The newest stored, non-deleted message in [chatId] that someone other than [selfId] sent, or `null`. */
    suspend fun newestInboundId(chatId: ChatId, selfId: ID): Long? =
        db?.chatMessageDao()?.newestInboundId(
            chatIdHex = mapper.chatIdHex(chatId),
            selfIdHex = mapper.userIdHex(selfId),
            selfReceiver = selfId.base58,
        )

    /**
     * [countInboundAfter] as a stream, so arrivals and pointer moves both update it. Resolved through
     * [FlipcashDatabase.observeInstance]: a subscriber that starts before the
     * per-user DB exists counts 0 until it does, rather than completing empty for good.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeInboundCountAfter(chatId: ChatId, selfId: ID, afterId: Long): Flow<Int> =
        FlipcashDatabase.observeInstance().flatMapLatest { database ->
            database?.chatMessageDao()?.observeInboundCountAfter(
                chatIdHex = mapper.chatIdHex(chatId),
                selfIdHex = mapper.userIdHex(selfId),
                selfReceiver = selfId.base58,
                afterId = afterId,
            ) ?: flowOf(0)
        }.distinctUntilChanged()

    /**
     * Which of the sends in [chatIdByClientIdHex] [selfId] has on a sent row. A send whose request
     * failed can still have reached the server; its echo, on a later resync say, sends the row, and
     * it shows here.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSentClientIds(selfId: ID, chatIdByClientIdHex: Map<String, ChatId>): Flow<Set<String>> {
        if (chatIdByClientIdHex.isEmpty()) return flowOf(emptySet())
        val chatIdHexes = chatIdByClientIdHex.values.map(mapper::chatIdHex).distinct()
        return FlipcashDatabase.observeInstance().flatMapLatest { database ->
            database?.chatMessageDao()
                ?.observeSentClientIds(chatIdHexes, mapper.userIdHex(selfId), chatIdByClientIdHex.keys.toList())
                ?.map { it.toSet() }
                ?: flowOf(emptySet())
        }.distinctUntilChanged()
    }

    /** The first stored message in [chatId] past [afterId] that [selfId] did not send, or `null`. */
    suspend fun firstNotSentByAfter(chatId: ChatId, selfId: ID, afterId: Long): Long? =
        db?.chatMessageDao()?.firstNotSentByAfter(
            chatIdHex = mapper.chatIdHex(chatId),
            selfIdHex = mapper.userIdHex(selfId),
            selfReceiver = selfId.base58,
            afterId = afterId,
        )

    /** Whether any message in [chatId] at or below [id] is stored, deleted or not. */
    suspend fun hasAtOrBelow(chatId: ChatId, id: Long): Boolean =
        db?.chatMessageDao()?.hasAtOrBelow(mapper.chatIdHex(chatId), id) ?: false

    /** Every stored message in [chatId] past [afterId], deleted or not. */
    suspend fun countAfter(chatId: ChatId, afterId: Long): Int =
        db?.chatMessageDao()?.countAfter(mapper.chatIdHex(chatId), afterId) ?: 0

    suspend fun getInboundMessagesInRange(
        chatId: ChatId,
        selfId: ID,
        afterId: Long,
        throughId: Long,
    ): List<ChatMessage> =
        db?.chatMessageDao()?.getInboundMessagesInRange(
            chatIdHex = mapper.chatIdHex(chatId),
            selfIdHex = mapper.userIdHex(selfId),
            afterId = afterId,
            throughId = throughId,
        )?.map { toChatMessage(it) }.orEmpty()

    /**
     * Stores [messages] and returns the ids of those that had no row before this write: what a
     * caller means by "not stored earlier". The read and the write share one transaction, so a
     * concurrent writer cannot land between them and take a message's first-write credit.
     *
     * With a [store], the messages are stored in that account's database or not at all; see
     * [openAccountStore].
     */
    suspend fun upsert(chatId: ChatId, messages: List<ChatMessage>, store: AccountStore? = null): Set<Long> {
        val hex = mapper.chatIdHex(chatId)
        val opened = openEncrypted(chatId, hex, messages, store)
        val inserted = writeReportingInserts(hex, opened, store)
        // A write that got a key is the next chance to open what an earlier one couldn't.
        if (opened.none { it.encryption == MessageEncryption.KeyPending }) {
            reopenKeyPending(chatId, store)
        }
        return inserted
    }

    /** Every stored message in [chatId] stamped at or after [sinceEpochMs], oldest first. */
    suspend fun getSince(chatId: ChatId, sinceEpochMs: Long): List<ChatMessage> =
        db?.chatMessageDao()?.getSince(mapper.chatIdHex(chatId), sinceEpochMs)
            ?.map { toChatMessage(it) }
            .orEmpty()

    private suspend fun writeReportingInserts(
        hex: String,
        messages: List<ChatMessage>,
        store: AccountStore?,
    ): Set<Long> {
        if (messages.isEmpty()) return emptySet()
        return store.orOpen { database ->
            val dao = database.chatMessageDao()
            database.inTransaction {
                val ids = messages.map { it.messageId }.distinct()
                val existing = HashSet<Long>()
                for (chunk in ids.chunked(EXISTING_IDS_CHUNK)) existing += dao.existingIds(hex, chunk)
                write(hex, messages, dao)
                ids.filterTo(HashSet()) { it !in existing }
            }
        }.orEmpty()
    }

    /**
     * Opens the messages in [chatId] stored [MessageEncryption.KeyPending]: those whose key fetch
     * failed, or that arrived before the other member of the DM was stored. Cheap when there are
     * none. Called on each write to the chat, when the chat is opened, and on a push for it.
     */
    suspend fun reopenKeyPending(chatId: ChatId, store: AccountStore? = null) {
        val hex = mapper.chatIdHex(chatId)
        store.orOpen { database ->
            val dao = database.chatMessageDao()
            if (!dao.hasKeyPending(hex)) return@orOpen
            val selfId = userManager.accountId
            val peerId = peerOf(database, hex, selfId)
            val reopened = dao.getKeyPending(hex).map { entity ->
                opener.reopen(chatId, selfId, peerId, mapper.toMessage(entity))
            }
            if (reopened.all { it.encryption == MessageEncryption.KeyPending }) return@orOpen
            dao.upsert(reopened.map { mapper.toEntity(hex, it) })
        }
    }

    /** [reopenKeyPending] for every chat that has a message waiting. */
    suspend fun reopenAllKeyPending() {
        val dao = db?.chatMessageDao() ?: return
        for (hex in dao.chatsWithKeyPending()) reopenKeyPending(mapper.chatIdFromHex(hex))
    }

    /**
     * The id of the oldest end-to-end encrypted message in [chatId] the transcript shows, opened
     * or not; the Encrypted marker sits above it.
     */
    fun observeOldestEncryptedMessageId(chatId: ChatId): Flow<Long?> =
        db?.chatMessageDao()?.observeOldestEncrypted(mapper.chatIdHex(chatId)) ?: flowOf(null)

    private suspend fun openEncrypted(
        chatId: ChatId,
        hex: String,
        messages: List<ChatMessage>,
        store: AccountStore? = null,
    ): List<ChatMessage> {
        if (messages.none { it.encryption == null && it.content.singleOrNull() is MessageContent.Encrypted }) {
            return messages
        }
        return store.orOpen { database ->
            val dao = database.chatMessageDao()
            val selfId = userManager.accountId
            opener.open(
                chatId = chatId,
                selfId = selfId,
                peerId = peerOf(database, hex, selfId),
                messages = messages,
                stored = { messageId -> dao.getMessage(hex, messageId)?.let(mapper::toMessage) },
            )
        } ?: messages
    }

    /** The DM member who isn't the viewer, when the chat's members are stored in [database]. */
    private suspend fun peerOf(database: FlipcashDatabase, chatIdHex: String, selfId: ID?): ID? {
        val selfHex = selfId?.hexEncodedString() ?: return null
        return database.chatMemberDao().getMembersForChat(chatIdHex)
            .map { it.member.userIdHex }
            .singleOrNull { it != selfHex }
            ?.let(mapper::userIdFromHex)
    }

    /** Writes through [dao], the database its caller's transaction is on. */
    private suspend fun write(hex: String, messages: List<ChatMessage>, dao: ChatMessageDao) {
        val entities = messages.map { mapper.toEntity(hex, it) }
        val selfHex = userManager.accountId?.hexEncodedString()
        if (selfHex != null && entities.any { it.senderIdHex == selfHex }) {
            // Carries pending ids onto their server copies, see ChatMessageDao.upsertRescuingPending.
            val echoedClientIds = messages
                .filter { it.senderId?.hexEncodedString() == selfHex }
                .mapNotNull { message -> message.clientMessageId?.let { message.messageId to mapper.clientMessageIdHex(it) } }
                .toMap()
            dao.upsertRescuingPending(hex, selfHex, entities, echoedClientIds) { echoOnlyOf(userManager.accountId) }
        } else {
            dao.upsert(entities)
        }
    }

    /**
     * [upsert] for several chats in one transaction. Room invalidates `chat_messages` as a whole,
     * so a feed sync writing each chat's preview separately re-pages the open transcript once per
     * chat in the feed.
     */
    suspend fun upsertAll(messagesByChat: Map<ChatId, List<ChatMessage>>) {
        if (db == null || messagesByChat.isEmpty()) return
        val prepared = prepare(messagesByChat)
        writePrepared(prepared)
        afterWrite(prepared)
    }

    /**
     * The network half of [upsertAll]: opens what can be opened. Split out so a caller can run it
     * before it takes a transaction, since opening can fetch a key.
     */
    suspend fun prepare(
        messagesByChat: Map<ChatId, List<ChatMessage>>,
        store: AccountStore? = null,
    ): PreparedMessages =
        PreparedMessages(
            messagesByChat.mapValues { (chatId, messages) ->
                openEncrypted(chatId, mapper.chatIdHex(chatId), messages, store)
            },
        )

    /** The write half of [upsertAll]. Joins a transaction the caller already holds. */
    suspend fun writePrepared(prepared: PreparedMessages, store: AccountStore? = null) {
        if (prepared.byChat.isEmpty()) return
        store.orOpen { database ->
            val dao = database.chatMessageDao()
            database.inTransaction {
                for ((chatId, messages) in prepared.byChat) write(mapper.chatIdHex(chatId), messages, dao)
            }
        }
    }

    /** Runs once the transaction that carried [prepared] has committed. */
    suspend fun afterWrite(prepared: PreparedMessages, store: AccountStore? = null) {
        for ((chatId, messages) in prepared.byChat) {
            if (messages.none { it.encryption == MessageEncryption.KeyPending }) reopenKeyPending(chatId, store)
        }
    }

    /**
     * [account]'s database, for a send that has to keep writing to it while it waits on the server,
     * or null when [account] is not the one signed in. The pending-row calls that take a store write
     * there and nowhere else, whoever is signed in by then.
     *
     * The id is read on both sides of the database. Signing out clears the id and signing in opens
     * the next database before it sets the next id, so a database read while the id was [account]'s
     * both times is that account's.
     */
    fun storeOf(account: ID): AccountStore? {
        if (userManager.accountId != account) return null
        val open = db
        return if (userManager.accountId == account) AccountStore(open, account) else null
    }

    suspend fun insertPending(
        chatId: ChatId,
        content: List<MessageContent>,
        senderId: ID,
    ): PendingMessage = insertPending(chatId, content, senderId, ClientMessageId(RandomId.toByteArray()), ordinal = 0)

    /**
     * Until [pairByContentAgain], a server copy settles [clientMessageId]'s row only by echoing the
     * id, so another of the sender's messages with the same content cannot pass for it.
     */
    fun pairByEchoOnly(owner: ID, clientMessageId: ClientMessageId) {
        pairedByEchoOnly.update { it + (owner to mapper.clientMessageIdHex(clientMessageId)) }
    }

    fun pairByContentAgain(owner: ID, clientMessageId: ClientMessageId) {
        pairedByEchoOnly.update { it - (owner to mapper.clientMessageIdHex(clientMessageId)) }
    }

    /**
     * [insertPending] under a client id the caller already made, at [ordinal] among rows sent together.
     *
     * A send bound to [store] writes there alone. Otherwise keep the [database] captured by
     * the media transaction, even when it was null. Never fall back to a later account.
     *
     * [oneShot] is for a send its caller posts once and offers no retry for. Its row is written
     * [MessageStatus.SENDING_ONCE], which nothing fails: [failPending] leaves it as it is, and
     * [failInterruptedSends] deletes it where it would fail any other row.
     */
    suspend fun insertPending(
        chatId: ChatId,
        content: List<MessageContent>,
        senderId: ID,
        clientMessageId: ClientMessageId,
        ordinal: Int,
        database: OpenDatabase? = OpenDatabase.current(),
        store: AccountStore? = null,
        oneShot: Boolean = false,
    ): PendingMessage {
        val tapped = mapper.toPendingEntity(
            chatIdHex = mapper.chatIdHex(chatId),
            content = content,
            senderId = senderId,
            clientMessageId = clientMessageId,
            ordinal = ordinal,
        ).let { if (oneShot) it.copy(status = MessageStatus.SENDING_ONCE) else it }
        // An answer held for an earlier try of this send lands before its row is written again.
        store?.let { applyHeldSettlements(it) }
        // Placed below the sender's latest row, see ChatMessageDao.insertPending.
        val entity = if (store != null) {
            store.use { it.chatMessageDao().insertPending(tapped) }
        } else {
            database?.database?.chatMessageDao()?.insertPending(tapped)
        } ?: tapped
        return PendingMessage(
            message = mapper.toMessage(entity).copy(isFromSelf = true),
            clientMessageId = clientMessageId,
        )
    }

    /**
     * [replaceContent] is for a photo, whose optimistic row holds the local file: the confirmed row
     * takes [serverMessage]'s content instead of keeping what was written locally.
     *
     * [followingClientIdHexes] are the rows of the same send still to post, in order; they move to
     * just after this row so the send keeps its order (see `ChatMessageDao.confirmPendingMessage`).
     */
    suspend fun confirmPending(
        chatId: ChatId,
        clientMessageId: ClientMessageId,
        serverMessage: ChatMessage,
        replaceContent: Boolean = false,
        followingClientIdHexes: List<String> = emptyList(),
        store: AccountStore? = null,
    ) {
        val hex = mapper.chatIdHex(chatId)
        val clientIdHex = mapper.clientMessageIdHex(clientMessageId)
        val entity = mapper.toEntity(hex, serverMessage)
        settlePending(store, clientIdHex) {
            it.chatMessageDao().confirmPendingMessage(hex, clientIdHex, entity, replaceContent, followingClientIdHexes)
        }
    }

    /** Offers a retry for the row. A one-shot row is left as it is, see [insertPending]. */
    suspend fun failPending(chatId: ChatId, clientMessageId: ClientMessageId, store: AccountStore? = null) {
        val hex = mapper.chatIdHex(chatId)
        val clientIdHex = mapper.clientMessageIdHex(clientMessageId)
        settlePending(store, clientIdHex) {
            it.chatMessageDao().updatePendingStatus(hex, clientIdHex, MessageStatus.FAILED)
        }
    }

    /** Removes the row of a send that will not be retried from the transcript, unless it was sent. */
    suspend fun discardPending(chatId: ChatId, clientMessageId: ClientMessageId, store: AccountStore? = null) {
        val hex = mapper.chatIdHex(chatId)
        val clientIdHex = mapper.clientMessageIdHex(clientMessageId)
        settlePending(store, clientIdHex) { it.chatMessageDao().deletePending(hex, clientIdHex) }
    }

    /** Settles a send the server refused. Unlike [failPending], the row offers no retry. */
    suspend fun denyPending(chatId: ChatId, clientMessageId: ClientMessageId, store: AccountStore? = null) {
        val hex = mapper.chatIdHex(chatId)
        val clientIdHex = mapper.clientMessageIdHex(clientMessageId)
        settlePending(store, clientIdHex) {
            it.chatMessageDao().updatePendingStatus(hex, clientIdHex, MessageStatus.DENIED)
        }
    }

    /**
     * Writes what a send's answer does to its pending row.
     *
     * Without a [store] that is the database open now. With one it is that account's database and
     * no other. When another account has signed in since, or is signing in and has closed that
     * database without having opened its own yet, the write cannot land, but the row is still on
     * disk in flight, and the sweep at the account's next login would settle it without the
     * server's answer. So the write is kept instead: applied now if the account is signed in
     * again under a database opened since, and otherwise at its next [failInterruptedSends], ahead
     * of the sweep.
     *
     * Held in memory only. A process that dies holding one leaves the row to that sweep, like any
     * send killed mid-flight: failed if it offers a retry, deleted if it is a one-shot.
     */
    private suspend fun settlePending(
        store: AccountStore?,
        clientIdHex: String,
        write: suspend (FlipcashDatabase) -> Unit,
    ) {
        if (store == null) {
            db?.let { write(it) }
            return
        }
        if (store.wrote(write)) return
        // A store that never had a database has no row to settle.
        val owner = store.owner?.takeIf { store.replaced } ?: return
        settlements.withLock {
            val current = storeOf(owner)
            if (current != null) {
                // Earlier answers for this account first: a refusal is denied, then discarded.
                applyHeld(owner, current)
                if (heldSettlements.value.none { it.owner == owner } && current.wrote(write)) return
            }
            heldSettlements.update { it + HeldSettlement(owner, clientIdHex, write) }
        }
    }

    /** Whether [write] ran against this store's database. */
    private suspend fun AccountStore.wrote(write: suspend (FlipcashDatabase) -> Unit): Boolean =
        use { write(it); true } == true

    /** Applies the answers held for [store]'s account, if it is the one signed in. */
    private suspend fun applyHeldSettlements(store: AccountStore) {
        val owner = store.owner ?: return
        if (heldSettlements.value.none { it.owner == owner }) return
        settlements.withLock { applyHeld(owner, store) }
    }

    /**
     * Applies [owner]'s held settlements to [store] in the order they were held. Once [store] has
     * been replaced, the rest stay held. Called under [settlements].
     */
    private suspend fun applyHeld(owner: ID, store: AccountStore) {
        for (held in heldSettlements.value.filter { it.owner == owner }) {
            val settled = try {
                store.wrote(held.write)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: Exception) {
                // The account's own database refused the write. Kept, it would be refused again
                // at every login and stop the sweep behind it, so it is given up: its row is no
                // longer spared, and the sweep fails it like any other interrupted send.
                trace(
                    tag = "ChatMessageDataSource",
                    message = "A held settlement was refused by its account's database",
                    type = TraceType.Error,
                    error = refused,
                )
                true
            }
            if (!settled) return
            heldSettlements.update { all -> all.filter { it !== held } }
        }
    }

    /**
     * Fails the sends a previous process left in flight. See [ChatMessageDao.failInterruptedSends].
     *
     * Answers held for the signed-in account are applied first, so a send the server took or
     * refused while another account was signed in ends as the server left it. A one-shot send
     * whose request is still out is spared: its own coroutine settles it. Any other one-shot row
     * was left by a process that is gone and is deleted, not failed: nothing retries it, and the
     * server's copy returns with the next sync if the send was taken.
     */
    suspend fun failInterruptedSends() {
        settlements.withLock {
            // Another account's answers are not waiting on the rows of the one signed in.
            val account = userManager.accountId ?: return
            val store = storeOf(account) ?: return
            if (heldSettlements.value.any { it.owner == account }) applyHeld(account, store)
            val answering = echoOnlyOf(account) +
                heldSettlements.value.filter { it.owner == account }.map { it.clientIdHex }
            store.use { database ->
                val dao = database.chatMessageDao()
                if (answering.isEmpty()) {
                    dao.failInterruptedSends()
                    dao.deleteInterruptedOneShots()
                } else {
                    dao.failInterruptedSendsExcept(answering.toList())
                    dao.deleteInterruptedOneShotsExcept(answering.toList())
                }
            }
        }
    }

    /** Leaves one row per client id per chat. See [ChatMessageDao.clearDuplicateClientIds]. */
    suspend fun clearDuplicateClientIds() {
        db?.chatMessageDao()?.clearDuplicateClientIds()
    }

    suspend fun retryPending(chatId: ChatId, pendingClientIdHex: String): ClientMessageId {
        val clientMessageId = mapper.clientMessageIdFromHex(pendingClientIdHex)
        db?.chatMessageDao()?.updatePendingStatus(
            mapper.chatIdHex(chatId),
            pendingClientIdHex,
            MessageStatus.SENDING,
        )
        return clientMessageId
    }

    /**
     * Merges [summary] onto the message's stored `reactions_json`, per emoji keeping whichever
     * side has the higher `version` (see [ChatMessageDao.mergeReactionsJson]). A no-op if the
     * message isn't stored yet — a reaction event for a message this device hasn't seen is
     * dropped rather than written as a bare row.
     */
    suspend fun mergeReactions(chatId: ChatId, messageId: Long, summary: ReactionSummary) {
        val json = mapper.encodeReactions(summary) ?: return
        db?.chatMessageDao()?.mergeReactionsJson(mapper.chatIdHex(chatId), messageId, json)
    }

    /** [mergeReactions] for several messages of [chatId], written in one transaction. */
    suspend fun mergeReactions(chatId: ChatId, summaries: List<ReactionSummary>) {
        val jsonByMessageId = summaries.mapNotNull { summary ->
            mapper.encodeReactions(summary)?.let { summary.messageId to it }
        }.toMap()
        if (jsonByMessageId.isEmpty()) return
        db?.chatMessageDao()?.mergeReactionsJson(mapper.chatIdHex(chatId), jsonByMessageId)
    }

    fun toChatMessage(entity: ChatMessageEntity): ChatMessage {
        val message = mapper.toMessage(entity)
        val selfId = userManager.accountId
        return message.copy(isFromSelf = selfId != null && message.senderId == selfId)
    }

    private fun emptyPagingSource() = object : PagingSource<Int, ChatMessageEntity>() {
        override fun getRefreshKey(state: androidx.paging.PagingState<Int, ChatMessageEntity>): Int? = null
        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, ChatMessageEntity> =
            LoadResult.Error(Exception("Database not initialized"))
    }
}

/** Each chat's last message, keyed by chat — the previews a feed page carries for [ChatMessageDataSource.upsertAll]. */
fun List<ChatMetadata>.lastMessagesByChat(): Map<ChatId, List<ChatMessage>> =
    mapNotNull { chat -> chat.lastMessage?.let { chat.chatId to listOf(it) } }.toMap()
