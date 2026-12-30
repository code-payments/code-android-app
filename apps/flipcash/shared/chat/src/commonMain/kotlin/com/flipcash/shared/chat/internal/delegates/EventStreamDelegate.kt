package com.flipcash.shared.chat.internal.delegates

import com.flipcash.analytics.PeopleCounter
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.persistence.sources.ChatMemberDataSource
import com.flipcash.app.persistence.sources.ChatMessageDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.ChatMetadataDataSource.ViewerStateWrite
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.services.controllers.ChatMessagingController
import com.flipcash.services.controllers.EventStreamingController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMessage
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.ChatUpdate
import com.flipcash.services.models.chat.Emoji
import com.flipcash.services.models.chat.EmojiReaction
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.MetadataUpdate
import com.flipcash.services.models.chat.ReactionSummary
import com.flipcash.services.models.chat.ReactionUpdate
import com.flipcash.services.models.chat.Reactor
import com.flipcash.services.models.chat.LobbyUpdate
import com.flipcash.services.models.chat.RosterChange
import com.flipcash.shared.chat.reactions.ReactionState
import com.flipcash.services.models.GetDeltaError
import com.flipcash.shared.chat.ActiveTypist
import com.flipcash.shared.chat.ChatArchiveStore
import com.flipcash.shared.chat.EventSequenceTracker
import com.flipcash.shared.chat.EventStreamOperations
import com.flipcash.shared.chat.LiveCashArrival
import com.flipcash.shared.chat.LiveCashSink
import com.flipcash.services.controllers.BlobVerdictSink
import com.flipcash.shared.chat.media.PhotoArrivalSink
import com.flipcash.services.models.chat.toVerdict
import com.flipcash.shared.chat.media.mayHoldPhoto
import com.flipcash.shared.chat.alerts.ActorBoostTotals
import com.flipcash.shared.chat.alerts.ReactionActorProfiles
import com.flipcash.shared.chat.alerts.ReactionAlertEvent
import com.flipcash.shared.chat.alerts.ReactionAlertPolicy
import com.flipcash.shared.chat.PaymentRequestUpdateSink
import com.flipcash.shared.chat.alerts.ReactionAlertSink
import com.flipcash.shared.chat.internal.BillCandidate
import com.flipcash.shared.chat.internal.ChatStateHolder
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.internal.MentionPoolUpdates
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Manages the server-sent event stream and applies real-time [ChatUpdate]s to
 * local persistence and in-memory state.
 *
 * Responsibilities:
 * - **Message persistence** — resolves messages from `ChatUpdate.events`, then
 *   upserts to Room.
 * - **Gap-aware event sequencing** — uses [EventSequenceTracker] to maintain a
 *   contiguous frontier. Only the highest contiguous sequence is persisted; if a
 *   gap is detected, a timed [getDelta][performDeltaSync] backfill is scheduled.
 * - **Reaction overlays** — merges [ReactionUpdate]s into an in-memory
 *   `Map<ChatId, Map<Long, ReactionSummary>>` with last-writer-wins on
 *   `EmojiReaction.version`.
 * - **Typing indicators** — hands typing notifications to [TypingIndicatorTracker], which
 *   expires typists locally and maintains per-chat `Set<ActiveTypist>` in [ChatStateHolder].
 * - **Eager balance update** — credits incoming cash messages to [TokenCoordinator]
 *   before the server balance refresh arrives.
 * - **Heartbeat** — periodically checks stream liveness and reconnects if dead.
 *
 * **Cross-delegate communication:** Emits [Event.SyncFeedRequested] when a message
 * arrives for an unknown chat, and [Event.LoadMessages] when a delta reset requires
 * a full message re-fetch. [RealChatCoordinator] routes these.
 *
 * Requires [initialize] with a [CoroutineScope] before any work can be launched.
 *
 * @see com.flipcash.shared.chat.internal.RealChatCoordinator
 * @see EventSequenceTracker
 */
@Singleton
class EventStreamDelegate @Inject constructor(
    private val eventStreamingController: EventStreamingController,
    private val messagingController: ChatMessagingController,
    private val metadataDataSource: ChatMetadataDataSource,
    private val messageDataSource: ChatMessageDataSource,
    private val memberDataSource: ChatMemberDataSource,
    private val tokenCoordinator: TokenCoordinator,
    private val userManager: UserManager,
    private val stateHolder: ChatStateHolder,
    private val analytics: FlipcashAnalytics,
    private val exchange: Exchange,
    private val mentionPool: MentionPoolUpdates = MentionPoolUpdates.None,
    private val reactionAlerts: ReactionAlertSink = ReactionAlertSink.None,
    private val actorProfiles: ReactionActorProfiles = ReactionActorProfiles.None,
    private val paymentRequestUpdates: PaymentRequestUpdateSink = PaymentRequestUpdateSink.None,
    private val liveCash: LiveCashSink = LiveCashSink.None,
    private val photoArrivals: PhotoArrivalSink = PhotoArrivalSink.None,
    private val archiveStore: ChatArchiveStore = ChatArchiveStore.None,
    private val blobVerdicts: BlobVerdictSink = BlobVerdictSink.None,
) : EventStreamOperations {


    companion object {
        private const val TAG = "EventStreamDelegate"
        private val GAP_FILL_DELAY = 2.seconds
        private val HEARTBEAT_INTERVAL = 30.seconds
        private val REOPEN_BACKOFF_BASE = 1.seconds
        private val RESUME_DEBOUNCE = 1.seconds

        /** How many caught-up messages are written per transaction; `GetDelta` sends at most 100 per batch. */
        internal const val DELTA_FLUSH_MESSAGES = 500

        /** Bounds a catch-up stream, which runs inline in the coordinator's event handling. */
        private val DELTA_SYNC_TIMEOUT = 60.seconds

        /**
         * How long following outlasts the last archive surface. Going from the Archived screen
         * into one of its groups stops the one before the other starts.
         */
        internal val FOLLOW_OFF_GRACE = 500.milliseconds

        /** How long a follow waits on its ack. A server older than FollowArchive never sends one. */
        internal val FOLLOW_ACK_TIMEOUT = 5.seconds
    }

    sealed interface Event {
        data object SyncFeedRequested : Event
        data class LoadMessages(val chatId: ChatId) : Event

        /**
         * [chatId]'s roster changed. Emitted rather than applied here: the roster is the group
         * delegate's, and this delegate has no business knowing what a membership means.
         */
        data class RosterChanged(val chatId: ChatId, val changes: List<RosterChange>) : Event

        /** [chatId]'s lobby changed. Sent only to the group's creator; unversioned. */
        data class LobbyChanged(val chatId: ChatId, val updates: List<LobbyUpdate>) : Event

        /**
         * The stream now follows the archive, or a follow went unanswered. It carried none of the
         * archived groups' events before and replays none, so they are read again.
         */
        data object ArchivedGroupsStale : Event
    }

    private val _events = Channel<Event>(Channel.UNLIMITED)
    val events: Flow<Event> = _events.receiveAsFlow()

    private val sequenceTracker = EventSequenceTracker()

    /** Fixes the account a request is made as. Only a test with no database puts its own here. */
    internal var pinAccount: (UserManager) -> RequestAccount? = RequestAccount.Companion::pin

    // One delta sync in flight per chat; see performDeltaSync.
    private val deltaSyncLock = Any()
    private val deltaSyncs = mutableMapOf<ChatId, Deferred<Boolean>>()
    private val deltaSyncReruns = mutableSetOf<ChatId>()
    private val deltaSyncTargets = mutableMapOf<ChatId, Long>()

    private var scope: CoroutineScope? = null
    private var eventStreamCollectJob: Job? = null
    // Its own job, so a blob update never waits behind a chat update's sync.
    private var blobUpdateCollectJob: Job? = null
    private var heartbeatJob: Job? = null
    private val typingTracker = TypingIndicatorTracker(stateHolder)

    /**
     * One [ReactionState] per message touched by a stream update, keyed by chat then message id.
     * Only [ReactionState.applyUpdate] is called here — server-confirmed state only. A coordinator
     * layer above this owns any pending taps, and merges its own [ReactionState] against what this
     * delegate persists rather than sharing an instance with it.
     */
    private val reactionStates: MutableMap<ChatId, MutableMap<Long, ReactionState>> = mutableMapOf()

    /** Each actor's last boost total per emoji, for the alert's delta ([ReactionAlertPolicy.boostDeltaCents]). */
    private val actorBoostTotals = ActorBoostTotals()

    /**
     * Gets or creates the message's [ReactionState], seeding a new one from Room. The state is
     * written back as a full summary, so an unseeded one would tombstone every stored emoji the
     * stream hasn't mentioned this session, at the stored version, where a later summary at that
     * same version can't bring it back.
     */
    private suspend fun reactionState(chatId: ChatId, messageId: Long): ReactionState {
        val chatStates = reactionStates.getOrPut(chatId) { mutableMapOf() }
        return chatStates[messageId] ?: ReactionState().also { fresh ->
            messageDataSource.getMessage(chatId, messageId)?.reactions?.let { summary ->
                fresh.applySummary(
                    summary.reactions.map { reaction ->
                        ReactionState.SummaryEntry(
                            emoji = reaction.emoji.value,
                            count = reaction.count,
                            selfReacted = reaction.selfReactor != null,
                            version = reaction.version,
                            selfReactedAt = reaction.selfReactor?.reactedAt,
                            boost = reaction.boostCents,
                            selfBoost = reaction.selfReactor?.boostCents ?: 0,
                        )
                    },
                )
            }
            chatStates[messageId] = fresh
        }
    }

    // region EventStreamOperations

    override fun observeTypingIndicators(chatId: ChatId): Flow<Set<ActiveTypist>> {
        return stateHolder.state.map { it.typingIndicators[chatId] ?: emptySet() }
    }

    override fun observeReactions(chatId: ChatId, messageId: Long): Flow<ReactionSummary?> {
        return stateHolder.state.map { it.reactionOverlays[chatId]?.get(messageId) }
            .distinctUntilChanged()
    }

    // endregion

    // region Internal

    /**
     * Increments the per-user received counters for one inbound message.
     *
     * A tip is also a message, so a tip increments both counters — `Messages
     * Received` is a total, not a non-tip remainder.
     */
    private fun countReceipt(msg: ChatMessage) {
        analytics.increment(PeopleCounter.MESSAGES)

        val tip = msg.content
            .filterIsInstance<MessageContent.Cash>()
            .firstOrNull { it.action == MessageContent.Cash.Action.TIPPED }
            ?: return

        analytics.increment(PeopleCounter.TIPS)

        // Chat cash arrives in the SENDER's native currency. With no cached rate
        // we count the tip but skip its value: an understated total is
        // recoverable, a wrong one is permanent and unattributable.
        val usd = exchange.rateToUsd(tip.amount.currencyCode)
            ?.let { tip.amount.convertingTo(it) }
            ?: return

        analytics.increment(PeopleCounter.TIPS_VALUE, usd.decimalValue)
    }

    internal fun initialize(scope: CoroutineScope) {
        this.scope = scope
        typingTracker.initialize(scope)
        // Every ping feeds the gate's server-time estimate, and the first ping of a watch that
        // started before any ping anchors it. The controller calls this under its lock, so the
        // gate only records a number.
        eventStreamingController.pingListener = { serverTimeMs -> stateHolder.billGate.onPing(serverTimeMs) }
    }

    internal fun open() {
        val scope = scope ?: return
        if (eventStreamingController.isConnected) {
            trace(tag = TAG, message = "Event stream already connected, skipping open", type = TraceType.Process)
            ensureCollector(scope)
            return
        }

        eventStreamingController.open(scope)
        ensureCollector(scope)
    }

    internal fun close() {
        eventStreamCollectJob?.cancel()
        eventStreamCollectJob = null
        blobUpdateCollectJob?.cancel()
        blobUpdateCollectJob = null
        eventStreamingController.close()
    }

    /**
     * Supervises the stream: whenever it is found down, syncs the feed and reopens it.
     *
     * Each pass waits for whichever comes first, a [HEARTBEAT_INTERVAL] tick or
     * [EventStreamingController.streamFailures] reporting a stream that ended with nothing
     * retrying it. The failure signal is what keeps such a stream from costing a whole interval:
     * a status outside the reconnect loop's retryable set, or a ping timeout, is never retried by
     * the loop, and the tick was the only thing that noticed.
     *
     * Reopening backs off from the second consecutive attempt on, so a stream that fails as soon
     * as it opens cannot spin the loop. The backoff tops out at [HEARTBEAT_INTERVAL], which is
     * where every failure used to wait.
     *
     * A stream the reconnect loop brings back on its own ([EventStreamingController.streamResumes])
     * is up again by the next tick, so the tick never syncs it; [onReconnect] runs for it here
     * instead. Resumes within [RESUME_DEBOUNCE] of each other sync once.
     */
    @OptIn(FlowPreview::class)
    internal fun startHeartbeat(onReconnect: () -> Unit) {
        val scope = scope ?: return
        stopHeartbeat()
        heartbeatJob = scope.launch {
            launch {
                eventStreamingController.streamResumes
                    // At once rather than after the debounce: the stream is live again, so a
                    // head heard before the gap would be trusted while the resync waits.
                    .onEach { stateHolder.heads.clear() }
                    .debounce(RESUME_DEBOUNCE)
                    .collect {
                        trace(tag = TAG, message = "Event stream resumed, syncing feed", type = TraceType.Process)
                        onReconnect()
                    }
            }

            var consecutiveReopens = 0

            while (true) {
                // A failures flow that completes means no signal is coming, not that one just
                // arrived — waiting out the tick keeps this a supervisor rather than a spin.
                val failed = withTimeoutOrNull(HEARTBEAT_INTERVAL) {
                    eventStreamingController.streamFailures.firstOrNull() ?: awaitCancellation()
                } != null

                // Only the failure-driven wake can arrive back to back; the tick already spaces
                // itself out. Liveness is read after the wait, so a stream another trigger
                // reopened in the meantime is left alone.
                if (failed) delay(reopenBackoff(consecutiveReopens))

                if (eventStreamingController.isStreamActive) {
                    consecutiveReopens = 0
                    continue
                }
                consecutiveReopens++

                trace(tag = TAG, message = "Event stream down, syncing feed and reconnecting", type = TraceType.Process)
                onReconnect()
                eventStreamingController.close()
                open()
            }
        }
    }

    private fun reopenBackoff(consecutiveReopens: Int): Duration = when {
        consecutiveReopens <= 0 -> Duration.ZERO
        else -> (REOPEN_BACKOFF_BASE * (1 shl (consecutiveReopens - 1).coerceAtMost(5)))
            .coerceAtMost(HEARTBEAT_INTERVAL)
    }

    internal fun stopHeartbeat() {
        heartbeatJob?.cancel()
        heartbeatJob = null
    }

    /**
     * Backfills a chat from its applied cursor onward.
     *
     * The cursor is read from `chat_metadata`, which holds what the client has actually applied:
     * nothing writes the server's head there — a feed sync refreshes only the server-owned columns
     * (`ChatMetadataDao.upsert`), and the mapper drops the head on the way in.
     *
     * `GetDelta` streams the catch-up as batches of at most 100 messages, and only the completed
     * stream reaches the head (`latest_sequence`). Batches are buffered and written
     * [DELTA_FLUSH_MESSAGES] at a time, each write followed by the checkpoint it reached, so a long
     * catch-up costs observers a few invalidations rather than one per batch. A stream that fails,
     * drops or times out keeps what it delivered, and the next sync resumes from that checkpoint.
     *
     * Unarchive, gap fill, a reconnect, `loadMessages` and the archived-group catch-up each call
     * this on their own coroutine, so one chat has at most one sync in flight and callers wait for it. A call that
     * lands mid-sync gets one more sync after it, from the cursor it reached, because the one in
     * flight read its cursor before that call. The sync runs on the delegate's scope, so a caller
     * that is cancelled, such as a rescheduled gap fill, stops waiting without cancelling the
     * `GetDelta` the others share.
     */
    internal suspend fun performDeltaSync(chatId: ChatId): Boolean = sharedDeltaSync(chatId, rerun = true)

    /**
     * [performDeltaSync] for the chat on screen, except that a sync already in flight is joined
     * without one more after it: it reaches the head the server held when it asked, and anything
     * newer arrives on the stream. Opening a chat while its feed catch-up runs makes one GetDelta.
     *
     * @return whether the sync reached the server's head.
     */
    internal suspend fun joinDeltaSync(chatId: ChatId): Boolean = sharedDeltaSync(chatId, rerun = false)

    /**
     * [performDeltaSync] for a feed's catch-up, which knows the [head] it has to reach. A sync
     * already in flight is joined, and one more runs after it only when it stops short of [head].
     * A feed landing while an open's GetDelta runs makes no second GetDelta for the same window.
     *
     * @return whether the sync reached the server's head.
     */
    internal suspend fun deltaSyncTo(chatId: ChatId, head: Long): Boolean =
        sharedDeltaSync(chatId, rerun = false, head = head)

    /** Whether the stream is up, so a head it raised is current. */
    internal val isStreamActive: Boolean
        get() = eventStreamingController.isStreamActive

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun sharedDeltaSync(chatId: ChatId, rerun: Boolean, head: Long? = null): Boolean {
        // Before initialize there is no scope to share a sync on.
        val scope = scope ?: return deltaSync(chatId).reachedHead
        val run = synchronized(deltaSyncLock) {
            deltaSyncs[chatId]?.also {
                if (rerun) deltaSyncReruns += chatId
                // Only a sync already in flight gets a target: a new one reads its cursor now.
                if (head != null) deltaSyncTargets[chatId] = maxOf(head, deltaSyncTargets[chatId] ?: head)
            } ?: scope.async(start = CoroutineStart.LAZY) { deltaSyncLoop(chatId) }
                .also { deltaSyncs[chatId] = it }
        }
        run.start()
        // Joined, not awaited: a sync cancelled by [clearAll] or failed is a sync that did not
        // reach the head, not an error for every caller sharing it.
        run.join()
        return run.getCompletionExceptionOrNull() == null && run.getCompleted()
    }

    private suspend fun deltaSyncLoop(chatId: ChatId): Boolean {
        val self = currentCoroutineContext()[Job]
        try {
            while (true) {
                synchronized(deltaSyncLock) { deltaSyncReruns -= chatId }
                val outcome = deltaSync(chatId)
                // Checked and released in one step, so a call that lands after this either
                // triggers the rerun or starts a sync of its own.
                val again = synchronized(deltaSyncLock) {
                    val short = deltaSyncTargets.remove(chatId)?.let { outcome.cursor < it } ?: false
                    (!outcome.declined && (short || chatId in deltaSyncReruns)).also { if (!it) deltaSyncs.remove(chatId) }
                }
                if (!again) return outcome.reachedHead
            }
        } finally {
            synchronized(deltaSyncLock) {
                if (deltaSyncs[chatId] === self) {
                    deltaSyncs.remove(chatId)
                    deltaSyncReruns -= chatId
                    deltaSyncTargets -= chatId
                }
            }
        }
    }

    /**
     * @property reachedHead whether the sync reached the server's head.
     * @property cursor the applied cursor the sync left: the head when it got there, else the
     *   last checkpoint it wrote.
     * @property declined whether the sync never asked: the account signing in has no database open
     *   yet. Asking again at once would find the same, so it is left to the next sync.
     */
    private class DeltaSyncOutcome(val reachedHead: Boolean, val cursor: Long, val declined: Boolean = false)

    private suspend fun deltaSync(chatId: ChatId): DeltaSyncOutcome {
        // Before the read: a clear that lands while this runs makes the head it reaches unheld.
        val headGeneration = stateHolder.heads.currentGeneration
        // The account that signs the request, and its database. Every read and write below goes
        // there or nowhere: a sync shared from a payment's settlement can outlive the login, and
        // its answer must not be stored for the account that signed in next.
        val account = pinAccount(userManager) ?: return declinedDeltaSync(chatId)
        val afterSequence = metadataDataSource.getLatestEventSequence(chatId, account.store)
        // The read suspended: the request signs as whoever is signed in as it leaves.
        if (!account.holds()) return droppedDeltaSync(chatId, afterSequence)
        trace(tag = TAG, message = "Delta sync for $chatId from sequence $afterSequence", type = TraceType.Process)

        val buffered = mutableListOf<ChatMessage>()
        var checkpoint = afterSequence
        var head: Long? = null
        var applied = 0
        var failure: Throwable? = null

        // One write that only moves forward: the cursor, and the newest message only when it is
        // newer than the stored one. See ChatMetadataDao.applyCatchUp.
        suspend fun flush(cursor: Long) {
            if (!account.holds()) {
                buffered.clear()
                return
            }
            val store = account.store
            if (buffered.isNotEmpty()) messageDataSource.upsert(chatId, buffered.toList(), store)
            metadataDataSource.applyCatchUp(
                chatId,
                if (cursor > afterSequence) cursor else 0L,
                buffered.maxByOrNull { it.messageId },
                store,
            )
            applied += buffered.size
            buffered.clear()
        }

        val completed = try {
            withTimeoutOrNull(DELTA_SYNC_TIMEOUT) {
                messagingController.getDelta(chatId, afterSequence)
                    .transformWhile { result ->
                        result.onSuccess { emit(it) }.onFailure { failure = it }
                        result.isSuccess
                    }
                    .collect { delta ->
                        buffered += delta.messages
                        checkpoint = maxOf(checkpoint, delta.checkpointSequence)
                        head = delta.latestSequence
                        if (buffered.size >= DELTA_FLUSH_MESSAGES) flush(checkpoint)
                    }
                true
            } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            trace(tag = TAG, message = "Delta sync exception for $chatId: ${e.message}", type = TraceType.Error)
            false
        }

        val latest = head
        if (completed && failure == null && latest != null) {
            val reached = maxOf(latest, checkpoint)
            flush(reached)
            if (!account.holds()) return droppedDeltaSync(chatId, afterSequence)
            sequenceTracker.resetTo(chatId, latest)
            stateHolder.heads.record(chatId, latest, headGeneration)
            trace(tag = TAG, message = "Delta sync complete: $applied messages, sequence $latest", type = TraceType.Process)
            return DeltaSyncOutcome(reachedHead = true, cursor = reached)
        }

        // Every batch received before the stream stopped was whole; keep them, and resume from
        // their checkpoint rather than the head they never reached.
        flush(checkpoint)
        if (!account.holds()) return droppedDeltaSync(chatId, afterSequence)
        val error = failure
        when {
            error is GetDeltaError.ResetRequired -> {
                trace(tag = TAG, message = "Delta sync reset required for $chatId, falling back to full load", type = TraceType.Process)
                sequenceTracker.clear(chatId)
                _events.send(Event.LoadMessages(chatId))
            }
            error != null ->
                trace(tag = TAG, message = "Delta sync failed for $chatId: ${error.message}", type = TraceType.Error)
            completed ->
                trace(tag = TAG, message = "Delta sync for $chatId ended without a response", type = TraceType.Error)
            else ->
                trace(tag = TAG, message = "Delta sync for $chatId stopped at sequence $checkpoint after $applied messages", type = TraceType.Error)
        }
        return DeltaSyncOutcome(reachedHead = false, cursor = checkpoint)
    }

    /**
     * A sync whose database was replaced while it ran. What it could not store is dropped, and the
     * head it reached is not recorded: the trackers belong to the account signed in now. The
     * account that asked still holds [afterSequence] and asks from it again.
     */
    private fun droppedDeltaSync(chatId: ChatId, afterSequence: Long): DeltaSyncOutcome {
        trace(tag = TAG, message = "Delta sync for $chatId dropped: its account's database was replaced", type = TraceType.Process)
        return DeltaSyncOutcome(reachedHead = false, cursor = afterSequence)
    }

    /** A sync that was never made: the signed-in account has no open database to keep its answer in. */
    private fun declinedDeltaSync(chatId: ChatId): DeltaSyncOutcome {
        trace(tag = TAG, message = "Delta sync for $chatId not made: its account's database is not open", type = TraceType.Process)
        return DeltaSyncOutcome(reachedHead = false, cursor = 0L, declined = true)
    }

    internal fun clearAll() {
        actorBoostTotals.clear()
        synchronized(deltaSyncLock) {
            deltaSyncs.values.forEach { it.cancel() }
            deltaSyncs.clear()
            deltaSyncReruns.clear()
        }
        sequenceTracker.clearAll()
        reactionStates.clear()
        typingTracker.clear()
        // The controller holds the follow across streams; the next account starts not following.
        archiveVisible.value = false
        eventStreamingController.setFollowArchive(false)
        // Updates this account's stream queued that its collector never took. Teardown has closed
        // the stream by now, so nothing refills the queue; left there, the next account's
        // collector would apply them to the next account's database.
        eventStreamingController.discardPendingUpdates()
    }

    private val archiveVisible = MutableStateFlow(false)

    override fun setArchiveVisible(visible: Boolean) {
        archiveVisible.value = visible
    }

    /**
     * Follows the archive while the Archived screen or an archived group's conversation is on
     * screen, and stops once neither is. Runs until cancelled.
     *
     * Each follow is answered by [Event.ArchivedGroupsStale] when its ack lands, again after
     * every reconnect that re-follows, or once after [FOLLOW_ACK_TIMEOUT] when nothing answers.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal suspend fun followArchiveWhileVisible() {
        combine(archiveVisible, viewingArchivedGroup()) { screen, group -> screen || group }
            .distinctUntilChanged()
            .transformLatest { on ->
                if (!on) delay(FOLLOW_OFF_GRACE)
                emit(on)
            }
            .distinctUntilChanged()
            .collectLatest { on ->
                if (on) followArchive() else eventStreamingController.setFollowArchive(false)
            }
    }

    /**
     * Whether the open chat is an archived group, as this device has it: a write the server has
     * not answered counts, so archiving the open group follows before the answer lands.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun viewingArchivedGroup(): Flow<Boolean> =
        combine(
            stateHolder.state.map { it.activeChat }.distinctUntilChanged(),
            archiveStore.observeArchived(),
        ) { chatId, archived ->
            chatId?.takeIf { it in archived }
        }
            .distinctUntilChanged()
            .mapLatest { chatId -> chatId != null && metadataDataSource.getChatType(chatId) == ChatType.GROUP }

    private suspend fun followArchive(): Nothing = coroutineScope {
        val acked = CompletableDeferred<Unit>()
        // Listening before asking: an ack can land before setFollowArchive returns.
        launch(start = CoroutineStart.UNDISPATCHED) {
            eventStreamingController.followArchiveAcks
                .filter { following -> following }
                .collect {
                    acked.complete(Unit)
                    _events.send(Event.ArchivedGroupsStale)
                    catchUpOpenArchivedGroup()
                }
        }
        eventStreamingController.setFollowArchive(true)
        if (withTimeoutOrNull(FOLLOW_ACK_TIMEOUT) { acked.await() } == null) {
            trace(tag = TAG, message = "FollowArchive unanswered; reading the archive anyway", type = TraceType.Process)
            _events.send(Event.ArchivedGroupsStale)
        }
        awaitCancellation()
    }

    /**
     * Fetches what the open conversation missed, once a follow is confirmed: until then the
     * stream carried nothing for a group the server holds as archived. Only a conversation that
     * already holds a cursor; one without loads its newest page when it opens.
     */
    private suspend fun catchUpOpenArchivedGroup() {
        val chatId = stateHolder.state.value.activeChat ?: return
        if (metadataDataSource.archivedAt(chatId) == null) return
        if (metadataDataSource.getChatType(chatId) != ChatType.GROUP) return
        if (metadataDataSource.getLatestEventSequence(chatId) <= 0L) return
        scope?.launch { performDeltaSync(chatId) }
    }

    private fun ensureCollector(scope: CoroutineScope) {
        if (eventStreamCollectJob?.isActive != true) {
            eventStreamCollectJob = scope.launch {
                eventStreamingController.chatUpdates.collect { applyUpdate(it) }
            }
        }
        if (blobUpdateCollectJob?.isActive != true) {
            blobUpdateCollectJob = scope.launch {
                eventStreamingController.blobUpdates.collect { update ->
                    update.blobs.forEach { state ->
                        // A verdict carries the id and outcome only: the READY metadata's download
                        // URL expires and must not be kept.
                        try {
                            blobVerdicts.settled(state.toVerdict())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            trace(tag = TAG, message = "Blob verdict failed", error = e)
                        }
                    }
                }
            }
        }
    }

    // An update that lands after the follow was turned off is applied like any other: the OFF
    // reaches the server after the stream has sent a few more, and they are real events.
    private suspend fun applyUpdate(update: ChatUpdate) {
        val chatId = update.chatId

        // --- Resolve messages from the event log ---

        val resolvedMessages = update.events
            .flatMap { event -> event.mutations.map { it.message } }
            .sortedBy { it.eventSequence }
            .distinctBy { it.messageId }

        trace(
            tag = TAG,
            message = "applyUpdate: chatId=$chatId, messages=${resolvedMessages.size}, events=${update.events.size}, pointers=${update.pointerUpdates.size}, reactions=${update.reactionUpdates.size}, typing=${update.typingNotifications.size}",
            type = TraceType.Process,
        )

        // --- Persist to DB ---

        // The ids this write inserted: any other message had a row already, written by a push, a
        // feed refresh or a catch-up, which is what the receive bill's gate needs to know.
        var insertedIds = emptySet<Long>()
        val lastMsg = if (resolvedMessages.isNotEmpty()) {
            trace(tag = TAG, message = "Upserting ${resolvedMessages.size} messages for $chatId", type = TraceType.Process)
            insertedIds = messageDataSource.upsert(chatId, resolvedMessages)
            typingTracker.messageArrived(chatId, resolvedMessages.mapNotNull { it.senderId })
            mentionPool.onMessages(chatId, resolvedMessages.mapNotNull { m -> m.senderId?.let { it to m.timestamp } })
            resolvedMessages.maxByOrNull { it.messageId }
        } else null

        // Advance event sequence cursor — gap-aware
        if (update.events.isNotEmpty()) {
            val dbCursor = metadataDataSource.getLatestEventSequence(chatId)
            val incomingSequences = update.events.map { it.sequence }
            stateHolder.heads.raise(chatId, incomingSequences.max())
            val result = sequenceTracker.processSequences(chatId, dbCursor, incomingSequences)

            if (result.newContiguousSequence > dbCursor) {
                metadataDataSource.updateLatestEventSequence(chatId, result.newContiguousSequence)
            }

            if (result.hasGap) {
                scheduleGapFill(chatId)
            }
        }

        for (pointer in update.pointerUpdates) {
            memberDataSource.updatePointers(chatId, pointer)
        }

        // Process metadata updates before message-derived fields so that a
        // FullRefresh (which replaces the entire entity) doesn't overwrite
        // the lastActivity/lastMessageId set from the incoming message.
        for (metaUpdate in update.metadataUpdates) {
            when (metaUpdate) {
                is MetadataUpdate.FullRefresh -> {
                    metadataDataSource.upsert(metaUpdate.metadata)
                    // A group's members here are a page of its roster, so replacing would drop
                    // members the device holds from roster changes and message loads — and with
                    // them the names its previews and transcript show. Merge, as
                    // RosterStateHolder.refetch does; departures come through MemberLeft.
                    if (metaUpdate.metadata.type == ChatType.GROUP) {
                        memberDataSource.upsert(
                            metaUpdate.metadata.chatId,
                            metaUpdate.metadata.members,
                        )
                    } else {
                        memberDataSource.replaceMembers(
                            metaUpdate.metadata.chatId,
                            metaUpdate.metadata.members,
                        )
                    }
                    metaUpdate.metadata.lastMessage?.let { msg ->
                        messageDataSource.upsert(metaUpdate.metadata.chatId, listOf(msg))
                    }
                }
                is MetadataUpdate.LastActivityChanged -> {
                    metadataDataSource.updateLastActivity(
                        chatId,
                        metaUpdate.newLastActivity.toEpochMilliseconds(),
                    )
                }
                is MetadataUpdate.ViewerStateChanged -> {
                    // Convergent, like the roster and reaction overlays below: applied by version
                    // rather than in arrival order, because the stream does not order deliveries
                    // and a mute and the unmute after it can land either way round.
                    val write = metadataDataSource.updateViewerState(chatId, metaUpdate.viewerState)
                    // Unarchived, here or on another device: while archived, the stream carried
                    // none of the group's events unless it followed the archive, so the missed
                    // window is fetched. Read off the write that landed, so a stale state the gate
                    // dropped, or this device's own unarchive already applied, fetches nothing.
                    if (write == ViewerStateWrite.Unarchived &&
                        metadataDataSource.getChatType(chatId) == ChatType.GROUP
                    ) {
                        scope?.launch { performDeltaSync(chatId) }
                    }
                }
                is MetadataUpdate.TitleChanged -> {
                    // Best-effort, applied as received (unversioned, unlike the roster and
                    // viewer-state overlays above): a client that suspects a miss refetches via
                    // GetChat rather than waiting on a later update to correct it.
                    metadataDataSource.updateTitle(chatId, metaUpdate.newTitle)
                }
                is MetadataUpdate.DescriptionChanged -> {
                    // Same best-effort contract as TitleChanged above. Empty means cleared.
                    metadataDataSource.updateDescription(chatId, metaUpdate.newDescription)
                }
                is MetadataUpdate.PictureChanged -> {
                    // Same best-effort contract as TitleChanged above.
                    metadataDataSource.updatePicture(chatId, metaUpdate.newPicture)
                }
                is MetadataUpdate.CoverPictureChanged -> {
                    // Same best-effort contract as TitleChanged above. Replaces the cached cover.
                    metadataDataSource.updateCoverPicture(chatId, metaUpdate.newCoverPicture)
                }
                is MetadataUpdate.RulesChanged -> {
                    // Same best-effort contract as TitleChanged above. The wire carries the full
                    // replacement rules, so they overwrite the cached ones.
                    metadataDataSource.updateRules(chatId, metaUpdate.newRules)
                }
                is MetadataUpdate.PinsChanged -> {
                    // Convergent like the roster: applied only when strictly newer than the held
                    // summary, so a replayed or reordered event cannot roll the pins back.
                    metadataDataSource.updatePinSummary(chatId, metaUpdate.summary)
                }
            }
        }

        // Update lastMessageId and lastActivity AFTER metadata updates so that
        // incoming message timestamps always take precedence over a potentially
        // stale FullRefresh.
        // One write, forward-only: a message that is not newer than the stored one changes nothing.
        lastMsg?.let { msg -> metadataDataSource.applyCatchUp(chatId, 0L, msg) }

        // --- Roster changes ---

        // Convergent like the reaction overlay below, and unlike the event log above: applied by
        // version rather than gap-filled by sequence. Routed out because the version arbitration
        // and the membership writes both live on the group side.
        if (update.rosterUpdates.isNotEmpty()) {
            _events.send(Event.RosterChanged(chatId, update.rosterUpdates))
        }

        // --- Lobby changes ---

        // Best effort and unsequenced like the roster above: the store applies them by version, and
        // refetches (off this path) any request whose update it missed or couldn't apply.
        if (update.paymentRequestUpdates.isNotEmpty()) {
            val stale = paymentRequestUpdates.onUpdates(update.paymentRequestUpdates)
            if (stale.isNotEmpty()) {
                scope?.launch { stale.forEach { paymentRequestUpdates.refetch(it) } }
            }
        }

        if (update.lobbyUpdates.isNotEmpty()) {
            _events.send(Event.LobbyChanged(chatId, update.lobbyUpdates))
        }

        // --- Process reaction updates ---

        if (update.reactionUpdates.isNotEmpty()) {
            val touchedMessageIds = mutableSetOf<Long>()
            for (reactionUpdate in update.reactionUpdates) {
                alertFor(chatId, reactionUpdate)
                reactionState(chatId, reactionUpdate.messageId).applyUpdate(
                    emoji = reactionUpdate.emoji.value,
                    actorIsSelf = reactionUpdate.actor == userManager.accountId,
                    // BOOSTED means the reaction still stands (boosts are permanent), so only REMOVED clears it.
                    added = reactionUpdate.action != ReactionUpdate.Action.REMOVED,
                    count = reactionUpdate.count,
                    version = reactionUpdate.version,
                    reactedAt = reactionUpdate.reactedAt,
                    boost = reactionUpdate.boostCents,
                    actorBoost = reactionUpdate.actorBoostCents,
                )
                touchedMessageIds.add(reactionUpdate.messageId)
            }

            val selfId = userManager.accountId
            val summaries = touchedMessageIds.associateWith { messageId ->
                reactionState(chatId, messageId).toReactionSummary(messageId, selfId)
            }

            stateHolder.update { state ->
                val chatOverlays = (state.reactionOverlays[chatId] ?: emptyMap()) + summaries
                state.copy(reactionOverlays = state.reactionOverlays + (chatId to chatOverlays))
            }

            for ((messageId, summary) in summaries) {
                messageDataSource.mergeReactions(chatId, messageId, summary)
            }
        }

        // --- Eagerly update token balance + count receipts for analytics ---

        val selfId = userManager.accountId
        val countedThrough = metadataDataSource.getAnalyticsCountedThrough(chatId)
        var highestCounted = countedThrough

        for (msg in resolvedMessages) {
            // Decided for every live message of every chat, including the viewer's own, so each is
            // decided once (the gate bills only the watched chat but marks every chat's as seen).
            // This is not the analytics watermark below: that guards people.increment and is
            // neither read nor moved by the bill.
            var bills = stateHolder.billGate.live(
                chatId = chatId,
                message = BillCandidate(
                    messageId = msg.messageId,
                    timestampMs = msg.timestamp.toEpochMilliseconds(),
                    billable = msg.isBillableFor(selfId),
                ),
                storedBefore = msg.messageId !in insertedIds,
            )
            if (msg.senderId == selfId) continue
            for (content in msg.content) {
                if (content is MessageContent.Cash) {
                    val share = content.receivedBy(selfId)
                    share?.let { tokenCoordinator.add(content.mint, it) }
                    // After the credit, so a bill opened for this payment has the balance behind it.
                    // The gate has said whether this message bills; delta sync and gap fill offer
                    // through billRecovered, and paging and the other writers never offer.
                    if (bills && share != null) {
                        bills = false
                        liveCash.offer(LiveCashArrival(chatId, msg.messageId, msg.senderId, content))
                    }
                }
            }

            // people.increment is cumulative and has no message identity, so a
            // replay would inflate the counter permanently. The watermark is the
            // only thing standing between gap fill and a corrupted profile.
            if (msg.messageId <= countedThrough) continue
            // Past the watermark, so only a message that is new to this device. The prefetch reads
            // the stored row, which the upsert above has opened if it was sealed.
            if (mayHoldPhoto(msg.content)) photoArrivals.arrived(chatId, msg.messageId)
            countReceipt(msg)
            highestCounted = maxOf(highestCounted, msg.messageId)
        }

        if (highestCounted > countedThrough) {
            metadataDataSource.advanceAnalyticsCountedThrough(chatId, highestCounted)
        }

        // --- Unknown chat → full feed sync ---

        if (lastMsg != null) {
            if (!metadataDataSource.exists(chatId)) {
                _events.send(Event.SyncFeedRequested)
            }
        }

        // --- Typing indicators ---

        if (update.typingNotifications.isNotEmpty()) {
            typingTracker.apply(chatId, update.typingNotifications, selfId = userManager.accountId)
        }
    }

    /**
     * [ReactionState.summaryEntries] as a [ReactionSummary] — the shape [observeReactions] exposes
     * and [ChatMessageDataSource.mergeReactions] persists. The reducer tracks only whether the
     * viewer reacted, not the full [Reactor] the wire type wants for `selfReactor`, so that field
     * is rebuilt here from [selfId]; a stream update carries no sample reactors at all (those come
     * from the reactors sheet's own paged fetch), so [EmojiReaction.sampleReactors] is always empty
     * for a summary built this way.
     */
    private fun ReactionState.toReactionSummary(messageId: Long, selfId: ID?): ReactionSummary =
        ReactionSummary(
            messageId = messageId,
            reactions = summaryEntries.map { entry ->
                EmojiReaction(
                    emoji = Emoji(entry.emoji),
                    count = entry.count,
                    selfReactor = if (entry.selfReacted && selfId != null) {
                        Reactor(
                            userId = selfId,
                            reactedAt = entry.selfReactedAt ?: Clock.System.now(),
                            version = entry.version,
                            boostCents = entry.selfBoost,
                        )
                    } else null,
                    sampleReactors = emptyList(),
                    version = entry.version,
                    boostCents = entry.boost,
                )
            },
        )

    /**
     * Offers a receive bill for payments a recovery catch-up (reconnect or gap fill) delivered while
     * the chat was being watched. Called once the catch-up has finished writing, so the stored
     * rows, which carry the batch's copy of each message, are the whole picture. Does nothing
     * unless a watch with an anchor is running on [chatId]. Open and resume catch-ups never call it.
     *
     * Unlike the live path this does not credit the balance first; a catch-up never did.
     */
    internal suspend fun billRecovered(chatId: ChatId) {
        val gate = stateHolder.billGate
        val anchor = gate.anchorFor(chatId) ?: return
        val selfId = userManager.accountId
        val stored = messageDataSource.getSince(chatId, anchor)
        val chosen = gate.recover(
            chatId,
            stored.map { BillCandidate(it.messageId, it.timestamp.toEpochMilliseconds(), it.isBillableFor(selfId)) },
        ) ?: return
        val message = stored.firstOrNull { it.messageId == chosen } ?: return
        val cash = message.content.firstOrNull { it is MessageContent.Cash && it.receivedBy(selfId) != null }
            as? MessageContent.Cash ?: return
        liveCash.offer(LiveCashArrival(chatId, message.messageId, message.senderId, cash))
    }

    private fun scheduleGapFill(chatId: ChatId) {
        val scope = scope ?: return
        val job = scope.launch {
            delay(GAP_FILL_DELAY)
            if (!sequenceTracker.hasGap(chatId)) return@launch
            trace(tag = TAG, message = "Gap fill timeout: fetching delta for $chatId", type = TraceType.Process)
            if (performDeltaSync(chatId)) billRecovered(chatId)
        }
        sequenceTracker.setGapFillJob(chatId, job)
    }

    // endregion

    // region Reaction alerts

    /**
     * Applies the trigger rules to [reactionUpdate] and hands a qualifying one to [reactionAlerts].
     * Runs before the update reaches [ReactionState], and always records the actor's total so the
     * next boost has a previous one to subtract. Foreground and on-screen gating is the sink's.
     */
    private suspend fun alertFor(chatId: ChatId, reactionUpdate: ReactionUpdate) {
        val emoji = reactionUpdate.emoji.value
        val local = messageDataSource.getMessage(chatId, reactionUpdate.messageId)
        val previous = actorBoostTotals.previous(chatId, reactionUpdate.messageId, emoji, reactionUpdate.actor)
            ?: local?.reactions?.reactions
                ?.firstOrNull { it.emoji.value == emoji }
                ?.sampleReactors
                ?.firstOrNull { it.userId == reactionUpdate.actor }
                ?.boostCents
        if (reactionUpdate.action == ReactionUpdate.Action.REMOVED) {
            actorBoostTotals.record(chatId, reactionUpdate.messageId, emoji, reactionUpdate.actor, 0)
        } else {
            actorBoostTotals.record(
                chatId, reactionUpdate.messageId, emoji, reactionUpdate.actor, reactionUpdate.actorBoostCents,
            )
        }

        val selfId = userManager.accountId
        when (ReactionAlertPolicy.decide(reactionUpdate, selfId, local)) {
            ReactionAlertPolicy.Decision.Drop -> Unit
            // Off the stream's path: resolving the actor's photo may go to the network.
            ReactionAlertPolicy.Decision.Alert -> scope?.launch { emitAlert(chatId, reactionUpdate, local, previous) }
                ?: emitAlert(chatId, reactionUpdate, local, previous)
            ReactionAlertPolicy.Decision.NeedsMessage -> {
                // Not cached: ask the server, off the stream's path, and drop the alert on failure.
                scope?.launch {
                    val fetched = messagingController.getMessage(chatId, reactionUpdate.messageId).getOrNull()
                        ?: return@launch
                    if (ReactionAlertPolicy.decide(reactionUpdate, selfId, fetched) == ReactionAlertPolicy.Decision.Alert) {
                        emitAlert(chatId, reactionUpdate, fetched, previous)
                    }
                }
            }
        }
    }

    private suspend fun emitAlert(
        chatId: ChatId,
        reactionUpdate: ReactionUpdate,
        message: ChatMessage?,
        previousActorTotal: Long?,
    ) {
        val selfId = userManager.accountId
        val members = runCatching { memberDataSource.getMembersForChat(chatId) }.getOrDefault(emptyList())
        val member = members.firstOrNull { it.userId == reactionUpdate.actor }?.userProfile
        var actorName = member?.displayName?.takeIf { it.isNotBlank() }
        var actorPhoto = member?.profilePicture
        if (actorName == null || actorPhoto == null) {
            // The roster of a large group is partial, and a member row may lack a photo: ask the
            // profile cache, which fetches what it does not hold.
            val resolved = runCatching { actorProfiles.resolve(reactionUpdate.actor) }.getOrNull()
            actorName = actorName ?: resolved?.displayName?.takeIf { it.isNotBlank() }
            actorPhoto = actorPhoto ?: resolved?.profilePicture
        }
        val chatName = runCatching { metadataDataSource.getTitle(chatId) }.getOrNull()?.takeIf { it.isNotBlank() }
            ?: members.firstOrNull { it.userId != selfId }?.userProfile?.displayName?.takeIf { it.isNotBlank() }
        reactionAlerts.offer(
            ReactionAlertEvent(
                chatId = chatId,
                messageId = reactionUpdate.messageId,
                emoji = reactionUpdate.emoji.value,
                actor = reactionUpdate.actor,
                action = reactionUpdate.action,
                boostDeltaCents = if (reactionUpdate.action == ReactionUpdate.Action.BOOSTED) {
                    ReactionAlertPolicy.boostDeltaCents(reactionUpdate.actorBoostCents, previousActorTotal)
                } else {
                    null
                },
                actorName = actorName,
                actorPhoto = actorPhoto,
                chatName = chatName,
                quote = ReactionAlertPolicy.quoteOf(message),
            ),
        )
    }

    // endregion
}

/** Cash from someone else with a share for [selfId]: what can earn a receive bill. */
internal fun ChatMessage.isBillableFor(selfId: ID?): Boolean =
    senderId != selfId && content.any { it is MessageContent.Cash && it.receivedBy(selfId) != null }

/**
 * What [userId] was paid by this cash message, for the eager balance update. A group send pays only
 * the members it lists, each their own part, so the rest of the group gets nothing and a recipient
 * gets their part rather than the total. A message with no recipients on record is a DM payment,
 * which pays the one other person in full.
 */
internal fun MessageContent.Cash.receivedBy(userId: ID?): Fiat? = when {
    multiReceiver.isNotEmpty() -> multiReceiver
        .firstOrNull { it.receiver == userId }
        ?.let { Fiat(it.nativeAmount, amount.currencyCode) }
    receiver != null -> amount.takeIf { receiver == userId }
    else -> amount
}
