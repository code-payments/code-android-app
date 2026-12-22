package com.flipcash.shared.chat

import com.flipcash.app.persistence.sources.PaymentRequestDataSource
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.chat.GroupContentCrypto
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.GetPaymentRequestError
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.NewPaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentIntentId
import com.flipcash.services.models.paymentrequest.Payer
import com.flipcash.services.models.paymentrequest.PayerSection
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestDetails
import com.flipcash.services.models.paymentrequest.PaymentRequestPage
import com.flipcash.services.models.paymentrequest.PaymentRequestSection
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.PaymentRequestUpdate
import com.flipcash.services.models.paymentrequest.newerOf
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

/**
 * The payment requests the viewer has seen, by id, each the newest copy fetched.
 *
 * Screens refetch (see the spec's refetch table) and every fetched request goes through [ingest]:
 * its text is opened once, then [merge] keeps the newer copy. The chat's event stream also announces
 * changes, best effort, which [onUpdates] applies by version (see [applyUpdate]); polling stays as
 * reconciliation for whatever it misses.
 * Every change to the held map is also written to [store] (see [persist]), which keeps the newer copy
 * by the contract's rule, and a chat's stored requests are loaded into the map before its first
 * refetch ([hydrate]), so cards draw offline and after a restart. Only requests are stored:
 * [missing] and the in-flight fetches are per-process and start empty.
 * A request's `payment_intent_id` never enters the store; [fetch] hands it to the caller.
 */
@Singleton
class PaymentRequests @Inject constructor(
    private val controller: PaymentRequestController,
    private val crypto: GroupContentCrypto,
    private val store: PaymentRequestDataSource,
    private val dispatchers: DispatcherProvider,
) : PaymentRequestUpdateSink {
    private val requests = MutableStateFlow<Map<ID, PaymentRequest>>(emptyMap())

    val state: StateFlow<Map<ID, PaymentRequest>> = requests.asStateFlow()

    private val _missing = MutableStateFlow<Set<ID>>(emptySet())

    /**
     * Requests a fetch found DENIED or NOT_FOUND. Their cards draw as unsupported. A refusal can
     * be the server not yet counting a member who just joined, so a request leaves this set once
     * it arrives by any path ([ingest]), and one marked for a chat is retried each time that chat
     * refetches ([loadChat]).
     */
    val missing: StateFlow<Set<ID>> = _missing.asStateFlow()

    // The chat each request in [missing] was fetched for, when the fetch named one.
    private val missingIn = MutableStateFlow<Map<ID, ChatId>>(emptyMap())

    // Requests whose first fetch in a chat failed transiently (not DENIED / NOT_FOUND), keyed by
    // the chat they belong to so [refreshDmRequests] can retry them while the chat stays open.
    private val failedIn = MutableStateFlow<Map<ID, ChatId>>(emptyMap())

    private val _payers = MutableStateFlow<Map<ID, PaidPayers>>(emptyMap())

    /**
     * The paid payers of each request whose details have asked for them ([loadPayers]), kept current
     * by the stream's payer updates. Complete collection lists share the request's cache row.
     */
    val payers: StateFlow<Map<ID, PaidPayers>> = _payers.asStateFlow()

    // The caller's own row is independent of pagination. Only the matching version can settle Pay.
    data class TicketViewer(val version: Long, val payer: Payer?, val known: Boolean = true, val readEnded: Boolean = false)
    private val _viewers = MutableStateFlow<Map<ID, TicketViewer>>(emptyMap())
    val ticketViewers = _viewers.asStateFlow()

    private val inFlight = MutableStateFlow<Set<ID>>(emptySet())

    private val hydrated = MutableStateFlow<Set<ChatId>>(emptySet())

    // One per chat: readers that open a chat together wait for one read of its stored requests.
    private val hydrateLocks = MutableStateFlow<Map<ChatId, Mutex>>(emptyMap())

    // Bumped by [clear] (the session) and [forget] (one chat), before either drops anything. A
    // stored read or a text-open started under an older epoch lands into nothing: what it read
    // belongs to a session or a membership that has ended.
    private val sessionEpoch = MutableStateFlow(0L)
    private val chatEpochs = MutableStateFlow<Map<ChatId, Long>>(emptyMap())

    private data class Epoch(val session: Long, val chat: Long)

    private fun epochOf(chatId: ChatId?) =
        Epoch(sessionEpoch.value, chatId?.let { chatEpochs.value[it] } ?: 0L)

    /**
     * Merges [incoming], all from [chatId], unless the epoch has moved past [epoch]. The check in
     * the update isn't atomic with [forget]'s or [clear]'s drop: a drop that removed nothing leaves
     * the map equal to what the update read, and StateFlow's compare-and-set compares by equality,
     * so the merge still lands. Checking again after the write takes back what landed late. Only a
     * merge that landed is taken back: a skipped one wrote nothing, and what the map holds by then
     * arrived under the new epoch.
     */
    private fun mergeUnder(
        epoch: Epoch,
        chatId: ChatId?,
        incoming: List<PaymentRequest>,
        cached: Map<ID, PaidPayers>,
    ) {
        if (incoming.isEmpty()) return
        // Publish faces before the summary. Even an equal-version server list wins over disk.
        if (cached.isNotEmpty()) _payers.update { held ->
            if (epochOf(chatId) != epoch) held else cached.filter { (id, list) ->
                (requests.value[id]?.version ?: list.version) <= list.version
            } + held
        }
        var merged = false
        requests.update { held ->
            merged = epochOf(chatId) == epoch
            if (merged) incoming.fold(held, ::merge) else held
        }
        if (epochOf(chatId) != epoch) {
            if (merged) {
                val ids = incoming.map { it.id }.toSet()
                requests.update { held -> held - ids }
            }
            _payers.update { held -> held.filterNot { (id, row) -> cached[id] === row } }
        }
    }

    /**
     * The held requests made in [chatId], in no particular order.
     *
     * The first emission waits for the stored requests, up to [HYDRATE_WAIT], even when another
     * reader started the read; a read that runs longer merges when it lands. Text this device holds
     * the key for is open in the first emission. Text that needs the key fetched opens alongside,
     * not before it: offline that fetch waits for a connection instead of failing, and the chat's
     * transcript waits on this flow, so waiting here kept a private group's messages from drawing
     * offline.
     */
    fun inChat(chatId: ChatId): Flow<List<PaymentRequest>> = channelFlow {
        // A chat the list already loaded ([hydrate]) has nothing to wait for.
        val stored = if (chatId in hydrated.value) null else launch { hydrate(chatId) }
        if (stored != null) withTimeoutOrNull(HYDRATE_WAIT) { stored.join() }
        launch {
            stored?.join()
            // A group collection's sealed title opens too, though only splits are listed here.
            openHeld { it.groupChatId == chatId }
        }
        requests.map { all -> all.values.filter { it.chatId == chatId } }.distinctUntilChanged().collect { send(it) }
    }

    /** The held request, loaded from storage first when the map has none. Opens as [inChat] does. */
    fun request(id: ID): Flow<PaymentRequest?> = channelFlow {
        if (id !in requests.value) hydrate(id)
        launch { openHeld { it.id == id } }
        requests.map { it[id] }.distinctUntilChanged().collect { send(it) }
    }

    /**
     * Refetches [chatId]'s open requests (first 100) and recently resolved ones (first 20), then
     * retries each request marked [missing] for this chat. A retry that fails leaves its mark and
     * doesn't fail the load.
     */
    suspend fun loadChat(chatId: ChatId): Result<Unit> = runCatching {
        // The two sections are separate first pages; either failing cancels the other. Both go out
        // before the stored read rather than after it, which on a chat open ran out its wait.
        val (open, resolved) = coroutineScope {
            val open = async {
                controller.getChatPaymentRequests(chatId, PaymentRequestSection.OPEN, QueryOptions(limit = OPEN_PAGE))
                    .getOrThrow()
            }
            val resolved = async {
                controller.getChatPaymentRequests(chatId, PaymentRequestSection.RESOLVED, QueryOptions(limit = RESOLVED_PAGE))
                    .getOrThrow()
            }
            // Stored copies merge first, so none of them lands after, and over, a fresher fetched
            // one. A store that doesn't answer in time is left for the next reader.
            withTimeoutOrNull(HYDRATE_WAIT) { hydrate(chatId) }
            open.await() to resolved.await()
        }
        ingest(open.paymentRequests + resolved.paymentRequests)
        // The mark stays while the retry runs, so the card doesn't flip to loading and back.
        val marked = missingIn.value.filterValues { it == chatId }.keys
        for (id in marked) {
            try {
                refetch(id, chatId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Left marked; the chat's next refetch tries again.
            }
        }
    }

    /**
     * Refetches the open DM requests held for [chatId], plus any requests in [chatId] whose first
     * fetch failed transiently. A DM request has no `ends_at`, so it is never in the OPEN listing
     * [loadChat] reads and nothing else brings in a payment made on another device or recovers a
     * bubble whose initial read hit a transient error. A failed refetch leaves the state as it was.
     */
    suspend fun refreshDmRequests(chatId: ChatId) {
        val heldIds = requests.value.values
            .filter { it.isDm && it.requestChatId == chatId && it.status == PaymentRequestStatus.Open }
            .map { it.id }
        val retryIds = failedIn.value.filterValues { it == chatId }.keys
        for (id in (heldIds + retryIds).distinct()) {
            try {
                refetch(id, chatId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Left as held or failed; the next pass tries again.
            }
        }
    }

    /**
     * One page of [chatId]'s ended requests, most recently ended first, for Request Money history.
     * [token] is the previous page's; null starts over.
     */
    suspend fun resolvedPage(chatId: ChatId, token: PagingToken?): Result<PaymentRequestPage> =
        controller.getChatPaymentRequests(
            chatId,
            PaymentRequestSection.RESOLVED,
            QueryOptions(limit = RESOLVED_PAGE, token = token),
        ).onSuccess { ingest(it.paymentRequests) }

    /**
     * Refetches one request. The returned details carry `payment_intent_id` for a viewer with an
     * unpaid share; keep it for the one payment and do not store or log it.
     *
     * [chatId] is the chat the request is shown in, when the caller knows it: a DENIED or
     * NOT_FOUND then marks it [missing] for that chat, whose [loadChat] retries it. Without one
     * the mark stays until the request arrives by another path.
     */
    suspend fun fetch(id: ID, chatId: ChatId? = null): Result<PaymentRequestDetails> {
        val session = sessionEpoch.value
        return controller.getPaymentRequest(id)
            .onSuccess { details ->
                val request = details.paymentRequest
                if (request.collection != null) _viewers.update { held ->
                    if (session != sessionEpoch.value || (held[id]?.version ?: 0) > request.version) held
                    else {
                        val ended = held[id]?.takeIf { it.version == request.version }?.readEnded == true
                        held + (id to TicketViewer(request.version, details.callerPayer, readEnded = ended))
                    }
                }
                ingest(listOf(request))
            }
            .onFailure {
                if (it is GetPaymentRequestError.Denied || it is GetPaymentRequestError.NotFound) {
                    // The chat goes in first, so a mark is never seen without the chat that retries it.
                    if (chatId != null) missingIn.update { held -> held + (id to chatId) }
                    failedIn.update { held -> held - setOf(id) }
                    _missing.update { set -> set.plusElement(id) }
                } else if (chatId != null && id !in requests.value) {
                    failedIn.update { held -> held + (id to chatId) }
                }
            }
    }

    /** A missing row on a failed or capped list says nothing about the viewer. Ask once. */
    suspend fun loadTicketPayers(id: ID): Boolean {
        val request = requests.value[id] ?: return false
        val chat = request.requestChatId
        val epoch = epochOf(chat)
        val list = withTimeoutOrNull(10_000L) { loadPayers(id).getOrNull() }
        val version = request.version
        if (epochOf(chat) != epoch || requests.value[id]?.version != version) return false
        if (list != null && list.version >= version && list.payers.size >= (request.payerSummary?.paidCount ?: 0)) return true
        fun publish(answer: TicketViewer) = _viewers.update { held ->
            val prior = held[id]?.takeIf { it.version == version && it.known }
            if (epochOf(chat) != epoch || requests.value[id]?.version != version) held
            else held + (id to (prior ?: answer).copy(readEnded = true))
        }
        publish(TicketViewer(version, null, known = false))
        if (!request.isDm && _viewers.value[id]?.known == false) {
            val details = withTimeoutOrNull(5_000L) { controller.getPaymentRequest(id).getOrNull() }
            if (details?.paymentRequest?.version != version) return false
            publish(TicketViewer(version, details.callerPayer))
        }
        return list != null && list.version >= version
    }

    /**
     * Fetches [id] for a card in [chatId] that has nothing to show, once: not while a fetch for
     * it is running, and not after one found it missing. A missing one is retried by [loadChat].
     */
    suspend fun fetchIfAbsent(id: ID, chatId: ChatId) {
        if (id in requests.value || id in _missing.value) return
        var claimed = false
        inFlight.update { held -> claimed = id !in held; held.plusElement(id) }
        if (!claimed) return
        try {
            fetch(id, chatId)
        } finally {
            inFlight.update { it.minusElement(id) }
        }
    }

    /**
     * Loads [id]'s paid payers (`GetPayers` section PAID, newest first), up to [MAX_PAYER_PAGES]
     * pages, and holds them in [payers]. A list already held at a newer version is kept.
     *
     * Payer updates are merged only into a list already held, so one that lands while the first
     * list loads is lost. If the request moved past the version the list was read at, it loads once
     * more.
     */
    suspend fun loadPayers(id: ID): Result<PaidPayers> {
        val chat = requests.value[id]?.requestChatId
        val epoch = epochOf(chat)
        val loaded = readPayers(id, chat, epoch)
        if (epochOf(chat) != epoch) return loaded
        val requestVersion = requests.value[id]?.version ?: return loaded
        val listVersion = loaded.getOrNull()?.version ?: return loaded
        return if (requestVersion > listVersion) readPayers(id, chat, epoch) else loaded
    }

    private suspend fun readPayers(id: ID, chat: ChatId?, epoch: Epoch): Result<PaidPayers> = runCatching {
        var page = controller.getPayers(id, PayerSection.PAID, QueryOptions(limit = PAYER_PAGE)).getOrThrow()
        // Updates past the first page's version go on top, so it is the list's version.
        val version = page.version
        val paid = page.payers.toMutableList()
        var pages = 1
        while (page.hasMore && page.pagingToken != null && pages < MAX_PAYER_PAGES) {
            page = controller.getPayers(id, PayerSection.PAID, QueryOptions(limit = PAYER_PAGE, token = page.pagingToken))
                .getOrThrow()
            paid += page.payers
            pages++
        }
        PaidPayers(version, paid.filter { it.isPaid }.distinctBy { it.userId })
    }.onSuccess { loaded ->
        _payers.update { held ->
            val current = held[id]
            if (epochOf(chat) != epoch || (current != null && current.version > loaded.version)) held
            else held + (id to loaded)
        }
        if (epochOf(chat) != epoch) {
            _payers.update { if (it[id] === loaded) it - setOf(id) else it }
        } else if (_payers.value[id] == loaded) {
            requests.value[id]?.let { cachePayers(it) }
        }
    }.onFailure { if (it is CancellationException) throw it }

    /**
     * The intent ID to pay [id] under. It is for the one payment: keep it in memory, never store or
     * log it.
     */
    suspend fun paymentIntentId(id: ID): Result<PaymentIntentId> = controller.getPaymentIntentId(id)

    suspend fun create(request: NewPaymentRequest, idempotencyKey: IdempotencyKey): Result<PaymentRequest> =
        controller.createPaymentRequest(request, idempotencyKey).map { ingestOne(it) }

    suspend fun close(id: ID): Result<PaymentRequest> =
        controller.closePaymentRequest(id).map { ingestOne(it) }

    suspend fun markPaid(id: ID, userId: ID): Result<PaymentRequest> =
        controller.markPaid(id, userId).map { ingestOne(it) }

    /** Opens each request's text, then merges it into what is held. A request held is no longer [missing]. */
    suspend fun ingest(incoming: List<PaymentRequest>) {
        val opened = incoming.map { open(it) }
        requests.update { held -> opened.fold(held, ::merge) }
        // After the merge, so a card goes from unsupported straight to drawn, never through loading.
        val arrived = opened.mapTo(HashSet()) { it.id }
        _missing.update { it - arrived }
        missingIn.update { it - arrived }
        failedIn.update { it - arrived }
        persist(opened)
    }

    /**
     * Applies the stream's request updates in order. A `created` goes through [ingest]; an
     * `updates` is applied or ignored by [applyUpdate], which also says when the held copy cannot
     * be trusted. Those requests are returned for [refetch] rather than fetched here, so the
     * stream is not held up by the network.
     */
    override suspend fun onUpdates(updates: List<PaymentRequestUpdate>): List<ID> {
        val refetch = LinkedHashSet<ID>()
        for (update in updates) {
            when (val kind = update.kind) {
                is PaymentRequestUpdate.Kind.Created -> ingest(listOf(kind.paymentRequest))
                is PaymentRequestUpdate.Kind.Updates, PaymentRequestUpdate.Kind.Unknown -> {
                    var stale = false
                    var applied: PaymentRequest? = null
                    requests.update { held ->
                        val outcome = applyUpdate(held, update)
                        stale = outcome.refetch
                        applied = outcome.requests[update.paymentRequestId]
                            ?.takeIf { it !== held[update.paymentRequestId] }
                        outcome.requests
                    }
                    if (stale) refetch += update.paymentRequestId
                    if (kind is PaymentRequestUpdate.Kind.Updates) {
                        var gap = false
                        _payers.update { held ->
                            val current = held[update.paymentRequestId] ?: return@update held
                            val merged = mergePayers(current, kind)
                            gap = merged.gap
                            held + (update.paymentRequestId to merged.payers)
                        }
                        if (gap) refetch += update.paymentRequestId
                    }
                    // Apply both parts before suspending for the cache write.
                    applied?.let { persist(listOf(it)) }
                }
            }
        }
        return refetch.toList()
    }

    /** Refetches [id] to reconcile a missed or unappliable update; one fetch at a time per request. */
    override suspend fun refetch(id: ID) = refetch(id, chatId = null)

    // [chatId] rides along so a refusal re-marks the request for the chat that retries it, even
    // when the request arrived, and its mark went, while this fetch was out.
    private suspend fun refetch(id: ID, chatId: ChatId?) {
        var claimed = false
        inFlight.update { held -> claimed = id !in held; held.plusElement(id) }
        if (!claimed) return
        try {
            fetch(id, chatId)
            // A payer list in use is reconciled with the request.
            if (id in _payers.value) loadPayers(id)
        } finally {
            inFlight.update { it.minusElement(id) }
        }
    }

    // Serialize logout with writes already inside Room. Queued writes recheck the cleared map.
    private val payerWrites = Mutex()

    suspend fun logout() {
        clear()
        payerWrites.withLock { storeCatching { store.clearPayers() } }
    }

    /** Drops what the session holds; the stored requests stay for the account's next session. */
    fun clear() {
        sessionEpoch.update { it + 1 }
        // A read the session left hanging keeps its own lock; the next session's readers take new ones.
        hydrateLocks.value = emptyMap()
        requests.value = emptyMap()
        _missing.value = emptySet()
        missingIn.value = emptyMap()
        failedIn.value = emptyMap()
        _payers.value = emptyMap()
        _viewers.value = emptyMap()
        hydrated.value = emptySet()
    }

    /**
     * Drops [chatId]'s requests from what the session holds, for a chat the viewer has left. The
     * stored rows go with the membership change (see `ChatMetadataDataSource.removeFromChat`); this
     * is the in-memory half, and un-marks the chat as hydrated so a rejoin loads afresh. Requests
     * marked [missing] for the chat are un-marked too.
     */
    fun forget(chatId: ChatId) {
        chatEpochs.update { it + (chatId to (it[chatId] ?: 0L) + 1) }
        val gone = requests.value.filterValues { it.requestChatId == chatId }.keys +
            missingIn.value.filterValues { it == chatId }.keys +
            failedIn.value.filterValues { it == chatId }.keys
        // Filtered inside the update, so a merge that lands between the read above and this write
        // goes too; any merge after it sees the bumped epoch.
        requests.update { held -> held.filterValues { it.requestChatId != chatId } }
        _missing.update { it - gone }
        missingIn.update { it - gone }
        failedIn.update { it - gone }
        _payers.update { it - gone }
        _viewers.update { it - gone }
        hydrated.update { it - chatId }
    }

    /** Erases the stored requests, with the rest of the account's cache. */
    suspend fun clearStored() = store.clear()

    /**
     * Loads [chatId]'s stored requests into the map, once per session. Each lands as stored, then
     * its text is opened in place, only with a key this device holds, so one whose text is slow to
     * open doesn't hold back the rest; what that leaves sealed, [openHeld] opens. They merge like
     * fetched copies, so a newer one already held stays, and they are not written back. A store
     * that fails leaves the map as it was.
     *
     * A caller that arrives during the read waits for it and returns once the requests are in the
     * map. A read cancelled before it lands leaves the chat for the next caller to load.
     *
     * The chat list calls this for each group it shows, so opening one finds its requests held and
     * its first paint isn't held for the read.
     *
     * The read, the rows' decoding and the opening run on [DispatcherProvider.IO]. The first caller
     * is usually the chat screen on the main thread, where the rows queued behind the chat's first
     * frames before they decoded. The lock is taken and released there too: released on the main
     * thread, it waited for those frames, and every caller waiting on it ran out its wait.
     */
    suspend fun hydrate(chatId: ChatId) {
        if (chatId in hydrated.value) return
        val lock = hydrateLocks.updateAndGet { if (chatId in it) it else it + (chatId to Mutex()) }.getValue(chatId)
        withContext(dispatchers.IO) {
            lock.withLock {
                if (chatId in hydrated.value) return@withLock
                val epoch = epochOf(chatId)
                val cached = mutableMapOf<ID, PaidPayers>()
                val stored = storeCatching {
                    store.inChat(chatId) { request, rows ->
                        cached[request.id] = PaidPayers(request.version, rows, fromCache = true)
                    }
                }
                if (stored != null) {
                    mergeUnder(epoch, chatId, stored, cached)
                    coroutineScope {
                        stored.filter { it.text is PaymentRequestText.Encrypted }.forEach { request ->
                            launch {
                                val opened = open(request, localOnly = true)
                                if (opened.text !is PaymentRequestText.Encrypted) {
                                    requests.update { held -> mergeIfHeld(held, opened) }
                                }
                            }
                        }
                    }
                }
                var marked = false
                hydrated.update {
                    marked = epochOf(chatId) == epoch
                    if (marked) it.plusElement(chatId) else it
                }
                // A mark this read didn't make belongs to the new epoch's load.
                if (marked && epochOf(chatId) != epoch) hydrated.update { it - chatId }
            }
        }
    }

    private suspend fun hydrate(id: ID) {
        // The chat isn't known until the row is read, so every chat's epoch is taken before it.
        val session = sessionEpoch.value
        val chats = chatEpochs.value
        val cached = mutableMapOf<ID, PaidPayers>()
        val stored = storeCatching {
            store.find(id) { request, rows -> cached[id] = PaidPayers(request.version, rows, fromCache = true) }
        } ?: return
        val chatId = stored.requestChatId
        val epoch = Epoch(session, chatId?.let { chats[it] } ?: 0L)
        mergeUnder(epoch, chatId, listOf(open(stored, localOnly = true)), cached)
    }

    /**
     * Opens [chatId]'s held requests whose text is still sealed, fetching the chat's key when this
     * device doesn't hold it. The chat list calls this after [hydrate], so a title the stored read
     * couldn't open is open before the chat is. Offline it waits for a connection.
     */
    suspend fun openSealed(chatId: ChatId) {
        withContext(dispatchers.IO) { openHeld { it.groupChatId == chatId } }
    }

    /**
     * Opens the held requests matching [which] whose text is still sealed. One whose key can't be
     * fetched stays sealed; a copy that arrived meanwhile wins by [merge]'s rules.
     */
    private suspend fun openHeld(which: (PaymentRequest) -> Boolean) {
        val sealed = requests.value.values.filter { which(it) && it.text is PaymentRequestText.Encrypted }
        if (sealed.isEmpty()) return
        val opened = sealed.map { open(it) }.filter { it.text !is PaymentRequestText.Encrypted }
        requests.update { held -> opened.fold(held, ::mergeIfHeld) }
    }

    // An opened text only ever replaces a held copy. One no longer held was dropped by [forget] or
    // [clear] while its key was fetched, and opening it is no reason to bring it back.
    private fun mergeIfHeld(held: Map<ID, PaymentRequest>, opened: PaymentRequest): Map<ID, PaymentRequest> =
        if (opened.id in held) merge(held, opened) else held

    private suspend fun persist(written: List<PaymentRequest>) {
        storeCatching { store.merge(written) }
        written.forEach { cachePayers(it) }
    }

    private suspend fun cachePayers(request: PaymentRequest) {
        if (request.collection == null) return
        payerWrites.withLock {
            val list = _payers.value[request.id] ?: return
            if (list.version != request.version || list.payers.size != request.payerSummary?.paidCount) return
            storeCatching { store.cachePayers(request, list.payers) }
        }
    }

    // The store is a cache of what the network says: a failure to read or write it must not fail
    // the fetch or the update it rode along with.
    private suspend fun <T> storeCatching(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun ingestOne(request: PaymentRequest): PaymentRequest {
        ingest(listOf(request))
        return requests.value[request.id] ?: request
    }

    private suspend fun open(request: PaymentRequest, localOnly: Boolean = false): PaymentRequest {
        // A group split or collection carries text; a DM collection and an unknown arm carry none.
        val chatId = when (val kind = request.kind) {
            is PaymentRequest.Kind.GroupSplit -> kind.chatId
            is PaymentRequest.Kind.GroupCollection -> kind.chatId
            is PaymentRequest.Kind.DmCollection, PaymentRequest.Kind.Unsupported -> return request
        }
        val sealed = request.text as? PaymentRequestText.Encrypted ?: return request
        // A key that can't be fetched yet leaves the text sealed; a later fetch opens it.
        val text = crypto.openPaymentRequestText(chatId, request.creator, sealed, localOnly)
            .getOrElse { return request }
        // The sealed form rides along so storage keeps the text as received.
        return request.withText(text, sealed)
    }

    /** [requests] after an update, and whether the request must be refetched to reconcile it. */
    data class UpdateOutcome(val requests: Map<ID, PaymentRequest>, val refetch: Boolean)

    /**
     * A request's paid payers as of [version], newest paid first (ties by user id), as `GetPayers`
     * section PAID lists them.
     */
    data class PaidPayers(val version: Long, val payers: List<Payer>, val fromCache: Boolean = false)

    /** [payers] after an update, and whether one was skipped so the list must be reloaded. */
    data class PayersOutcome(val payers: PaidPayers, val gap: Boolean)

    companion object {
        const val OPEN_PAGE = 100
        const val RESOLVED_PAGE = 20
        const val PAYER_PAGE = 100
        const val MAX_PAYER_PAGES = 5

        /**
         * How long a reader of a chat waits for its stored requests before going on without them.
         * The transcript's first draw waits on it, so a stored card draws filled instead of filling
         * in after the first frame; a read still running then merges when it lands. Kept short, as
         * on iOS: the transcript draws nothing while it waits, and a card that misses it draws its
         * placeholder.
         */
        val HYDRATE_WAIT = 250.milliseconds

        /**
         * [held] with [update]'s payer changes applied, by version (L is the list's, V the update's):
         * V <= L is already in the list; otherwise each payer replaces the one with its user id (or is
         * added), a payer not paid leaves the list, and the version becomes V. V > L + 1 still applies,
         * since a payer change carries the payer as it now is, but reports a gap: a skipped version
         * may have changed a payer this one does not mention.
         */
        fun mergePayers(held: PaidPayers, update: PaymentRequestUpdate.Kind.Updates): PayersOutcome {
            if (update.version <= held.version) return PayersOutcome(held, gap = false)
            val changed = update.changes.filterIsInstance<PaymentRequestUpdate.Change.PayerChanged>().map { it.payer }
            val byUser = held.payers.associateBy { it.userId }.toMutableMap()
            for (payer in changed) {
                if (payer.isPaid) byUser[payer.userId] = payer else byUser.remove(payer.userId)
            }
            return PayersOutcome(
                payers = held.copy(version = update.version, payers = byUser.values.sortedWith(newestPaidFirst)),
                gap = update.version > held.version + 1,
            )
        }

        private val newestPaidFirst: Comparator<Payer> =
            compareByDescending<Payer> { (it.status as? Payer.Status.Paid)?.paid?.paidAt }
                .thenComparator { a, b -> compareIds(a.userId, b.userId) }

        private fun compareIds(a: ID, b: ID): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val diff = a[i].toUByte().compareTo(b[i].toUByte())
                if (diff != 0) return diff
            }
            return a.size.compareTo(b.size)
        }

        /**
         * [held] with [incoming] merged in by [newerOf]. A copy still sealed never replaces an opened
         * one of the same version.
         */
        fun merge(held: Map<ID, PaymentRequest>, incoming: PaymentRequest): Map<ID, PaymentRequest> {
            val current = held[incoming.id]
            val sealedOverOpened = current != null &&
                current.version == incoming.version &&
                incoming.text is PaymentRequestText.Encrypted &&
                current.text !is PaymentRequestText.Encrypted
            if (sealedOverOpened) return held
            return held + (incoming.id to newerOf(current, incoming))
        }

        /**
         * Applies an [PaymentRequestUpdate.Kind.Updates] to the held copy of its request, by version
         * (L is the held version, V the update's):
         * - no held copy: ignored; the request is fetched when it is shown;
         * - V <= L: already applied, ignored;
         * - V > L + 1: an update was missed, so refetch;
         * - V == L + 1: every change is applied in order and the version set to V, unless one
         *   cannot be (unknown kind, or a share the copy lacks), in which case none is applied and
         *   the request is refetched rather than taking V for a copy missing a change. A payer
         *   change applies as a no-op, since the copy holds no payers.
         *
         * A [PaymentRequestUpdate.Kind.Unknown] cannot be applied, so it refetches a request that is
         * held. A `created` is not handled here: it merges like a fetched copy ([merge]).
         */
        fun applyUpdate(held: Map<ID, PaymentRequest>, update: PaymentRequestUpdate): UpdateOutcome {
            val current = held[update.paymentRequestId] ?: return UpdateOutcome(held, refetch = false)
            val kind = update.kind
            if (kind !is PaymentRequestUpdate.Kind.Updates) {
                return UpdateOutcome(held, refetch = kind is PaymentRequestUpdate.Kind.Unknown)
            }
            if (kind.version <= current.version) return UpdateOutcome(held, refetch = false)
            if (kind.version > current.version + 1) return UpdateOutcome(held, refetch = true)
            val applied = kind.changes.fold<PaymentRequestUpdate.Change, PaymentRequest?>(current) { copy, change ->
                copy?.let { applyChange(it, change) }
            } ?: return UpdateOutcome(held, refetch = true)
            return UpdateOutcome(held + (current.id to applied.copy(version = kind.version)), refetch = false)
        }

        /** [request] with [change] applied, or null when it can't be. */
        private fun applyChange(request: PaymentRequest, change: PaymentRequestUpdate.Change): PaymentRequest? = when (change) {
            is PaymentRequestUpdate.Change.SharePaid -> {
                val kind = request.kind as? PaymentRequest.Kind.GroupSplit
                val share = kind?.split?.shareOf(change.userId)
                if (kind == null || share == null || change.paid == null) null
                else request.copy(
                    kind = kind.copy(
                        split = kind.split.copy(
                            // The update carries no amount: keep the held share's.
                            shares = kind.split.shares.map { if (it.userId == change.userId) it.copy(paid = change.paid) else it },
                        ),
                    ),
                )
            }
            is PaymentRequestUpdate.Change.StatusChanged -> when (change.status) {
                PaymentRequestStatus.Completed, PaymentRequestStatus.Closed ->
                    request.copy(status = change.status, closedAt = change.closedAt ?: request.closedAt)
                else -> null
            }
            // The request holds no payers, so a payer's change leaves it as is. It still counts
            // toward the version, so it must not refetch: every payment's batch carries one.
            is PaymentRequestUpdate.Change.PayerChanged -> request
            is PaymentRequestUpdate.Change.PayerSummaryChanged -> request.copy(payerSummary = change.summary)
            PaymentRequestUpdate.Change.Unknown -> null
        }
    }
}
