@file:OptIn(ExperimentalPagingApi::class)

package com.flipcash.shared.chat.internal.delegates

import androidx.paging.ExperimentalPagingApi
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.filter
import androidx.paging.map
import com.flipcash.app.persistence.entities.ChatMetadataEntity
import com.flipcash.app.persistence.sources.ChatFeedWriter
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.mediator.ChatFeedRemoteMediator
import com.flipcash.app.persistence.sources.mediator.readFolder
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.models.GetMessageError
import com.flipcash.services.models.chat.ChatFolder
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessagePointer
import com.flipcash.services.models.chat.PointerType
import com.flipcash.shared.chat.ChatArchiveStore
import com.flipcash.shared.chat.ChatMarkedUnreadStore
import com.flipcash.shared.chat.ChatFeeds
import com.flipcash.shared.chat.ChatSummary
import com.flipcash.shared.chat.FeedOperations
import com.flipcash.shared.chat.FeedSyncState
import com.flipcash.shared.chat.ChatState
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.shared.chat.internal.UnreadBasis
import com.flipcash.shared.chat.internal.isRenderable
import com.flipcash.shared.chat.internal.isShareForSomeoneElse
import com.flipcash.shared.chat.internal.readPointerNeedingStamp
import com.flipcash.shared.chat.internal.selfReadPointer
import com.flipcash.shared.chat.internal.unreadCount
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the chat feed: syncing conversation metadata from the server, observing
 * the local Room database, and projecting [ChatSummary] items with unread counts.
 *
 * **Cross-delegate communication:** After a feed sync, this delegate may discover
 * chats that need their message history loaded or their event sequence caught up.
 * Rather than calling other delegates directly, it emits [Event.LoadMessages] or
 * [Event.DeltaSyncNeeded] on [events], which [RealChatCoordinator] routes to the
 * appropriate delegate.
 *
 * Requires [initialize] with a [CoroutineScope] before any work can be launched.
 *
 * @see com.flipcash.shared.chat.internal.RealChatCoordinator
 */
@Singleton
class FeedSyncDelegate @Inject constructor(
    private val chatController: ChatController,
    private val metadataDataSource: ChatMetadataDataSource,
    private val messageDataSource: ChatMessageDataSource,
    private val memberDataSource: ChatMemberDataSource,
    private val stateHolder: ChatStateHolder,
    private val userManager: UserManager,
    private val messagingController: ChatMessagingController,
    private val archiveStore: ChatArchiveStore = ChatArchiveStore.None,
    private val markedUnreadStore: ChatMarkedUnreadStore = ChatMarkedUnreadStore.None,
    private val feedWriter: ChatFeedWriter =
        ChatFeedWriter(metadataDataSource, memberDataSource, messageDataSource),
) : FeedOperations {
    companion object {
        private const val TAG = "FeedSyncDelegate"

        // The feed's rows are cheap and the merge in the mediator costs a round trip per source
        // per page, so this is larger than it would be for a transcript.
        private const val FEED_PAGE_SIZE = 20

        // The read-stamp lookups a reconcile folds in. Bounded in number and in time: the list is
        // already on screen from the cache, so a slow lookup costs one dot staying a dot for a
        // while longer, never a held-up list.
        private const val READ_STAMP_CONCURRENCY = 4
        private val READ_STAMP_WAIT = 1500.milliseconds
    }

    sealed interface Event {
        data class LoadMessages(val chatId: ChatId) : Event
        /**
         * The chat's applied cursor is behind the feed's [head]. The consumer reads that cursor from
         * `chat_metadata` itself: a feed sync never writes it (see `ChatMetadataDao.upsert`), so
         * the row still holds what the client has actually applied. [head] is what the catch-up
         * has to reach, so a sync already in flight that reaches it is enough.
         */
        data class DeltaSyncNeeded(val chatId: ChatId, val head: Long) : Event

        /**
         * The client's own READ pointer is ahead of the copy the feed just returned for each chat
         * in [pointers], so the server never took those advances. The consumer re-reports each
         * chat's message id. Sent at most once per sync, before that sync's catch-up events.
         */
        data class ReadPointersUnreported(val pointers: Map<ChatId, Long>) : Event

        /**
         * Emitted last by every successful sync, after any catch-up above it.
         *
         * [events] is a FIFO channel routed by a single sequential collector in
         * [RealChatCoordinator][com.flipcash.shared.chat.internal.RealChatCoordinator], so by the
         * time this is handled every catch-up item ahead of it has finished its suspend call and
         * committed its writes. It marks the end of the backfill, which
         * [FeedSyncState][com.flipcash.shared.chat.FeedSyncState] cannot: that flips to `Synced`
         * before the catch-up is even scheduled.
         */
        data object CatchUpComplete : Event
    }

    private val _events = Channel<Event>(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    private var scope: CoroutineScope? = null
    private val readStampsInFlight = ConcurrentHashMap.newKeySet<Pair<ChatId, Long>>()
    private val readStampsNotFound = ConcurrentHashMap.newKeySet<Pair<ChatId, Long>>()
    private var syncJob: Job? = null
    private var feedObserverJob: Job? = null

    // Stamps a reconcile fetched, parked until the feed rebuild that follows its write picks them
    // up. Applying them to state straight away would repaint the rows' counts a beat before the
    // rows themselves, as two emissions.
    private val stagedStamps = ConcurrentHashMap<Pair<ChatId, Long>, Long>()

    private fun FeedSyncState.isSettled() = this == FeedSyncState.Synced || this == FeedSyncState.Error

    // What the reconcile could not stage in time is fetched now, one lookup per stamp.
    private fun fetchLeftoverReadStamps() {
        stateHolder.current.feed?.let(::fetchMissingReadStamps)
    }

    // region FeedOperations

    override fun feed(vararg chatTypes: ChatType): Flow<List<ChatSummary>> {
        val requested = chatTypes.toSet()
        // Distinct: state also moves for reasons the list does not show (sync status, typing,
        // overlays), and an equal list repaints nothing but still re-runs every collector.
        return stateHolder.state
            .mapNotNull { state -> summaries(state, requested, archived = false) }
            .distinctUntilChanged()
    }

    override fun currentFeed(vararg chatTypes: ChatType): List<ChatSummary>? =
        summaries(stateHolder.state.value, chatTypes.toSet(), archived = false)

    override fun archivedFeed(vararg chatTypes: ChatType): Flow<List<ChatSummary>> {
        val requested = chatTypes.toSet()
        return stateHolder.state
            .mapNotNull { state -> summaries(state, requested, archived = true) }
            .distinctUntilChanged()
    }

    override fun currentArchivedFeed(vararg chatTypes: ChatType): List<ChatSummary>? =
        summaries(stateHolder.state.value, chatTypes.toSet(), archived = true)

    override fun feedWithArchived(vararg chatTypes: ChatType): Flow<ChatFeeds> {
        val requested = chatTypes.toSet()
        return stateHolder.state
            .mapNotNull { state -> feeds(state, requested) }
            .distinctUntilChanged()
    }

    override fun currentFeedWithArchived(vararg chatTypes: ChatType): ChatFeeds? =
        feeds(stateHolder.state.value, chatTypes.toSet())

    private fun feeds(state: ChatState, requested: Set<ChatType>): ChatFeeds? {
        val main = summaries(state, requested, archived = false) ?: return null
        val archived = summaries(state, requested, archived = true) ?: return null
        return ChatFeeds(main = main, archived = archived)
    }

    private fun summaries(state: ChatState, requested: Set<ChatType>, archived: Boolean): List<ChatSummary>? {
        // Nothing until the list is known: the chat list shows its empty state for an emitted empty
        // list, so it must not see one that only means "not read yet". Chats on disk are known as
        // soon as they are read. An empty database is not, because on a fresh sign-in it is empty
        // only until the first sync writes the account's chats, so it waits for that sync to answer.
        val feed = state.feed?.takeIf { feed ->
            feed.isNotEmpty() ||
                state.feedSyncState == FeedSyncState.Synced ||
                state.feedSyncState == FeedSyncState.Error
        } ?: return null
        val selfId = userManager.accountId
        val selfPhone = userManager.profile?.verifiedPhoneNumber
        return feed
            .filter { it.type in requested }
            // The one place archive is applied. An archived chat leaves the list, every chip and the
            // tab badge together: they all read `feed`, so none can disagree about what is archived.
            .filter { (it.chatId in state.archived) == archived }
            .filter { isRenderable(it, selfId, selfPhone) }
            .map { metadata ->
                val count = unreadCount(metadata, selfId, state.unreadBases[metadata.chatId]) { id -> state.readStampAt(metadata.chatId, id) }
                ChatSummary(metadata = metadata, unreadCount = count, markedUnread = metadata.chatId in state.markedUnread)
            }
    }

    override fun observeUnreadConversations(vararg chatTypes: ChatType): Flow<Int> {
        return feed(*chatTypes).map { summaries -> summaries.count { it.isUnread } }
    }

    override fun feedPaged(vararg chatTypes: ChatType): Flow<PagingData<ChatSummary>> {
        val types = chatTypes.toList()
        return Pager(
            config = PagingConfig(pageSize = FEED_PAGE_SIZE),
            remoteMediator = ChatFeedRemoteMediator(
                chatTypes = types,
                controller = chatController,
                metadataDataSource = metadataDataSource,
                memberDataSource = memberDataSource,
                messageDataSource = messageDataSource,
            ),
        ) {
            metadataDataSource.observeFeedPaged(types)
        }.flow.map { page ->
            val selfId = userManager.accountId
            val selfPhone = userManager.profile?.verifiedPhoneNumber
            page
                .map { entity -> toSummary(entity, selfId) }
                // After the map, not before: the rules read a ChatMetadata, and PagingData carries
                // entities until this point.
                .filter { isRenderable(it.metadata, selfId, selfPhone) }
        }
    }

    /**
     * Rebuilds one row into a [ChatSummary], the same way [buildFeedFromDb] rebuilds the whole
     * list — the members and the newest visible message are separate reads because the row holds
     * neither.
     */
    private suspend fun toSummary(entity: ChatMetadataEntity, selfId: ID?): ChatSummary {
        val members = memberDataSource.getMembersForChat(entity.chatIdHex)
        val lastMessage = entity.lastMessageId?.let { messageDataSource.getLatestVisible(entity.chatIdHex) }
        val metadata = metadataDataSource.toMetadata(entity, members, lastMessage)
        val basis = unreadBasis(metadata, entity.chatIdHex, selfId)
        // Only a pointer without a stamp of its own needs the one on the message it names.
        val readPointer = readPointerNeedingStamp(metadata, selfId, basis)
        val readStamp = readPointer?.let {
            messageDataSource.getUnreadSeq(entity.chatIdHex, it)
                ?: stateHolder.state.value.fetchedReadStamps[metadata.chatId to it]
        }
        val count = unreadCount(metadata, selfId, basis) { id -> readStamp.takeIf { id == readPointer } }
        return ChatSummary(metadata = metadata, unreadCount = count)
    }

    override fun refreshFeed() {
        syncFeed()
    }

    override suspend fun setChatHidden(chatId: ChatId, hidden: Boolean) {
        // Persist the hidden flag; observeFeedFromDb re-emits off the Room change, so the feed
        // (filtered by isHidden) updates live without a server round-trip.
        metadataDataSource.setHidden(chatId, hidden = hidden)
    }

    // endregion

    // region Internal

    internal fun initialize(scope: CoroutineScope) {
        this.scope = scope
    }

    internal fun observeFeedFromDb() {
        val scope = scope ?: return
        feedObserverJob?.cancel()
        feedObserverJob = combine(
            metadataDataSource.observeAll(),
            memberDataSource.observeAll(),
            // A preview comes from `chat_messages`, which the two above do not touch. Without this
            // a row whose newest message changed without its metadata row changing (an edit, a
            // delete, a preview written a beat after the row) kept its old preview until some
            // unrelated write. Distinct, so only a change to some chat's newest visible message
            // rebuilds, not every message write. The build reads its previews from here rather
            // than querying them again. The initial null keeps a slow first read from holding the
            // list up; a build that sees it reads the previews itself.
            messageDataSource.observeLatestVisibleByChat()
                .map<Map<String, ChatMessage>, Map<String, ChatMessage>?> { it }
                .onStart { emit(null) }
                .distinctUntilChanged(),
            archiveStore.observeArchived(),
            markedUnreadStore.observeMarked(),
        ) { metadataEntities, membersByChat, latestVisible, archived, marked ->
            Triple(buildFeedFromDb(metadataEntities, membersByChat, latestVisible), archived, marked)
        }.onEach { (built, archived, marked) ->
            val (feed, readStamps, unreadBases) = built
            val staged = drainStagedStamps()
            stateHolder.update {
                it.copy(
                    feed = feed,
                    readStamps = readStamps,
                    unreadBases = unreadBases,
                    fetchedReadStamps = if (staged.isEmpty()) it.fetchedReadStamps else it.fetchedReadStamps + staged,
                    archived = archived,
                    markedUnread = marked,
                )
            }
            // Until the first sync settles, the reconcile looks the stamps up itself, bounded and
            // folded into its write; doing it here as well would be the unbounded pop-in it avoids.
            if (stateHolder.current.feedSyncState.isSettled()) fetchMissingReadStamps(feed)
        }.launchIn(scope)
    }

    private fun drainStagedStamps(): Map<Pair<ChatId, Long>, Long> {
        if (stagedStamps.isEmpty()) return emptyMap()
        val drained = HashMap(stagedStamps)
        drained.keys.forEach { stagedStamps.remove(it) }
        return drained
    }

    /**
     * Standalone sync of the DM half. The coordinator syncs the DM and group halves together
     * through [fetchFeed] / [writeFeed] so the list is written once; this is the single-delegate
     * path. A sync already in flight is shared, not cancelled and restarted.
     */
    internal fun syncFeed() {
        val scope = scope ?: return
        if (syncJob?.isActive == true) return
        syncJob = scope.launch { performFeedSync() }
    }

    internal fun cancelJobs() {
        syncJob?.cancel()
        feedObserverJob?.cancel()
        feedObserverJob = null
        readStampsInFlight.clear()
        readStampsNotFound.clear()
        stagedStamps.clear()
    }

    /**
     * Fetches the unread stamp on the message each unread chat's READ pointer names, where the
     * device doesn't store that message, so the row can show an exact count rather than a dot.
     *
     * One request per key at a time. A NOT_FOUND key isn't asked for again this session and keeps
     * the dot; any other failure leaves the key unresolved, so the next feed build retries it.
     */
    private fun fetchMissingReadStamps(feed: List<ChatMetadata>) {
        val scope = scope ?: return
        val state = stateHolder.state.value
        val selfId = userManager.accountId
        val selfPhone = userManager.profile?.verifiedPhoneNumber
        for (metadata in feed) {
            if (!isRenderable(metadata, selfId, selfPhone)) continue
            // A read chat, or one counted without a lookup, needs no stamp. A chat that shows a dot
            // because its newest message doesn't count needs none either: its count is known.
            val readPointer = readPointerNeedingStamp(metadata, selfId, state.unreadBases[metadata.chatId]) ?: continue
            val key = metadata.chatId to readPointer
            if (state.readStampAt(metadata.chatId, readPointer) != null) continue
            if (key in readStampsNotFound) continue
            if (!readStampsInFlight.add(key)) continue

            scope.launch {
                lookUpReadStamp(key)?.let { stamp ->
                    stateHolder.update { it.copy(fetchedReadStamps = it.fetchedReadStamps + (key to stamp)) }
                }
                readStampsInFlight.remove(key)
            }
        }
    }

    private suspend fun lookUpReadStamp(key: Pair<ChatId, Long>): Long? {
        val (chatId, readPointer) = key
        return messagingController.getMessage(chatId, readPointer)
            .onFailure { cause ->
                if (cause is GetMessageError.NotFound) readStampsNotFound.add(key)
                val expected = cause is GetMessageError.NotFound || cause is GetMessageError.Denied
                trace(
                    tag = TAG,
                    message = "Fetching the read pointer's message $readPointer failed",
                    error = cause,
                    // Error routes through ErrorUtils, which drops transport failures.
                    type = if (expected) TraceType.Log else TraceType.Error,
                )
            }
            .getOrNull()
            ?.unreadSeq
    }

    /**
     * The reconcile's share of [fetchMissingReadStamps]: looks up, concurrently but bounded, the
     * stamps the incoming [chats] will need, and parks them in [stagedStamps] so the rebuild the
     * write triggers shows exact counts on its first paint. The write waits up to
     * [READ_STAMP_WAIT] for them, and only when some chat needs one.
     *
     * A count is `lastMessage.unreadSeq - stamp(readPointer)`. A READ pointer normally carries
     * that stamp itself (`Pointer.unread_seq`), so the count needs nothing. One that last moved
     * before the server recorded it doesn't, and then the stamp lives on the message the pointer
     * names, which the device holds only if it ever loaded that far back. The event sequence
     * counts every event (edits, reactions), not unread messages, so it cannot stand in.
     */
    private suspend fun stageReadStamps(chats: List<ChatMetadata>) {
        val selfId = userManager.accountId ?: return
        val selfPhone = userManager.profile?.verifiedPhoneNumber
        val state = stateHolder.current
        val renderable = chats.filter { isRenderable(it, selfId, selfPhone) }
        val written = memberDataSource.selfReadPointersAfterWrite(
            selfId,
            renderable.filter { chat -> chat.members.any { it.userId == selfId } }
                .associate { it.chatId to selfReadPointer(it, selfId) },
        )
        val counted = renderable.map { it.withSelfReadPointer(selfId, written[it.chatId]) }
        val wanted = counted.mapNotNull { chat ->
            val chatIdHex = metadataDataSource.chatIdHex(chat.chatId)
            // Read, or counted without a lookup: nothing to fetch.
            val readPointer = readPointerNeedingStamp(chat, selfId, unreadBasis(chat, chatIdHex, selfId))
                ?: return@mapNotNull null
            val key = chat.chatId to readPointer
            when {
                state.readStampAt(chat.chatId, readPointer) != null -> null
                key in readStampsNotFound -> null
                messageDataSource.getUnreadSeq(chatIdHex, readPointer) != null -> null
                else -> key
            }
        }.distinct()

        val started = TimeSource.Monotonic.markNow()
        if (wanted.isNotEmpty()) {
            val gate = Semaphore(READ_STAMP_CONCURRENCY)
            withTimeoutOrNull(READ_STAMP_WAIT) {
                coroutineScope {
                    wanted.map { key ->
                        async {
                            gate.withPermit { lookUpReadStamp(key)?.let { stagedStamps[key] = it } }
                        }
                    }.awaitAll()
                }
            }
        }
        val readPointers = counted.mapNotNull { selfReadPointer(it, selfId) }
        if (readPointers.isEmpty()) return
        val serverCopies = renderable.mapNotNull { selfReadPointer(it, selfId) }
        trace(
            tag = TAG,
            message = "${readPointers.count { it.unreadSeq != null }} of ${readPointers.size} READ pointers " +
                "carry their unread_seq (${serverCopies.count { it.unreadSeq != null }} of " +
                "${serverCopies.size} server copies); held the feed write " +
                "${started.elapsedNow().inWholeMilliseconds} ms for ${wanted.size} lookups",
            type = TraceType.Log,
        )
    }

    /**
     * This chat with [pointer], the READ pointer the write will leave on the signed-in user's row,
     * in place of the server's copy. The two differ when the row's own pointer is further ahead or
     * at the same message: the copy replaces it only when further ahead, and at the same message
     * only fills a stamp the row lacks. The lookups are planned for the row the list will count
     * from, stamp or no stamp.
     */
    private fun ChatMetadata.withSelfReadPointer(selfId: ID, pointer: MessagePointer?): ChatMetadata {
        val self = members.firstOrNull { it.userId == selfId } ?: return this
        if (pointer == null || pointer == selfReadPointer(this, selfId)) return this
        val pointers = self.pointers.filterNot { it.type == PointerType.READ } + pointer
        return copy(members = members.map { if (it === self) it.copy(pointers = pointers) else it })
    }

    /**
     * The stored READ pointer for [chat] when it is ahead of the one the feed just returned, or
     * null when the server already has it.
     *
     * A read is written locally the moment the message is on screen and reported to the server
     * afterwards, and nothing retries a report that fails. The local pointer survives — the member
     * row keeps whichever value is further ahead — so the two copies can disagree indefinitely,
     * leaving every other device and the pushes this one receives treating the chat as unread. A
     * feed payload is the server's own copy, so the sync is where they can be compared.
     */
    private suspend fun unreportedRead(chat: ChatMetadata, selfId: ID): Long? {
        val server = chat.members
            .firstOrNull { it.userId == selfId }
            ?.pointers
            ?.firstOrNull { it.type == PointerType.READ }
            ?.value
            ?: 0L

        // Read after the merge above, so this is max(local, server): ahead of `server` only when
        // a local advance never reached it.
        val local = memberDataSource.getSelfReadPointer(chat.chatId, selfId)
        return local.takeIf { it > server }
    }

    private suspend fun buildFeedFromDb(
        metadataEntities: List<ChatMetadataEntity>,
        membersByChat: Map<String, List<ChatMember>>,
        observedLatestVisible: Map<String, ChatMessage>?,
    ): Triple<List<ChatMetadata>, Map<Pair<ChatId, Long>, Long>, Map<ChatId, UnreadBasis>> {
        // `is_member` is a column rather than a field on ChatMetadata: a chat you have left is
        // still a chat you can be shown (Plan C's gate reads the same row), so the flag is dropped
        // here, at the edge of the list, rather than carried through the domain model.
        val latestVisible = observedLatestVisible ?: messageDataSource.getLatestVisibleByChat()
        val selfId = userManager.accountId
        val rows = metadataEntities.filter { it.isMember }
        val feed = rows.map { entity ->
            // Deliberately the newest *visible* message, not the newest row: deleting the newest
            // message drops the feed back to the one before it, so the preview reads that message
            // instead of "Message deleted" and its unread splat clears with it (the fallback sits
            // at or below the read pointer whenever the deleted message was the only unread one).
            val lastMessage = entity.lastMessageId?.let { latestVisible[entity.chatIdHex] }
            metadataDataSource.toMetadata(entity, membersByChat[entity.chatIdHex] ?: emptyList(), lastMessage)
        }
        // Only the stamp a row can ask for: the one on the message a READ pointer without a stamp
        // of its own names. Read for every row at once; one query per chat was most of a rebuild.
        val pointers = feed.zip(rows).mapNotNull { (metadata, entity) ->
            selfReadPointer(metadata, selfId)
                ?.takeIf { it.unreadSeq == null }
                ?.let { Triple(metadata.chatId, entity.chatIdHex, it.value) }
        }
        val stamps = messageDataSource.getUnreadSeqs(pointers.map { (_, hex, pointer) -> hex to pointer })
        val readStamps = pointers.mapNotNull { (chatId, hex, pointer) ->
            stamps[hex to pointer]?.let { (chatId to pointer) to it }
        }.toMap()
        val unreadBases = feed.zip(rows).mapNotNull { (metadata, entity) ->
            unreadBasis(metadata, entity.chatIdHex, selfId)?.let { metadata.chatId to it }
        }.toMap()
        return Triple(feed, readStamps, unreadBases)
    }

    /**
     * The [UnreadBasis] for [metadata], or null when the preview is what the unread check reads:
     * nearly every chat. Asked only of a chat that looks unread, so a read chat costs no query.
     */
    private suspend fun unreadBasis(metadata: ChatMetadata, chatIdHex: String, selfId: ID?): UnreadBasis? {
        selfId ?: return null
        val preview = metadata.lastMessage ?: return null
        val readPointer = selfReadPointer(metadata, selfId)?.value ?: 0L
        if (preview.messageId <= readPointer) return null
        val latest = if (preview.isShareForSomeoneElse(selfId)) {
            messageDataSource.getLatestCountable(chatIdHex, selfId)
        } else {
            preview
        }
        val uncounted = latest?.takeIf { it.messageId > readPointer }
            ?.let { messageDataSource.getUncountedShareIds(chatIdHex, selfId, readPointer, it.messageId).size }
            ?: 0
        if (latest === preview && uncounted == 0) return null
        return UnreadBasis(latest, uncounted)
    }

    /**
     * Fetches the CONTACT_DM and TIP_DM feeds and returns their merged chats. The contact feed is
     * required (its failure fails the whole sync, preserving prior behaviour); a TIP_DM failure is
     * tolerated so tips never break the main DM list. Each chat carries its own [ChatType].
     */
    internal suspend fun fetchCombinedFeed(
        folder: ChatFolder = ChatFolder.INBOX,
    ): Result<List<ChatMetadata>> = coroutineScope {
        // Fetch both feeds concurrently — total time is the slower of the two, not their sum.
        val contactDeferred = async { chatController.getDmChatFeed(ChatType.CONTACT_DM, folder = folder) }
        val tipDeferred = async { chatController.getDmChatFeed(ChatType.TIP_DM, folder = folder) }

        // Contact feed is required (its failure fails the whole sync); a TIP_DM failure is tolerated.
        val contact = contactDeferred.await().getOrElse { return@coroutineScope Result.failure(it) }
        val tip = tipDeferred.await().getOrNull()
        Result.success(contact.chats + (tip?.chats ?: emptyList()))
    }

    /**
     * Every archived DM, each feed read to the last page. Nothing is written. The contact feed is
     * required and a tip feed failure is tolerated, as in [fetchCombinedFeed].
     */
    internal suspend fun fetchArchivedFeed(): Result<List<ChatMetadata>> = coroutineScope {
        val contact = async { chatController.readFolder(ChatType.CONTACT_DM, ChatFolder.ARCHIVED) }
        val tip = async { chatController.readFolder(ChatType.TIP_DM, ChatFolder.ARCHIVED) }
        val contactChats = contact.await()
            ?: return@coroutineScope Result.failure(IllegalStateException("Archived DM feed read failed"))
        Result.success(contactChats + tip.await().orEmpty())
    }

    /** Standalone DM sync: fetch, write, then the post-write steps. See [syncFeed]. */
    internal suspend fun performFeedSync() {
        val headGeneration = stateHolder.heads.currentGeneration
        fetchFeed()
            .onSuccess { chats ->
                writeFeed(chats)
                onFeedCommitted(chats, headGeneration)
            }
            .onFailure { onFeedFailed(it) }
    }

    /** The network half of a DM sync. Nothing is written. */
    internal suspend fun fetchFeed(): Result<List<ChatMetadata>> {
        stateHolder.update { it.copy(feedSyncState = FeedSyncState.Syncing) }
        return fetchCombinedFeed()
    }

    /**
     * Writes [chats] — whatever mix of DM and group chats the caller has in hand — in one
     * transaction, so the list rebuilds once. Read stamps go first: they do not block the list, and ride in with the rebuild.
     */
    internal suspend fun writeFeed(chats: List<ChatMetadata>) {
        if (chats.isEmpty()) return
        stageReadStamps(chats)
        feedWriter.write(chats)
    }

    /** What follows a successful write of [chats]: the synced state and the catch-up work. */
    /**
     * @param headGeneration the held heads' generation read before the feed was fetched, so a
     *   feed read that a resync or a backgrounding outlived holds no heads.
     */
    internal suspend fun onFeedCommitted(chats: List<ChatMetadata>, headGeneration: Long) {
        // Before the catch-up below, so an open racing it sees each chat's head.
        for (chat in chats) stateHolder.heads.record(chat.chatId, chat.latestEventSequence, headGeneration)
        stateHolder.update { it.copy(feedSyncState = FeedSyncState.Synced) }
        fetchLeftoverReadStamps()
        trace(tag = TAG, message = "Feed synced: ${chats.size} chats", type = TraceType.Process)

        val selfId = userManager.accountId
        val ordered = catchUpOrder(chats)

        // One event for the whole sync, so the re-reports go out as one batched call.
        if (selfId != null) {
            val unreported = buildMap {
                for (chat in ordered) unreportedRead(chat, selfId)?.let { put(chat.chatId, it) }
            }
            if (unreported.isNotEmpty()) _events.send(Event.ReadPointersUnreported(unreported))
        }

        for (chat in ordered) {
            // The applied cursor, not the presence of messages, is what says whether a
            // transcript was ever pulled: the write above persists each chat's last-message
            // preview, so "has messages" is true for nearly every chat in a feed the client
            // has otherwise never fetched. Only a message load or an applied delta seats a
            // cursor.
            val cursor = metadataDataSource.getLatestEventSequence(chat.chatId)
            when {
                // Never fetched: take the newest page. Resuming a delta from 0 would instead
                // re-pull the entire history as a "gap".
                cursor <= 0L -> _events.send(Event.LoadMessages(chat.chatId))
                // Fetched, but the server has moved on: stream the missed window.
                chat.latestEventSequence > cursor ->
                    _events.send(Event.DeltaSyncNeeded(chat.chatId, chat.latestEventSequence))
            }
        }

        _events.send(Event.CatchUpComplete)
    }

    internal fun onFeedFailed(error: Throwable) {
        stateHolder.update { state ->
            state.copy(
                feedSyncState = FeedSyncState.Error,
            )
        }
        fetchLeftoverReadStamps()
        trace(tag = TAG, message = "Feed sync failed: ${error.message}", type = TraceType.Error)
    }

    /**
     * Catch-up runs one chat at a time, so the order is the order the user sees things fill in:
     * the chat on screen first, then the list from the top down.
     */
    internal fun catchUpOrder(chats: List<ChatMetadata>): List<ChatMetadata> {
        val active = stateHolder.current.activeChat
        return chats.sortedWith(
            compareByDescending<ChatMetadata> { it.chatId == active }
                .thenByDescending { it.lastActivity },
        )
    }

    // endregion
}

/** The unread stamp on [messageId] in [chatId]: the stored one, else one fetched this session. */
private fun ChatState.readStampAt(chatId: ChatId, messageId: Long): Long? =
    readStamps[chatId to messageId] ?: fetchedReadStamps[chatId to messageId]
