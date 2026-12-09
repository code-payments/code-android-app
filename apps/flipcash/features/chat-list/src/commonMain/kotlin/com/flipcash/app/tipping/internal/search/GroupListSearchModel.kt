package com.flipcash.app.tipping.internal.search

import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.getcode.opencode.model.core.ID
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What one read of the stored messages and members brings back. */
internal class GroupSearchData(
    /** Null when the messages could not be read: the members still match, but nothing settles. */
    val messages: List<StoredMessage>?,
    val members: Map<ChatId, List<ChatMember>>,
    /** A name known for [ID] from outside the chat's roster (a sender's profile), or null. */
    val knownName: (ID) -> String?,
)

/**
 * Where the search reads from. A read that can't get the members throws, and one that gets them but
 * not the messages says so with null [GroupSearchData.messages]: a failed read must never look like
 * an empty one.
 */
internal fun interface GroupSearchSource {
    suspend fun read(listed: List<ChatId>): GroupSearchData
}

/**
 * The state of one Groups-list search, as iOS's `GroupListSearchModel` holds it: the query, the
 * stored messages read when the field takes focus, and the hits for a query once its debounce has
 * run. [end] puts it all away; nothing else ends a search.
 */
class GroupListSearchModel internal constructor(
    private val source: GroupSearchSource,
) {

    @Inject
    internal constructor(source: PersistedGroupSearchSource) : this(source as GroupSearchSource)

    internal data class State(
        val isSearching: Boolean = false,
        val query: String = "",
        val data: GroupSearchData? = null,
        val hasLoaded: Boolean = false,
        val hits: List<MessageHit> = emptyList(),
        /** The normalised query [hits] were computed for, or null before any were. */
        val hitsQuery: String? = null,
        /** False while a listed chat's messages are not held: one joined and its read is pending or failed. */
        val coversListed: Boolean = true,
    ) {
        val normalizedQuery: String? get() = GroupListSearch.normalize(query)

        /** Messages are loaded for every listed chat and the hits are for exactly the query on screen. */
        val isSettled: Boolean
            get() = hasLoaded && coversListed && normalizedQuery != null && hitsQuery == normalizedQuery

        /**
         * The hits to draw: the current query's once they exist, otherwise the earlier ones that
         * still match, so a pending scan doesn't blank the list.
         */
        val visibleHits: List<MessageHit>
            get() {
                val query = normalizedQuery ?: return emptyList()
                return if (hitsQuery == query) hits else hits.filter { GroupListSearch.matches(it.text, query) }
            }
    }

    private val _state = MutableStateFlow(State())
    internal val state: StateFlow<State> = _state.asStateFlow()

    private var scope: CoroutineScope? = null
    private var worker: CoroutineDispatcher? = null
    private var loading: Job? = null
    private var scanning: Job? = null
    private var inviteLinkLabel: String = ""

    /** The chats whose messages are held: those the last read that got its messages asked for. */
    private var loaded: Set<ChatId> = emptySet()

    /** The chats the running read asks for, empty when none runs, null before the field first takes focus. */
    private var pending: Set<ChatId>? = null

    /** Counts reads, so one that finishes after a newer read started is dropped. */
    private var reads = 0

    /** Ties the model's work to [scope], with the reads and scans run on [dispatcher]. */
    fun bind(scope: CoroutineScope, dispatcher: CoroutineDispatcher) {
        this.scope = scope
        this.worker = dispatcher
    }

    /** The field is up. Everything else waits for [focused] or [updateQuery]. */
    fun start() = _state.update { it.copy(isSearching = true) }

    /** Search is over: cancels what is running and forgets the query, messages and hits. */
    fun end() {
        loading?.cancel()
        scanning?.cancel()
        loading = null
        scanning = null
        loaded = emptySet()
        pending = null
        reads++
        _state.value = State()
    }

    /**
     * The field took focus: reads the stored messages and members for [listed] chats, every time,
     * unless a read is already running. A first read that fails to get the messages keeps the members
     * it got, so people still match, and stays unsettled; a later one keeps the messages already held.
     * Either failure is logged and reported.
     */
    fun focused(listed: List<ChatId>, inviteLinkLabel: String) {
        if (scope == null || !_state.value.isSearching || loading?.isActive == true) return
        this.inviteLinkLabel = inviteLinkLabel
        pending = listed.toSet()
        read(listed)
    }

    /**
     * The main list now shows [listed]. A chat whose messages aren't held, and that no running read
     * asks for, starts a read of it with every chat held or pending, replacing any read still
     * running. A chat whose read failed is asked for again on the next change. Until its messages
     * land the search is unsettled, so it never says "No results" without them. Chats that left need
     * nothing: hits are matched to the listed chats when drawn.
     */
    fun listedChanged(listed: List<ChatId>) {
        val pending = pending ?: return
        if (!_state.value.isSearching) return
        val missing = listed.filterNot { it in loaded }
        _state.update { it.copy(coversListed = missing.isEmpty()) }
        if (pending.containsAll(missing)) return
        val all = loaded + pending + missing
        this.pending = all
        read(all.toList())
    }

    private fun read(listed: List<ChatId>) {
        val scope = scope ?: return
        loading?.cancel()
        val read = ++reads
        loading = scope.launch {
            val data = try {
                withContext(worker ?: Dispatchers.Default) { source.read(listed) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportSearchReadFailure(e)
                if (read == reads) pending = emptySet()
                return@launch
            }
            // A newer read or the end of the search replaced this one while it ran.
            if (read != reads) return@launch
            pending = emptySet()
            if (data.messages != null) loaded = listed.toSet()
            val covers = loaded.containsAll(listed)
            _state.update { state ->
                val held = state.data?.takeIf { state.hasLoaded }
                when {
                    !state.isSearching -> state
                    data.messages != null -> state.copy(data = data, hasLoaded = true, coversListed = true)
                    // The messages failed: keep the ones held, with the roster just read.
                    held != null -> state.copy(
                        data = GroupSearchData(held.messages, data.members, data.knownName),
                        coversListed = covers,
                    )
                    else -> state.copy(data = data)
                }
            }
            scan(delayMs = 0)
        }
    }

    fun updateQuery(query: String) {
        _state.update { it.copy(query = query) }
        scan(delayMs = QUERY_DEBOUNCE_MS)
    }

    private fun scan(delayMs: Long) {
        val scope = scope ?: return
        scanning?.cancel()
        val query = _state.value.normalizedQuery
        if (query == null) {
            _state.update { it.copy(hits = emptyList(), hitsQuery = null) }
            return
        }
        scanning = scope.launch {
            delay(delayMs)
            val messages = _state.value.data?.messages ?: return@launch
            val hits = withContext(worker ?: Dispatchers.Default) {
                GroupListSearch.hits(messages, query, inviteLinkLabel, checkpoint = { ensureActive() })
            }
            _state.update { if (it.normalizedQuery == query) it.copy(hits = hits, hitsQuery = query) else it }
        }
    }

    companion object {
        const val QUERY_DEBOUNCE_MS = 150L
    }
}

/** Logs and reports a read that failed. Nothing tells the user: the search just stays unsettled. */
internal fun reportSearchReadFailure(error: Throwable) =
    trace("Failed to load messages for group list search", tag = "GroupListSearch", error = error)
