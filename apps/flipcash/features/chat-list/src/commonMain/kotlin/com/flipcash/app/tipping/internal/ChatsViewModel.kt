package com.flipcash.app.tipping.internal

import kotlinx.coroutines.flow.MutableStateFlow
import com.getcode.opencode.exchange.Exchange
import androidx.lifecycle.viewModelScope
import com.flipcash.app.core.data.Loadable
import com.flipcash.app.tipping.internal.search.GroupListSearchModel
import com.flipcash.app.tipping.internal.search.searchResults
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_inviteLinkPreview
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.isMutedAt
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatArchiveStore
import com.flipcash.shared.chat.LobbyRequests
import com.flipcash.shared.chat.HostLobbies
import com.flipcash.services.models.chat.LobbyMember
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatFeeds
import com.flipcash.shared.chat.ChatListEntry
import com.flipcash.shared.chat.ChatListProjection
import com.flipcash.shared.chat.chatListFeeds
import com.flipcash.shared.chat.hostedPrivateGroups
import com.flipcash.shared.chat.currentChatListFeeds
import com.flipcash.shared.chat.projectChatList
import com.flipcash.shared.chat.toggledSelection
import com.flipcash.analytics.ChatReadSource
import com.flipcash.shared.chat.ui.ConversationReference
import com.getcode.opencode.model.financial.Token
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.BaseViewModel
import kotlinx.coroutines.flow.combine
import com.flipcash.shared.chat.PaymentRequests
import com.flipcash.services.models.paymentrequest.PaymentRequest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject

/**
 * Backs the "Chats" tab: the user's tip DMs and groups. Android injects it through
 * `HiltChatsViewModel`; desktop builds it from its own graph.
 */
open class ChatsViewModel @Inject constructor(
    private val exchange: Exchange,
    private val chatCoordinator: ChatCoordinator,
    userManager: UserManager,
    tokenCoordinator: TokenCoordinator,
    private val resources: ResourceHelper,
    dispatchers: DispatcherProvider,
    private val archiveStore: ChatArchiveStore,
    private val lobbyRequests: LobbyRequests,
    private val hostLobbies: HostLobbies,
    private val paymentRequests: PaymentRequests,
    private val rowActions: ChatRowActions,
    /** The inline search over the list. Ends with select mode, and when the list empties. */
    val search: GroupListSearchModel,
) : BaseViewModel<ChatsViewModel.State, ChatsViewModel.Event>(
    initialState = State(),
    updateStateForEvent = updateStateForEvent,
) {

    data class State(
        // The main list (not archived, not hidden), in the projection's order. Loading until the feed
        // emits, so the empty state doesn't flash on top of a list that's about to arrive.
        val chats: Loadable<List<ConversationReference>> = Loadable.Loading(),
        // What the Archived row shows, from the pure projection.
        val projection: ChatListProjection = ChatListProjection.Empty,
        // Select mode: the chats picked so far, or null outside it. Empty right after Select Chats.
        val selection: Set<ChatId>? = null,
        // What the search looks through: the main list and the archived chats, newest first.
        val searchable: List<ConversationReference> = emptyList(),
    ) {

        val isSelecting: Boolean get() = selection != null

        /** The selected rows still in the main list, in list order. */
        val selectedChats: List<ConversationReference>
            get() {
                val ids = selection ?: return emptyList()
                return chats.dataOrNull.orEmpty().filter { it.chatId in ids }
            }

        val selectionActions: ChatSelectionActions get() = ChatSelectionActions.of(selectedChats)

        /** Read All has something to do: a main-list chat with unread messages, or marked. */
        val canReadAll: Boolean get() = chats.dataOrNull.orEmpty().any { it.isUnread }

        /** The Archived row: only when something is archived. */
        val showsArchivedRow: Boolean get() = projection.archivedRowVisible

        /** Nothing in the main list and nothing archived: the full-screen prompt. */
        val hasNoChatsAtAll: Boolean
            get() = chats.dataOrNull.orEmpty().isEmpty() && !projection.archivedRowVisible

        /** The main-list rows, in order. */
        val visibleChats: List<ConversationReference> get() = chats.dataOrNull.orEmpty()
    }

    /**
     * The inline search as the screen draws it: whether it is open and, once something is typed,
     * what it found. Recomputed off the main thread as the query, the stored messages or the list
     * change.
     */
    val searchUi: StateFlow<ChatSearch> = combine(stateFlow, search.state) { chats, found ->
        ChatSearch(
            isSearching = found.isSearching,
            results = searchResults(found, chats.searchable, userManager.accountId),
        )
    }
        .flowOn(dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, ChatSearch.Off)

    sealed interface Event {
        data class ChatsUpdated(
            val chats: Loadable<List<ConversationReference>>,
            val projection: ChatListProjection,
            /** The main list and the archived chats, newest first: what the search looks through. */
            val searchable: List<ConversationReference> = chats.dataOrNull.orEmpty(),
        ) : Event

        data class SelectionStarted(val chatId: ChatId?) : Event

        data class SelectionToggled(val chatId: ChatId) : Event

        data object SelectionEnded : Event
    }

    /**
     * Starts the chat's newest-reactions read at the row tap. The chat screen's own read waits
     * for its transcript (about 0.9 s after a cold tap), so reactions added while the app was away
     * popped in after the first frame. Not awaited: the open never waits on it.
     *
     * One read per chat at a time, given up after [OPEN_READ_TIMEOUT]: offline, the call waits
     * for a connection, and this scope outlives the chat screen that the screen's own read dies
     * with. A read that misses the first frame is no use; the screen's read covers it.
     */
    fun prepareOpen(chatId: ChatId) {
        if (openReads[chatId]?.isActive == true) return
        openReads[chatId] = viewModelScope.launch {
            withTimeoutOrNull(OPEN_READ_TIMEOUT) { chatCoordinator.refreshNewestReactions(chatId) }
        }
    }

    private val openReads = mutableMapOf<ChatId, Job>()

    fun archive(chatId: ChatId) {
        viewModelScope.launch { archiveStore.archive(chatId) }
    }

    fun unarchive(chatId: ChatId) {
        viewModelScope.launch { archiveStore.unarchive(chatId) }
    }

    /** The leading swipe: Mark as Read or Mark as Unread, whichever the row offers. */
    fun toggleRead(chatId: ChatId) {
        viewModelScope.launch { rowActions.toggleRead(chatId, ChatReadSource.SWIPE) }
    }

    /** A long press (with that chat) or Select Chats (with none). */
    fun startSelection(chatId: ChatId? = null) {
        search.end()
        dispatchEvent(Event.SelectionStarted(chatId))
    }

    /** Opens the search field. */
    fun startSearch() {
        if (!stateFlow.value.isSelecting) search.start()
    }

    /** The search field took focus: reads the messages of the main-list and archived chats. */
    fun searchFocused() {
        search.focused(
            listed = stateFlow.value.searchable.map { it.chatId },
            inviteLinkLabel = resources.getString(Res.string.label_inviteLinkPreview),
        )
    }

    /** The field's text. Ignored once the search is over, so text typed as Cancel closes is dropped. */
    fun updateSearchQuery(query: String) {
        if (search.state.value.isSearching) search.updateQuery(query)
    }

    fun endSearch() = search.end()

    fun toggleSelection(chatId: ChatId) = dispatchEvent(Event.SelectionToggled(chatId))

    fun endSelection() = dispatchEvent(Event.SelectionEnded)

    /** Select mode's read toggle. Leaves select mode. */
    fun readSelection() = actOnSelection { ids -> viewModelScope.launch { rowActions.toggleRead(ids) } }

    /** Select mode's Unmute, offered when every selected chat is muted. Leaves select mode. */
    fun unmuteSelection() = actOnSelection { ids -> viewModelScope.launch { rowActions.unmute(ids) } }

    /**
     * Select mode's Mute: the selection and its chat types for the one mute sheet, or null with
     * nothing selected. Leaves select mode; the sheet applies the duration.
     */
    fun muteSelection(): Pair<List<ChatId>, List<ChatType>>? {
        var target: Pair<List<ChatId>, List<ChatType>>? = null
        actOnSelection { ids -> target = rowActions.chatTypes(ids) }
        return target
    }

    /** Select mode's Archive: archives the selection and returns it, for the toast's Undo. */
    fun archiveSelection(): List<ChatId> {
        var archived = emptyList<ChatId>()
        actOnSelection { ids ->
            archived = ids
            viewModelScope.launch { rowActions.archive(ids) }
        }
        return archived
    }

    fun unarchive(chatIds: List<ChatId>) {
        viewModelScope.launch { rowActions.unarchive(chatIds) }
    }

    /**
     * Read All, once confirmed. The screen asks first (it moves the READ pointer, which everyone in
     * those chats sees), so Cancel leaves everything as it was.
     */
    fun readAll() {
        viewModelScope.launch { rowActions.readAll() }
    }

    private inline fun actOnSelection(action: (List<ChatId>) -> Unit) {
        val ids = stateFlow.value.selectedChats.map { it.chatId }
        if (ids.isNotEmpty()) action(ids)
        endSelection()
    }

    // Collections preview by what each member pays under the Group Money flag, which only the
    // screen can read; until it says so they preview as untitled requests, as before the flag.
    private val collections = MutableStateFlow(false)

    fun showCollections(on: Boolean) {
        collections.value = on
    }

    init {
        search.bind(viewModelScope, dispatchers.Default)
        // A chat that joins the list or the archive while the search is open has no messages read yet.
        stateFlow
            .map { state -> state.searchable.map { it.chatId } }
            .distinctUntilChanged()
            .onEach(search::listedChanged)
            .launchIn(viewModelScope)

        // No push says a join request was answered; an admitted group only shows up once the feed
        // is synced, which refresh() does when GetChat says a request has left its lobby.
        viewModelScope.launch { lobbyRequests.refresh() }

        val selfId = { userManager.accountId }

        fun content(
            feeds: ChatFeeds,
            tokens: List<Token>,
            // Null on the first-frame draw if the table has not been read yet: asking then would
            // re-fetch every sender already on disk.
            senderProfiles: Map<String, UserProfile>?,
            requests: Map<ID, PaymentRequest>,
            lobbies: Map<ChatId, List<LobbyMember>>,
            collections: Boolean,
        ): Event.ChatsUpdated {
            val fetchRequest: (ID, ChatId) -> Unit = { id, chat -> viewModelScope.launch { paymentRequests.fetchIfAbsent(id, chat) } }
            val mainRows = mapConversations(feeds.main, tokens, senderProfiles, selfId(), resources, chatCoordinator, exchange, requests, fetchRequest, lobbies, collections)
            val archivedRows = mapConversations(feeds.archived, tokens, senderProfiles, selfId(), resources, chatCoordinator, exchange, requests, fetchRequest, lobbies, collections)

            // The projection sees every chat so the Archived row and the badge number
            // come from the one function the fixture tests. Hidden chats never reach the feeds, so
            // `hidden` is always false here.
            fun entry(row: ConversationReference, isArchived: Boolean) = ChatListEntry(
                id = row.chatId.toString(),
                isGroup = row.isGroup,
                lastActivityMs = row.lastActivity?.toEpochMilliseconds() ?: 0L,
                archived = isArchived,
                muted = row.viewerState.isMutedAt(),
                hidden = false,
                // A marked chat with nothing counted is unread by an unknown count, which the
                // projection already counts as unread: one chat in the badge.
                unread = if (row.markedUnread && row.unreadCount == 0) null else row.unreadCount,
                pendingRequests = row.joinRequests.size,
                newestRequestMs = row.joinRequests.maxOfOrNull { it.enteredAt.toEpochMilliseconds() } ?: 0L,
            )
            val entries = mainRows.map { entry(it, isArchived = false) } + archivedRows.map { entry(it, isArchived = true) }
            val projection = projectChatList(entries)
            // The search covers archived chats too, merged into the list's newest-first order.
            val searchOrder = entries.sortedByDescending { it.sortTimeMs }.map { it.id }
            return Event.ChatsUpdated(
                chats = Loadable.Loaded(mainRows.inOrderOf(projection.main)),
                projection = projection,
                searchable = (mainRows + archivedRows).inOrderOf(searchOrder),
            )
        }

        // On a cold launch the feed is usually built before this screen is, so draw it on the first
        // frame rather than waiting for the collector below to get a turn on the main thread.
        chatCoordinator.currentChatListFeeds()?.let { feeds ->
            dispatchEvent(
                content(
                    feeds = feeds,
                    tokens = tokenCoordinator.cachedTokens(),
                    senderProfiles = chatCoordinator.currentSenderProfiles(),
                    requests = paymentRequests.state.value,
                    lobbies = hostLobbies.state.value,
                    collections = collections.value,
                )
            )
        }

        // One flow for both lists: two would let a new main list pair with a stale archived one,
        // and archiving the last main chat would flash the no-chats prompt before the Archived row.
        // A payment preview reads at the display currency's rate and the sent currency's, so a new
        // currency or any rate arriving redraws the rows; the preferred rate alone misses a late sent-currency rate.
        combine(
            chatCoordinator.chatListFeeds(),
            tokenCoordinator.tokens,
            chatCoordinator.observeSenderProfiles(),
            // Paired so the combine stays at five typed flows.
            combine(exchange.observePreferredRate(), exchange.observeRates(), ::Pair),
            combine(paymentRequests.state, hostLobbies.state, collections, ::Triple),
        ) { feeds, tokens, senderProfiles, _, (requests, lobbies, collections) ->
            content(feeds, tokens, senderProfiles, requests, lobbies, collections)
        }
            // Off the main thread: on a cold launch the first mapping lands while the main thread
            // is drawing the app's first screens, and waiting for it holds the Chats tab blank.
            .flowOn(dispatchers.Default)
            .onEach {
                dispatchEvent(it)
                // No chats left in the list or the archive: nothing is left to search.
                if (it.searchable.isEmpty()) search.end()
            }
            .launchIn(viewModelScope)

        // The viewer's hosted private groups, archived ones included; each one's lobby is fetched
        // once per chat-list load, since LobbyUpdate only reaches a running stream.
        val hostedGroups = chatCoordinator.chatListFeeds()
            .map { feeds -> hostedPrivateGroups(feeds.main + feeds.archived, selfId()) }
            .distinctUntilChanged()
        hostedGroups
            .onEach { groups -> groups.keys.forEach { chatId -> viewModelScope.launch { hostLobbies.load(chatId) } } }
            .launchIn(viewModelScope)

        // Each group's stored payment requests are read while it sits on the list, so opening it
        // draws its request cards on the first frame instead of holding the frame for the read.
        // Archived groups are left to their own screen. A chat already read returns at once. After
        // the stored read, titles whose key isn't on the device have it fetched. Reads and opens
        // each take a permit, so a long list doesn't start every read at once, and opens waiting
        // offline for a connection don't hold up the reads. A group is loaded once while it stays
        // on the list, so a change to the set doesn't queue its open again; one that leaves and
        // comes back, as on a rejoin, loads afresh.
        val reads = Semaphore(PRELOAD_READS)
        val opens = Semaphore(PRELOAD_OPENS)
        val preloaded = HashSet<ChatId>()
        chatCoordinator.chatListFeeds()
            .map { feeds -> feeds.main.filter { it.metadata.type == ChatType.GROUP }.mapTo(HashSet()) { it.metadata.chatId } }
            .distinctUntilChanged()
            .onEach { groups ->
                preloaded.retainAll(groups)
                groups.forEach { chatId ->
                    if (!preloaded.add(chatId)) return@forEach
                    viewModelScope.launch {
                        reads.withPermit { paymentRequests.hydrate(chatId) }
                        opens.withPermit { paymentRequests.openSealed(chatId) }
                    }
                }
            }
            .launchIn(viewModelScope)
    }

    companion object {
        /** How long a row tap's reaction read may take before it is given up. */
        internal val OPEN_READ_TIMEOUT = 3.seconds

        /** How many groups' stored requests the list reads at once. */
        internal const val PRELOAD_READS = 3

        /** How many groups' sealed titles the list opens at once; offline each one waits. */
        internal const val PRELOAD_OPENS = 2

        internal val updateStateForEvent: (Event) -> (State.() -> State) = { event ->
            when (event) {
                is Event.ChatsUpdated -> { state ->
                    state.copy(chats = event.chats, projection = event.projection, searchable = event.searchable)
                }
                is Event.SelectionStarted -> { state -> state.copy(selection = setOfNotNull(event.chatId)) }
                is Event.SelectionToggled -> { state ->
                    state.copy(selection = state.selection?.toggledSelection(event.chatId))
                }
                Event.SelectionEnded -> { state -> state.copy(selection = null) }
            }
        }
    }
}

/**
 * [this] rows in the order of [ids] (the projection's order). A row the projection doesn't list
 * keeps its place after the ones it does; there shouldn't be one.
 */
internal fun List<ConversationReference>.inOrderOf(ids: List<String>): List<ConversationReference> {
    val rank = ids.withIndex().associate { (index, id) -> id to index }
    return sortedBy { rank[it.chatId.toString()] ?: Int.MAX_VALUE }
}
