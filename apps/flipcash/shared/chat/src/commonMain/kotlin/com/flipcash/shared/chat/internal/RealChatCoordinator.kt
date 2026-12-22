@file:OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)

package com.flipcash.shared.chat.internal

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.chat.GroupKeyEnvelopeStore
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.AppForeground
import com.flipcash.shared.chat.ChatArchiveStore
import com.flipcash.shared.chat.ChatMarkedUnreadStore
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.LobbyAdmissionSink
import com.flipcash.shared.chat.LobbyUpdateSink
import com.flipcash.shared.chat.PaymentRequests
import com.flipcash.shared.chat.RosterUpdateSink
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.ChatDraftStore
import com.flipcash.shared.chat.ChatMessageCall
import com.flipcash.shared.chat.ChatSyncPlan
import com.flipcash.shared.chat.ChatSyncTrigger
import com.flipcash.shared.chat.planChatSync
import com.flipcash.shared.chat.ChatState
import com.flipcash.shared.chat.DmChatResolver
import com.flipcash.shared.chat.EventStreamOperations
import com.flipcash.shared.chat.FeedOperations
import com.flipcash.shared.chat.GroupOperations
import com.flipcash.shared.chat.MessagingOperations
import com.flipcash.shared.chat.ReactionOperations
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.shared.chat.internal.delegates.EventStreamDelegate
import com.flipcash.shared.chat.internal.delegates.FeedSyncDelegate
import com.flipcash.shared.chat.internal.delegates.GroupFeedDelegate
import com.flipcash.shared.chat.internal.delegates.DmChatResolverDelegate
import com.flipcash.shared.chat.internal.delegates.MessagingDelegate
import com.flipcash.shared.chat.media.ChatMediaSending
import com.flipcash.shared.chat.media.SentImageCache
import com.flipcash.shared.chat.internal.delegates.ReactionsDelegate
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.providers.SessionListener
import com.getcode.utils.TraceType
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.seconds

/**
 * Thin orchestration shell that implements [ChatCoordinator] by composing five
 * focused delegates via Kotlin `by` interface delegation:
 *
 * | Delegate | Interface | Responsibility |
 * |----------|-----------|----------------|
 * | [FeedSyncDelegate] | [FeedOperations] | Feed sync, DB observation, unread counts |
 * | [EventStreamDelegate] | [EventStreamOperations] | Event stream, real-time updates, gap-aware sequencing, reactions, typing |
 * | [DmChatResolverDelegate] | [DmChatResolver] | Resolve a DM's [ChatId] from its participants (derive or look up) |
 * | [MessagingDelegate] | [MessagingOperations] | Per-chat send/receive, read pointers, paging, notifications |
 * | [GroupFeedDelegate] | [GroupOperations] | Group feed sync, join/leave, roster changes |
 *
 * **What lives here (and why):**
 * - **Event routing** — each delegate exposes a `Flow<Event>` (backed by a `Channel`);
 *   the `init` block collects both and dispatches cross-delegate calls (e.g.
 *   feed-delegate's `DeltaSyncNeeded` → `eventStreamDelegate.deltaSyncTo`, a feed's
 *   `LoadMessages` → [loadMessages], the stream's reset `LoadMessages` → the newest page,
 *   event-stream-delegate's `SyncFeedRequested` → [syncFeeds]).
 *   All cross-delegate wiring is visible in one place.
 * - **Feed composition** — the conversation list is [FeedSyncDelegate]'s DM feeds plus
 *   [GroupFeedDelegate]'s group feed, so every refresh trigger goes through [syncFeeds]
 *   rather than either delegate directly. See [refreshFeed].
 * - **Lifecycle methods** — [onStart]/[onStop] are inherently cross-cutting
 *   (stream connect/disconnect, heartbeat start/stop, active-chat save/restore).
 * - **Flow observers** — network reconnect re-syncing the chat feed, gated on the
 *   foreground so a reconnect cannot reopen the stream behind [onStop].
 *
 * Delegates require [initialize] with a shared [CoroutineScope] before use;
 * this happens in [onUserLoggedIn].
 */
@Singleton
class RealChatCoordinator @Inject constructor(
    private val feedDelegate: FeedSyncDelegate,
    private val eventStreamDelegate: EventStreamDelegate,
    private val dmChatResolverDelegate: DmChatResolverDelegate,
    private val messagingDelegate: MessagingDelegate,
    private val groupFeedDelegate: GroupFeedDelegate,
    private val reactionsDelegate: ReactionsDelegate,
    private val stateHolder: ChatStateHolder,
    private val draftStore: ChatDraftStore,
    private val userManager: UserManager,
    private val networkObserver: NetworkConnectivityListener,
    private val dispatchers: DispatcherProvider,
    private val archiveStore: ChatArchiveStore = ChatArchiveStore.None,
    private val mediaSender: ChatMediaSending = ChatMediaSending.None,
    private val lobbyUpdates: LobbyUpdateSink = LobbyUpdateSink.None,
    private val lobbyAdmission: LobbyAdmissionSink = LobbyAdmissionSink.None,
    private val rosterUpdates: RosterUpdateSink = RosterUpdateSink.None,
    private val paymentRequests: PaymentRequests? = null,
    private val hostInvites: HostInvites? = null,
    private val groupKeyEnvelopes: GroupKeyEnvelopeStore? = null,
    private val appForeground: AppForeground = AppForeground.None,
    private val markedUnreadStore: ChatMarkedUnreadStore = ChatMarkedUnreadStore.None,
    private val imageCache: SentImageCache = SentImageCache.None,
) : ChatCoordinator,
    SessionListener,
    DefaultLifecycleObserver,
    FeedOperations by feedDelegate,
    EventStreamOperations by eventStreamDelegate,
    DmChatResolver by dmChatResolverDelegate,
    MessagingOperations by messagingDelegate,
    GroupOperations by groupFeedDelegate,
    ReactionOperations by reactionsDelegate,
    ChatMediaSending by mediaSender {

    companion object {
        private const val TAG = "ChatCoordinator"
        private val FEED_READ_WAIT = 3.seconds
        private val FEED_PAIR_WAIT = 2.seconds

        /** How long a reconnect's recovery offer waits for the feed refresh before it reads what is stored. */
        private val FEED_RECOVERY_WAIT = 10.seconds

        /** How many of the newest stored messages a reconnect asks reactions for. */
        private const val RECONNECT_REACTION_WINDOW = 60
    }

    // Recreated on re-login: [reset] cancels [supervisorJob] on logout, which would
    // otherwise leave the scope permanently dead for this @Singleton and no-op every
    // launch in a subsequent [onUserLoggedIn] (chats never sync until a process
    // restart rebuilds the singleton). See [onUserLoggedIn].
    private var supervisorJob = SupervisorJob()
    private var scope = CoroutineScope(dispatchers.IO + supervisorJob)
    private val cluster = MutableStateFlow<AccountCluster?>(null)
    private var networkObserverJob: Job? = null
    private var backgroundedActiveChat: ChatId? = null

    // Maintained by [onStart]/[onStop]. The network-reconnect collector below lives on [scope],
    // which spans the whole session rather than the foreground, so it needs to ask.
    private val foregrounded = MutableStateFlow(false)

    override val state: StateFlow<ChatState>
        get() = stateHolder.state

    // region SessionListener

    override suspend fun onUserLoggedIn(cluster: AccountCluster) {
        trace(tag = TAG, message = "User logged in, hydrating chat", type = TraceType.User)
        // A prior logout in this process cancels [supervisorJob] via [reset], leaving
        // the scope dead. Rebuild it and re-establish the lifetime wiring before the
        // session work below, otherwise every launch here is a silent no-op.
        if (!supervisorJob.isActive) {
            supervisorJob = SupervisorJob()
            scope = CoroutineScope(dispatchers.IO + supervisorJob)
            wireDelegateRouting()
        }
        // The session this login is for. Teardown cancels it and the next login replaces it, but
        // this function runs on the caller's scope, which outlives both, so it checks the session
        // after each suspension below before doing more work for it.
        val session = supervisorJob
        this.cluster.value = cluster
        feedDelegate.initialize(scope)
        eventStreamDelegate.initialize(scope)
        groupFeedDelegate.initialize(scope)
        // Before the first refresh, and awaited rather than launched: a refresh that carries a
        // self-authored message deletes this chat's `SENDING` rows, so a send a previous process
        // was killed mid-flight has to be marked failed first or it is destroyed instead of
        // becoming retryable. It also repairs rows an older version stored under a shared client
        // id, which crash the transcript. See [MessagingDelegate.recoverInterruptedSends].
        messagingDelegate.recoverInterruptedSends()
        if (!isCurrent(session)) return
        // After the sweep, which leaves a stored photo sending; this resumes it.
        scope.launch { mediaSender.reconcilePendingMedia() }
        feedDelegate.observeFeedFromDb()
        // The list the Chats tab opens on comes from this read, so let it finish before the sync
        // below starts competing with it for CPU (a cold-launch trace had the sync's gRPC work
        // on every core while the Room reads waited to run). Bounded, so a read that never
        // answers delays the sync rather than cancelling it.
        withTimeoutOrNull(FEED_READ_WAIT) { stateHolder.state.first { it.feed != null } }
        // A logout during the wait leaves the stream opened below on a dead scope, where it never
        // runs and still blocks the next account's open as "already connected".
        if (!isCurrent(session)) return
        archivedSnapshotPending = true
        val launchGeneration = stateHolder.heads.currentGeneration
        syncFeeds()
        launchSync = feedSyncJob?.let { LaunchSync(it, launchGeneration) }
        // Encrypted messages a previous session couldn't open, and any stored before this version
        // could open them at all. A chat's own writes retry it too; this reaches the chats that
        // don't get one.
        scope.launch { messagingDelegate.openKeyPending() }
        followArchiveJob?.cancel()
        followArchiveJob = scope.launch { eventStreamDelegate.followArchiveWhileVisible() }
        eventStreamDelegate.open()
        eventStreamDelegate.startHeartbeat { resync(ChatSyncTrigger.Reconnect) }
    }

    private fun isCurrent(session: Job): Boolean {
        if (supervisorJob === session && session.isActive) return true
        trace(tag = TAG, message = "Session ended during login; stopping", type = TraceType.Process)
        return false
    }

    /** Follows the archive while it is on screen; one per session. */
    private var followArchiveJob: Job? = null

    // endregion

    // region Lifecycle

    init {
        appForeground.observe(this)
        wireDelegateRouting()
    }

    /**
     * Launches the lifetime collectors — cross-delegate event routing and the
     * network-reconnect re-sync — onto [scope]. Called once at construction and
     * again from [onUserLoggedIn] whenever the scope had to be rebuilt after a
     * [reset], so these collectors are never left orphaned on a dead scope.
     */
    private fun wireDelegateRouting() {
        feedDelegate.events
            .onEach { event ->
                when (event) {
                    is FeedSyncDelegate.Event.LoadMessages ->
                        loadMessages(event.chatId)
                    is FeedSyncDelegate.Event.DeltaSyncNeeded ->
                        catchUpTo(event.chatId, event.head)
                    is FeedSyncDelegate.Event.ReadPointersUnreported ->
                        messagingDelegate.reportReadPointers(event.pointers)
                    // Marks the end of the backfill; nothing routes on it.
                    FeedSyncDelegate.Event.CatchUpComplete -> Unit
                }
            }.launchIn(scope)

        eventStreamDelegate.events
            .onEach { event ->
                when (event) {
                    is EventStreamDelegate.Event.SyncFeedRequested ->
                        syncFeeds(fresh = true)
                    // Sent only when a delta answered `ResetRequired`: the cursor is no longer
                    // one the server can resume from, so the cursor rule would ask again.
                    is EventStreamDelegate.Event.LoadMessages ->
                        newestPage(event.chatId)
                    is EventStreamDelegate.Event.RosterChanged -> {
                        // Proof first: `apply` does not suspend, and the delegate below can (it
                        // refetches the cached roster on a version gap), so a chat's proof must
                        // not wait behind it. The read `apply` asks for runs off this loop, so a
                        // slow one for this chat does not hold the next chat's change either.
                        // `scope` ends with the session, and `clear` stops a read that is still
                        // running from filling the next account's rosters.
                        val reread = rosterUpdates.apply(event.chatId, event.changes)
                        groupFeedDelegate.applyRosterChanges(event.chatId, event.changes)
                        if (reread) {
                            val chatId = event.chatId
                            scope.launch { rosterUpdates.refresh(chatId) }
                        }
                    }
                    is EventStreamDelegate.Event.LobbyChanged ->
                        lobbyUpdates.apply(event.chatId, event.updates)
                    // Off this loop: a feed read would hold roster and lobby events behind it.
                    EventStreamDelegate.Event.ArchivedGroupsStale -> {
                        scope.launch { readArchivedGroups() }
                    }
                }
            }.launchIn(scope)

        groupFeedDelegate.events
            .onEach { event ->
                when (event) {
                    is GroupFeedDelegate.Event.LoadMessages ->
                        loadMessages(event.chatId)
                    is GroupFeedDelegate.Event.DeltaSyncNeeded ->
                        catchUpTo(event.chatId, event.head)
                }
            }.launchIn(scope)

        // A group back from the archive: while it was archived the stream carried none of its
        // events unless it followed the archive, so the window it missed is fetched from the
        // latest sequence held.
        // The head held for it may predate the archive too, so it is dropped until the delta
        // reaches the current one.
        archiveStore.unarchivedGroups()
            .onEach {
                stateHolder.heads.forget(it)
                deltaToHead(it, join = false)
            }
            .launchIn(scope)

        // `map { it.connected }` before `distinctUntilChanged`: [NetworkState] also carries signal
        // strength and connection type, which a cellular radio reports every few seconds, so
        // de-duplicating the whole state let every signal wobble through as a fresh "reconnect"
        // and re-synced the feed on a connection that never dropped. Indexed per sign-in, since
        // the state a session starts with is not a reconnect.
        networkObserverJob = cluster.filterNotNull()
            .flatMapLatest {
                networkObserver.state.map { state -> state.connected }.distinctUntilChanged().withIndex()
            }
            .filter { it.value }
            .debounce(1.seconds)
            // Read after the debounce, so the answer is the lifecycle state this reconnect would
            // actually act in. A reconnect that lands while backgrounded is dropped rather than
            // deferred: [onStart] already syncs and reopens, so nothing is lost by ignoring it.
            .filter { foregrounded.value }
            .onEach { connected ->
                if (connected.index == 0) {
                    // Connected since sign-in, so nothing was missed and the heads [launch] read
                    // still hold. The feed is read once more because its first read ran before
                    // the stream opened, and the stream's first activation is not a resume.
                    trace(tag = TAG, message = "Network connected at sign-in, syncing chat feed", type = TraceType.Process)
                    syncFeeds()
                    scope.launch { lobbyUpdates.reload() }
                } else {
                    trace(tag = TAG, message = "Network connected, re-syncing chat feed", type = TraceType.Process)
                    resync(ChatSyncTrigger.Reconnect)
                }
                eventStreamDelegate.open()
            }
            .launchIn(scope)
    }

    /**
     * Opening a chat clears its unread mark. Every way into a chat (a row, a notification, a link)
     * makes the chat screen call this, so this is the one place the mark is cleared on open.
     * [onStart] restores a backgrounded chat through the delegate directly: returning to a chat
     * the viewer already had open is not opening it again.
     */
    override fun setActiveChatId(chatId: ChatId?) {
        messagingDelegate.setActiveChatId(chatId)
        if (chatId != null) scope.launch { markedUnreadStore.clear(chatId) }
    }

    /**
     * Also drops the backgrounded stash, which [onStop] fills and [onStart] restores from. A chat
     * screen destroyed while the app is away is gone by the time the app returns; without this it
     * would be restored as the active chat with nothing on screen, silencing its notifications.
     */
    override fun clearActiveChat(chatId: ChatId?) {
        if (chatId == null) return
        if (backgroundedActiveChat == chatId) backgroundedActiveChat = null
        messagingDelegate.clearActiveChat(chatId)
    }

    override fun setChatCovered(chatId: ChatId, covered: Boolean) {
        stateHolder.billGate.setChatCovered(chatId, covered)
    }

    private var feedSyncJob: Job? = null

    @Volatile
    private var feedSyncRerun = false

    /** The feed sync [launch] started, and the head generation current when it did. */
    private class LaunchSync(val job: Job, val headGeneration: Long)

    @Volatile
    private var launchSync: LaunchSync? = null

    /**
     * True while the launch's feed sync is still running and no head has been cleared since it
     * started. A start then follows no stop or reconnect the sync could have missed, so it shares
     * the sync rather than clearing the heads and fetching again.
     */
    private fun inLaunchSync(): Boolean {
        val sync = launchSync ?: return false
        return sync.job.isActive && stateHolder.heads.currentGeneration == sync.headGeneration
    }

    override fun onStart(owner: LifecycleOwner) {
        foregrounded.value = true
        stateHolder.billGate.setForeground(true)
        backgroundedActiveChat?.let {
            messagingDelegate.setActiveChatId(it)
            backgroundedActiveChat = null
        }
        scope.launch {
            if (cluster.value != null) {
                trace(tag = TAG, message = "Lifecycle resumed, syncing chat feed", type = TraceType.Process)
                if (inLaunchSync()) {
                    // The launch's first foreground: no gap since the launch sync began, so it
                    // is joined and the heads it reads are kept.
                    syncFeeds()
                    scope.launch { lobbyUpdates.reload() }
                } else {
                    resync(ChatSyncTrigger.Resume)
                }
                eventStreamDelegate.open()
                eventStreamDelegate.startHeartbeat { resync(ChatSyncTrigger.Reconnect) }
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        foregrounded.value = false
        // Ends the watch even if the active chat were left set: a watch never spans a background.
        stateHolder.billGate.setForeground(false)
        backgroundedActiveChat = stateHolder.current.activeChat
        messagingDelegate.setActiveChatId(null)
        eventStreamDelegate.stopHeartbeat()
        eventStreamDelegate.close()
        // The stream is about to stop carrying events, so no head heard so far stays current.
        stateHolder.heads.clear()
        reactionsDelegate.forgetCarried()
    }

    // endregion

    // region ChatCoordinator

    private val caughtUp = MutableSharedFlow<ChatId>(extraBufferCapacity = 16)

    override fun transcriptCatchUps(): Flow<ChatId> = caughtUp

    override suspend fun loadMessages(chatId: ChatId) {
        if (messagingDelegate.cursor(chatId) <= 0) newestPage(chatId) else deltaToHead(chatId, join = false)
    }

    override suspend fun syncChat(chatId: ChatId, trigger: ChatSyncTrigger, onPlanned: (ChatSyncPlan) -> Unit) {
        val plan = planChatSync(trigger, cursor = messagingDelegate.cursor(chatId), feedHead = heldHead(chatId))
        trace(tag = TAG, message = "Sync $chatId on $trigger: ${plan.call}", type = TraceType.Process)
        onPlanned(plan)
        // A plan that asks for reactions again lets them through for what a newest page carried.
        if (plan.refreshReactions) reactionsDelegate.forgetCarried(chatId)
        when (plan.call) {
            ChatMessageCall.None -> caughtUp.tryEmit(chatId)
            // An open or a resume joins a delta in flight; a reconnect follows a gap that one
            // may have started before.
            is ChatMessageCall.Delta -> {
                val reached = deltaToHead(chatId, join = trigger != ChatSyncTrigger.Reconnect)
                if (reached && trigger == ChatSyncTrigger.Reconnect) {
                    // Written and stored: what a payment sent while the stream was down left behind
                    // may earn its bill. Open and resume never do.
                    billRecoveredAfterFeed(chatId)
                    refreshNewestReactions(chatId)
                }
            }
            ChatMessageCall.NewestPage -> {
                val stored = newestPage(chatId)
                if (stored && trigger == ChatSyncTrigger.Reconnect) billRecoveredAfterFeed(chatId)
            }
        }
    }

    /**
     * Offers the recovery bill once the feed refresh the same reconnect started has written too.
     * The feed carries each chat's newest message and lands it in its own transaction, alongside
     * the delta; a scan that ran between the two writes would bill an older payment while the
     * newest sat in the transcript unbilled. Bounded, so a feed that never answers costs the offer
     * [FEED_RECOVERY_WAIT], not the bill.
     */
    private suspend fun billRecoveredAfterFeed(chatId: ChatId) {
        withTimeoutOrNull(FEED_RECOVERY_WAIT) { feedSyncJob?.join() }
        eventStreamDelegate.billRecovered(chatId)
    }

    /**
     * The head [planChatSync] may trust for [chatId]: none while the stream is down, since events
     * since are not heard, and none for an archived chat, whose events the stream may not carry.
     */
    private fun heldHead(chatId: ChatId): Long? {
        if (!eventStreamDelegate.isStreamActive) return null
        if (chatId in stateHolder.current.archived) return null
        return stateHolder.heads[chatId]
    }

    /** @return whether the page was stored. */
    private suspend fun newestPage(chatId: ChatId): Boolean {
        // Marked before the store, since the store's change notification is what asks for the
        // reactions of messages that just landed, and this page carried them.
        val stored = messagingDelegate.loadNewestPage(chatId) { ids -> reactionsDelegate.markCarried(chatId, ids) }
        if (stored) caughtUp.tryEmit(chatId)
        return stored
    }

    /**
     * @param join whether a delta already in flight for [chatId] is enough, rather than one more
     *   after it.
     * @return whether the delta reached the server's head.
     */
    private suspend fun deltaToHead(chatId: ChatId, join: Boolean): Boolean {
        val reached = if (join) eventStreamDelegate.joinDeltaSync(chatId) else eventStreamDelegate.performDeltaSync(chatId)
        if (reached) caughtUp.tryEmit(chatId)
        return reached
    }

    /** A feed's catch-up to [head]: a delta in flight that reaches it is enough. */
    private suspend fun catchUpTo(chatId: ChatId, head: Long) {
        if (eventStreamDelegate.deltaSyncTo(chatId, head)) caughtUp.tryEmit(chatId)
    }

    /**
     * A reconnect has no screen asking for the chat's newest reactions (a resume does, as the
     * transcript comes back on screen), and the stream did not carry the ones added while it was
     * down. An open from the chat list asks the same before its screen exists.
     */
    override suspend fun refreshNewestReactions(chatId: ChatId) {
        val ids = messagingDelegate.newestMessageIds(chatId, RECONNECT_REACTION_WINDOW)
        if (ids.isNotEmpty()) reactionsDelegate.refreshReactions(chatId, ids)
    }

    /**
     * Overrides the [FeedOperations] delegation, which would otherwise refresh the DM half alone.
     *
     * The callers — a chat push, a contact payment, a tip payment — are asking for the
     * conversation list, and none of them know which half a chat belongs to.
     */
    override fun refreshFeed() {
        // A push says the server has something new: join a sync in flight, but queue one trailing
        // run behind it, since that sync may have fetched before the change. Coalesced.
        syncFeeds(fresh = true)
    }

    /**
     * Overrides the [FeedOperations] delegation to drop the chat's draft when it is being hidden.
     *
     * Blocking someone is the caller here, and it removes the composer along with the reason to
     * keep what was half-typed into it. Unhiding does not put a draft back — there is nothing to
     * put back — so only the hiding direction clears.
     */
    override suspend fun setChatHidden(chatId: ChatId, hidden: Boolean) {
        feedDelegate.setChatHidden(chatId, hidden)
        if (hidden) draftStore.clear(chatId)
    }

    /**
     * Overrides the [GroupOperations] delegation to drop the group's draft once leaving succeeds.
     *
     * Only on success: a failed leave leaves you in the group with the composer still there, and
     * the draft is what it was.
     */
    override suspend fun leave(chatId: ChatId): Result<Unit> =
        groupFeedDelegate.leave(chatId).onSuccess {
            draftStore.clear(chatId)
            // The archive goes with the membership, in GroupFeedDelegate: the server clears it on
            // leave and on removal alike. The unread mark is local, so it is cleared here.
            markedUnreadStore.clear(chatId)
            // The stored requests went with the membership change; this is the in-memory copy.
            // A removal or remote leave has no path here, and its cards stay until the session ends.
            paymentRequests?.forget(chatId)
        }

    /**
     * Fetches both halves of the conversation list.
     *
     * The list is two feeds behind one surface: [FeedSyncDelegate] fetches `CONTACT_DM` and
     * `TIP_DM`, and a group's row comes from [GroupFeedDelegate] alone. Every trigger that
     * re-syncs means "the list may be stale", which is never true of only one half, so pairing
     * them is this class's job rather than something each trigger site remembers.
     *
     * Both are launch-and-return, and the delegates hold separate jobs, so the two fetches
     * overlap rather than queue. A group feed that fails is traced and dropped by
     * [GroupFeedDelegate.performGroupFeedSync]; it cannot take the DM list down with it.
     */
    /**
     * For a stream coming back after a gap: what it missed is not replayed, so the feeds and the
     * hosted lobbies are fetched again. A lobby's LobbyUpdates arrive only on the stream.
     */
    private fun resync(trigger: ChatSyncTrigger) {
        // No head heard before the gap is known to be current. Fresh, since a feed read in flight
        // started before the clear and now records nothing.
        stateHolder.heads.clear()
        reactionsDelegate.forgetCarried()
        syncFeeds(fresh = true)
        scope.launch { lobbyUpdates.reload() }
        stateHolder.current.activeChat?.let { chatId -> scope.launch { syncChat(chatId, trigger) } }
    }

    private fun syncFeeds(fresh: Boolean = false) {
        if (feedSyncJob?.isActive == true) {
            // Shared with the one in flight, so a foreground, a reconnect or a heartbeat landing
            // mid-launch does not cancel and restart the fetch the list is waiting on. `fresh`
            // is for a trigger that says the server has something this fetch may have missed.
            if (fresh) feedSyncRerun = true
            return
        }
        feedSyncJob = scope.launch {
            do {
                feedSyncRerun = false
                reconcileFeeds()
            } while (feedSyncRerun)
        }
    }

    /**
     * Fetches the DM and group feeds concurrently and lands them in one transaction, so the list
     * rebuilds once instead of once per feed. A feed that is slow past [FEED_PAIR_WAIT] does not
     * hold the other back: the one in hand is written, and the slow one follows when it arrives.
     */
    private suspend fun reconcileFeeds() = coroutineScope {
        // Before the fetch: a clear that lands while it runs makes the heads it reads unheld.
        val headGeneration = stateHolder.heads.currentGeneration
        val dm = async { feedDelegate.fetchFeed() }
        val groups = async { groupFeedDelegate.fetchGroupFeed() }
        withTimeoutOrNull(FEED_PAIR_WAIT) {
            dm.await()
            groups.await()
        }

        var dmChats: List<ChatMetadata>? = null
        var groupChats: List<ChatMetadata>? = null
        if (dm.isCompleted) {
            dm.await().onSuccess { dmChats = it }.onFailure { feedDelegate.onFeedFailed(it) }
        }
        if (groups.isCompleted) groupChats = groups.await()
        val first = (dmChats.orEmpty()) + (groupChats.orEmpty())
        // Written together even when one half is missing or empty; a failed half contributes
        // nothing and cannot take the other down.
        feedDelegate.writeFeed(first)
        dmChats?.let { feedDelegate.onFeedCommitted(it, headGeneration) }
        groupChats?.let { commitGroupFeed(it, headGeneration) }

        if (!dm.isCompleted) {
            dm.await().onSuccess {
                feedDelegate.writeFeed(it)
                feedDelegate.onFeedCommitted(it, headGeneration)
            }.onFailure { feedDelegate.onFeedFailed(it) }
        }
        if (!groups.isCompleted) {
            groups.await()?.let {
                feedDelegate.writeFeed(it)
                commitGroupFeed(it, headGeneration)
            }
        }

        if (archivedSnapshotPending && readArchivedSnapshot()) archivedSnapshotPending = false
        // After the archived read, so the first upload can skip what the server already holds.
        archiveStore.flush()
    }

    /** Holds each group's head, before the catch-up, so an open racing it sees the head. */
    private suspend fun commitGroupFeed(chats: List<ChatMetadata>, headGeneration: Long) {
        for (chat in chats) stateHolder.heads.record(chat.chatId, chat.latestEventSequence, headGeneration)
        groupFeedDelegate.requestCatchUp(chats)
    }

    /**
     * Set at sign-in, cleared once [readArchivedSnapshot] lands. The main list reads the inbox
     * alone, so this is how a chat archived on another device reaches this one's archive list.
     */
    @Volatile
    private var archivedSnapshotPending = false

    /**
     * Writes the archived DM and group feeds, each read to the last page, once per session. No
     * catch-up: the rows need their preview and unread count, not their transcript, and opening
     * the archive re-reads its groups with one.
     *
     * Whether each chat is archived is read off its viewer state, not off the folder it came
     * from: a server that ignores the folder answers with the inbox.
     *
     * @return whether both reads succeeded.
     */
    private suspend fun readArchivedSnapshot(): Boolean = coroutineScope {
        val dm = async { feedDelegate.fetchArchivedFeed() }
        val groups = async { groupFeedDelegate.fetchArchivedGroups() }
        val dmChats = dm.await().getOrNull()
        val groupChats = groups.await()
        feedDelegate.writeFeed(dmChats.orEmpty() + groupChats.orEmpty())
        dmChats != null && groupChats != null
    }

    /**
     * Re-reads the archived groups once the stream follows them, with a catch-up this time: the
     * stream replays nothing it did not carry, so this is how an archived group that moved while
     * unfollowed gets its missed window. Read to the last page, so a group past the first one
     * gets that window too.
     */
    private suspend fun readArchivedGroups() {
        val chats = groupFeedDelegate.fetchArchivedGroups() ?: return
        feedDelegate.writeFeed(chats)
        groupFeedDelegate.requestCatchUp(chats)
    }

    override suspend fun teardown() {
        eventStreamDelegate.stopHeartbeat()
        // Before the cleanup below: a login for this session runs on its caller's scope and checks
        // the session after each wait, so one that resumed during the cleanup found it current and
        // opened a stream for it.
        supervisorJob.cancel()
        eventStreamDelegate.close()
        feedSyncJob?.cancel()
        feedSyncJob = null
        launchSync = null
        followArchiveJob?.cancel()
        followArchiveJob = null
        feedDelegate.cancelJobs()
        groupFeedDelegate.cancelJobs()
        networkObserverJob?.cancel()
        stateHolder.reset()
        eventStreamDelegate.clearAll()
        reactionsDelegate.clearAll()
        lobbyUpdates.clear()
        lobbyAdmission.clearAll()
        rosterUpdates.clear()
        paymentRequests?.logout()
        hostInvites?.clear()
        cluster.value = null
        // Opened photos outlive the session in the image loader, which every account shares. This
        // touches disk; the session runs teardown on its IO scope.
        imageCache.clear()
        trace(tag = TAG, message = "teardown complete", type = TraceType.Process)
    }

    override suspend fun clearCache() {
        messagingDelegate.clear()
        // Drafts go with the cache rather than with the session. They outlive a logout for the
        // same reason the transcript does — the database is per-account, so the next login reopens
        // the same file — and account deletion is the one path that is meant to erase them.
        draftStore.clearAll()
        archiveStore.clearAll()
        markedUnreadStore.clearAll()
        paymentRequests?.clearStored()
        // Wrapped chat keys, stored per account like the rows above.
        groupKeyEnvelopes?.clear()
        trace(tag = TAG, message = "cache cleared", type = TraceType.Process)
    }

    // endregion

}
