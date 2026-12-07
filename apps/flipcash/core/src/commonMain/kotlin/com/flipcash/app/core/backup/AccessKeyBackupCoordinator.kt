package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyFunding.Charge
import com.flipcash.app.core.backup.AccessKeyFunding.Check
import com.flipcash.app.core.backup.AccessKeyFunding.IntentStatus
import com.flipcash.app.core.backup.AccessKeyFunding.Resolution
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The owner of the bar messages the Access Key prompt raises (its save error and screenshot
 * confirmation), so its overlay hosts them and no other host does.
 */
const val AccessKeyBackupBarOwner = "access-key-backup"

/** Where one account's backup record lives on this device. */
interface AccessKeyBackupStore {
    /**
     * The record for [owner] after the one-time upgrade migration (spec A1), or null when nothing
     * is stored, which reads as backed up.
     */
    suspend fun read(owner: String): AccessKeyBackupRecord?

    /** Stores [record]. A backed-up account never goes back, so this leaves that record alone. */
    suspend fun write(owner: String, record: AccessKeyBackupRecord)

    /** Overwrites [owner]'s record, backed up or not. Debug builds only. */
    suspend fun overwrite(owner: String, record: AccessKeyBackupRecord)
}

/**
 * Decides when the blocking Access Key backup prompt presents for the signed-in account, and holds
 * every push ask while it is owed (spec A1–A3, B5).
 *
 * The shell reports what is on screen, the session reports balance changes, and the root overlay
 * shows the prompt while [State.isPresenting] is true. Every rule is in [AccessKeyBackupPolicy],
 * [AccessKeyFunding] and [PushAskGate].
 *
 * A direct Google Pay request payment holds the account (spec, "Pass-through payments"): balance
 * updates don't fund it from the hold's start until the end-of-hold check settles it. Holds are
 * stored in [holdStore], so a kill keeps them, and [now] is the wall clock their deadlines run on.
 */
class AccessKeyBackupCoordinator(
    private val store: AccessKeyBackupStore,
    private val scope: CoroutineScope,
    private val holdStore: AccessKeyHoldStore = MemoryHoldStore(),
    private val topUps: AccessKeyTopUpCheck = AccessKeyTopUpCheck { _, _ -> KeptTopUp.None },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val holdRead: HoldReadPolicy = HoldReadPolicy(),
) {

    /**
     * How [load] reads the holds: up to [attempts] reads, [retryDelay] apart, all within [window].
     * A read that still fails is taken for no holds (ak-hold-04).
     */
    data class HoldReadPolicy(
        val attempts: Int = 3,
        val retryDelay: Duration = 2.seconds,
        val window: Duration = 10.seconds,
    )

    data class State(
        /** The signed-in account the record belongs to. */
        val owner: String? = null,
        /** The account's backup record; null reads as backed up. */
        val record: AccessKeyBackupRecord? = null,
        /** Whether the root overlay shows the prompt. */
        val isPresenting: Boolean = false,
        /** True from the prompt's completion until the next foreground, while push asks wait (B5). */
        val isAwaitingForegroundAfterPrompt: Boolean = false,
        val isForegroundArmed: Boolean = false,
        val isGroupsRootIdle: Boolean = false,
        val hasOpenPresentation: Boolean = true,
        val settlingHolds: Int = 0,
        /** Bumped each time [open] switches accounts, so a late read or write can tell it is stale. */
        internal val generation: Int = 0,
        /**
         * Whether [record] is the stored record for [owner]; false while the read is in flight, and
         * after a read that failed until one succeeds.
         */
        val isLoaded: Boolean = false,
        /** The last read of [owner]'s record or holds failed; the next foreground reads again. */
        internal val isLoadFailed: Boolean = false,
        /**
         * [owner]'s holds, open or resolved; a resolved one stays until the end-of-hold check has
         * written its result. Balance updates are ignored while any is here.
         */
        val holds: List<AccessKeyHoldRecord> = emptyList(),
        /**
         * Bumped whenever a hold begins or its anchor moves, so an end-of-hold check started before
         * then is dropped.
         */
        internal val holdEpoch: Int = 0,
        /** Every hold resolved but the end-of-hold check hasn't written a result yet. */
        val isHoldCheckOwed: Boolean = false,
        /**
         * Requests whose hold in memory may differ from the stored one: a write is queued, or one
         * failed or ran out of time. The next foreground stores them again.
         */
        internal val unsavedHolds: Set<String> = emptySet(),
    ) {
        /** Whether a pass-through payment holds the account (balance updates don't fund it). */
        val isHeld: Boolean get() = holds.isNotEmpty()

        /** Whether the account is owed the prompt now (A2). */
        val isEligible: Boolean get() = AccessKeyBackupPolicy.isEligible(record)

        /** Whether the account still owes a backup, funded or not. */
        val owesBackup: Boolean get() = record?.needsBackup == true

        /** Whether the prompt is owed, showing, or can't be ruled out yet (B5). */
        private val isBackupPromptPending: Boolean
            // An account whose record is still loading may owe the prompt, so asks wait for it.
            get() = isEligible || isPresenting || (owner != null && !isLoaded)

        /** Whether any push ask may show (B5). */
        val allowsPushAsk: Boolean
            get() = PushAskGate.allows(
                isBackupPromptPending = isBackupPromptPending,
                isAwaitingForegroundAfterPrompt = isAwaitingForegroundAfterPrompt,
            )

        /**
         * Whether the notifications card may show (B5): hidden only while the prompt is pending or
         * showing. The post-completion foreground wait holds push asks, not the card.
         */
        val allowsNotificationsCard: Boolean
            get() = PushAskGate.allowsCard(isBackupPromptPending)

        /** Whether the Add Money processing screen may ask for push (B2). */
        val allowsAddMoneyPushAsk: Boolean
            get() = PushAskGate.allowsAddMoneyAsk(owesBackup = owesBackup, allowsPushAsk = allowsPushAsk)

        /** Whether a push ask coming from [origin] may show (B2, B5). */
        fun allowsPushAsk(origin: PushAskOrigin): Boolean = when (origin) {
            PushAskOrigin.Transaction -> allowsPushAsk
            PushAskOrigin.AddMoney -> allowsAddMoneyPushAsk
        }

        internal val surface: AccessKeyBackupPolicy.Surface
            get() = AccessKeyBackupPolicy.Surface(
                isGroupsRootIdle = isGroupsRootIdle,
                hasOpenPresentation = hasOpenPresentation,
                isSettling = settlingHolds > 0,
            )
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    private var holdSource: AccessKeyHoldSource? = null

    /**
     * Serializes changes to the holds in memory, with the handles and timers that go with them.
     * Nothing waits on the store or the server while holding it, so a payment's hold never queues
     * behind a stuck write.
     */
    private val holdLock = Mutex()

    /** Serializes hold store writes, so the last one to run stores the newest hold (see [save]). */
    private val storeLock = Mutex()
    private var nextHoldId = 0L

    /** Which handle may move each request's hold; an older one is stale. */
    private val handles = mutableMapOf<String, Long>()

    /**
     * Holds the store hasn't taken, kept per account across a switch: a hold, or null for one whose
     * removal is owed. They are stored at the next foreground, and come back when their account
     * reopens. Guarded by [holdLock].
     */
    private val parkedHolds = mutableMapOf<String, MutableMap<String, AccessKeyHoldRecord?>>()

    /** The last balance report for the open account; a load that lands after it applies it. */
    @Volatile
    private var latestHoldsBalance = false
    private var deadline: Job? = null
    private var tail: Job? = null

    private val _backups = MutableSharedFlow<AccessKeyBackupMethod>(extraBufferCapacity = 4)

    /** Accounts backed up in memory whose record the store hasn't taken yet. */
    private val unsavedBackups = MutableStateFlow<Set<String>>(emptySet())

    /** Each time an account moves to backed up, with how; feeds the "Access Key Backed Up" event. */
    val backups: SharedFlow<AccessKeyBackupMethod> = _backups.asSharedFlow()

    /**
     * Switches to [owner]'s record, or to none when signed out. The previous account's prompt,
     * latch and push gate end at once, before the read, so nothing of it can show for the new
     * account while its record loads; the read applies only if [owner] is still the current account
     * when it returns. Transient state belongs to the session, so it starts over; what the shell has
     * on screen carries across, and so does a foreground that arrived before the first account
     * loaded, since the launch's `onStart` can beat the read.
     */
    suspend fun open(owner: String?) {
        // The switch and the handles it ends change together, so a hold begun for the new account
        // between the two can't have its handle cleared.
        val generation = holdLock.withLock {
            val previous = _state.value
            previous.owner?.let { park(it, previous) }
            handles.clear()
            deadline?.cancel()
            tail?.cancel()
            latestHoldsBalance = false
            _state.updateAndGet {
                it.copy(
                    generation = it.generation + 1,
                    owner = owner,
                    record = null,
                    isLoaded = owner == null,
                    isLoadFailed = false,
                    isPresenting = false,
                    isAwaitingForegroundAfterPrompt = false,
                    isForegroundArmed = it.isForegroundArmed && (it.owner == null || it.owner == owner),
                    holds = emptyList(),
                    holdEpoch = it.holdEpoch + 1,
                    isHoldCheckOwed = false,
                    unsavedHolds = emptySet(),
                )
            }.generation
        }
        if (owner == null) return
        load(owner, generation)
    }

    /** Keeps [state]'s unsaved holds for [owner], to store at the next foreground. Call under [holdLock]. */
    private fun park(owner: String, state: State) {
        if (state.unsavedHolds.isEmpty()) return
        val kept = parkedHolds.getOrPut(owner) { mutableMapOf() }
        state.unsavedHolds.forEach { id -> kept[id] = state.holds.firstOrNull { it.requestId == id } }
    }

    /**
     * Reads [owner]'s record and holds. A record read that fails or doesn't answer in [FetchTimeout]
     * leaves the account unloaded, so nothing is evaluated for it and push asks keep waiting, until
     * a read at a later foreground succeeds. The holds are read with [readHolds], which gives up
     * after a short window and reads them as none.
     */
    private suspend fun load(owner: String, generation: Int) {
        val record = fetch { Loaded(store.read(owner)) }
        // Holds load with the record, so one a kill left behind is in place before the first
        // balance update is evaluated.
        val holds = record?.let { readHolds(owner) }
        if (record == null || holds == null) {
            putState(generation) { it.copy(isLoadFailed = true) }
            return
        }
        // A backup this process recorded stands, though its write hasn't landed yet.
        val unsaved = owner in unsavedBackups.value && record.value?.needsBackup == true
        val parked = holdLock.withLock { parkedHolds[owner].orEmpty().toMap() }
        var opened = false
        val loaded = _state.updateAndGet {
            opened = it.generation == generation
            if (!opened) {
                it
            } else {
                // A hold begun while this read was in flight is newer than the read, and one the
                // store missed before a switch is newer than the store.
                val merged = mergeHolds(holds, parked, it.holds)
                evaluate(
                    it.copy(
                        record = if (unsaved) AccessKeyBackupRecord.BackedUp else record.value,
                        isLoaded = true,
                        isLoadFailed = false,
                        holds = merged,
                        isHoldCheckOwed = merged.isNotEmpty() && merged.none(AccessKeyHoldRecord::isOpen),
                        unsavedHolds = it.unsavedHolds + parked.keys,
                    ),
                )
            }
        }
        if (!opened) return
        if (parked.isNotEmpty()) holdLock.withLock { parkedHolds.remove(owner) }
        if (unsaved) scope.launch { saveBackup(owner) }
        if (loaded.holds.isNotEmpty()) scope.launch { settleHolds() }
        // A balance reported while the account was unloaded was dropped, and the feed won't repeat it.
        if (latestHoldsBalance) balanceDidChange(holdsBalance = true)
    }

    /**
     * [owner]'s stored holds: a few reads inside [HoldReadPolicy.window], and none when they all
     * fail or run out of time (ak-hold-04), so a store that can't be read doesn't keep the account
     * unloaded past the window.
     */
    private suspend fun readHolds(owner: String): List<AccessKeyHoldRecord> {
        val until = now() + holdRead.window.inWholeMilliseconds
        repeat(holdRead.attempts) { attempt ->
            fetch(until) { holdStore.holds(owner) }?.let { return it }
            val next = now() + holdRead.retryDelay.inWholeMilliseconds
            if (attempt == holdRead.attempts - 1 || next >= until) return emptyList()
            delay(holdRead.retryDelay)
        }
        return emptyList()
    }

    /**
     * [stored] with [parked] and then [inMemory] laid over it by request id; a null parked entry
     * removes. An in-memory hold on a request the others hold keeps their start and cursor.
     */
    private fun mergeHolds(
        stored: List<AccessKeyHoldRecord>,
        parked: Map<String, AccessKeyHoldRecord?>,
        inMemory: List<AccessKeyHoldRecord>,
    ): List<AccessKeyHoldRecord> {
        val byId = LinkedHashMap<String, AccessKeyHoldRecord>()
        stored.forEach { byId[it.requestId] = it }
        parked.forEach { (id, hold) -> if (hold == null) byId.remove(id) else byId[id] = hold }
        // A request already held keeps its original start and cursor, as a second payment on it does
        // (spec, "Pass-through payments" step 1): a hold begun before the read answered started fresh.
        inMemory.forEach { hold ->
            val earlier = byId[hold.requestId]
            byId[hold.requestId] =
                if (earlier == null) hold else hold.copy(startedAtMillis = earlier.startedAtMillis, cursor = earlier.cursor)
        }
        return byId.values.toList()
    }

    /** A read's answer, so a null record (backed up) is told apart from a failed read. */
    private class Loaded<T>(val value: T)

    /** Records what the shell has on screen. */
    fun updateSurface(isGroupsRootIdle: Boolean, hasOpenPresentation: Boolean) {
        _state.update {
            if (it.isGroupsRootIdle == isGroupsRootIdle && it.hasOpenPresentation == hasOpenPresentation) {
                it
            } else {
                evaluate(it.copy(isGroupsRootIdle = isGroupsRootIdle, hasOpenPresentation = hasOpenPresentation))
            }
        }
    }

    /**
     * Latches funding from a balance update, unless a hold is in place. The record is stored before
     * the state moves, so a prompt never presents for a latch that a kill would lose; a failed write
     * leaves the account as it was.
     */
    suspend fun balanceDidChange(holdsBalance: Boolean) {
        latestHoldsBalance = holdsBalance
        val current = _state.value
        if (current.isHeld || !current.isLoaded) return
        val owner = current.owner ?: return
        val updated = AccessKeyBackupPolicy.funded(current.record, holdsBalance) ?: return
        if (updated == current.record) return
        val generation = current.generation
        scope.async {
            if (!write(owner, updated)) return@async
            _state.update {
                val latched = AccessKeyBackupPolicy.funded(it.record, holdsBalance)
                if (it.generation != generation || it.isHeld || latched == null || latched == it.record) {
                    it
                } else {
                    evaluate(it.copy(record = latched))
                }
            }
        }.await()
    }

    /**
     * The app came to the foreground: the prompt may present over the restored screen, push asks
     * held after a completed prompt are released, backups and holds the store missed are stored
     * again, and holds try to resolve or rerun an owed check.
     */
    fun appDidBecomeActive() {
        unsavedBackups.value.forEach { scope.launch { saveBackup(it) } }
        var reload = false
        val active = _state.updateAndGet {
            reload = it.isLoadFailed && it.owner != null
            evaluate(it.copy(isAwaitingForegroundAfterPrompt = false, isForegroundArmed = true, isLoadFailed = false))
        }
        val owner = active.owner
        if (reload && owner != null) {
            scope.launch { load(owner, active.generation) }
            return
        }
        scope.launch { saveParked() }
        if (active.isHeld || active.unsavedHolds.isNotEmpty()) {
            scope.launch {
                saveUnsaved()
                settleHolds()
            }
        }
    }

    /** A processing screen or a settling payment is showing; the prompt waits until it ends. */
    fun beginSettling() {
        _state.update { it.copy(settlingHolds = it.settlingHolds + 1) }
    }

    /** Ends a hold from [beginSettling]. */
    fun endSettling() {
        _state.update { evaluate(it.copy(settlingHolds = maxOf(0, it.settlingHolds - 1))) }
    }

    /** Where holds read the server; the session sets it once at start. */
    fun setHoldSource(source: AccessKeyHoldSource) {
        holdSource = source
    }

    /**
     * Holds the open account before a direct Google Pay payment opens the wallet sheet, or before a
     * pending top-up resumes (spec, "Pass-through payments" step 1). The record is stored before
     * this returns, so a kill keeps it; a store that doesn't answer within the step's budget leaves
     * the hold in memory, to be stored later. A second payment on the same request reuses its start
     * and cursor and moves its anchor. Returns this flow's handle, or null when no account is open
     * or it can no longer become eligible, which needs no hold.
     */
    suspend fun beginHold(requestId: String): AccessKeyHold? {
        val current = _state.value
        val owner = current.owner ?: return null
        if (current.isLoaded && current.record != AccessKeyBackupRecord.Required) return null
        val until = budget()
        val known = current.holds.firstOrNull { it.requestId == requestId }
        val cursor = if (known != null) known.cursor else fetch(until) { holdSource?.feedCursor(owner) }
        val handle = holdLock.withLock {
            val state = _state.value
            if (state.owner != owner || state.generation != current.generation) return@withLock null
            val at = now()
            val hold = state.holds.firstOrNull { it.requestId == requestId }
                ?.copy(anchorAtMillis = at, charge = Charge.Authorized, paid = false, resolution = null)
                ?: AccessKeyHoldRecord(requestId = requestId, startedAtMillis = at, anchorAtMillis = at, cursor = cursor)
            if (!replaceHold(state.generation, hold, bumpEpoch = true)) return@withLock null
            val id = ++nextHoldId
            handles[requestId] = id
            armDeadline()
            AccessKeyHold(this, owner, requestId, id)
        }
        // A failed write still holds in memory: the payment is about to run either way.
        if (handle != null) save(owner, current.generation, requestId, until)
        return handle
    }

    /**
     * A handle on [requestId]'s hold when one is open, with its anchor moved to now: a Pay tap that
     * pays from the balance a held top-up left (row 3j). Null when there is none.
     */
    suspend fun holdIfOpen(requestId: String): AccessKeyHold? {
        val until = budget()
        var generation = 0
        val handle = holdLock.withLock {
            val state = _state.value
            val owner = state.owner ?: return@withLock null
            val hold = state.holds.firstOrNull { it.requestId == requestId && it.isOpen } ?: return@withLock null
            val moved = hold.copy(anchorAtMillis = now())
            if (!replaceHold(state.generation, moved, bumpEpoch = true)) return@withLock null
            generation = state.generation
            val id = ++nextHoldId
            handles[requestId] = id
            armDeadline()
            AccessKeyHold(this, owner, requestId, id)
        }
        if (handle != null) save(handle.owner, generation, requestId, until)
        return handle
    }

    /** The request was fetched again; its hold tries to resolve. */
    fun requestDidRefresh(requestId: String) {
        if (_state.value.holds.any { it.requestId == requestId && it.isOpen }) {
            scope.launch { settleHolds(only = requestId) }
        }
    }

    // Each step a payment awaits gets one budget, store queue and writes included (see [budget]).

    internal suspend fun anchorHold(handle: AccessKeyHold) {
        moveHold(handle, budget(), bumpEpoch = true) { it.copy(anchorAtMillis = now()) }
    }

    internal suspend fun chargeHold(handle: AccessKeyHold, charge: Charge) {
        val until = budget()
        if (moveHold(handle, until) { it.copy(charge = charge) }) settleHolds(only = handle.requestId, until = until)
    }

    internal suspend fun payHold(handle: AccessKeyHold) {
        val until = budget()
        if (moveHold(handle, until) { it.copy(paid = true) }) settleHolds(only = handle.requestId, until = until)
    }

    internal fun releaseHold(handle: AccessKeyHold) {
        scope.launch {
            val current = holdLock.withLock {
                (isCurrent(handle)).also { if (it) handles.remove(handle.requestId) }
            }
            if (current) settleHolds(only = handle.requestId)
        }
    }

    /** Whether [handle] is the newest on its request, for the account that is open. */
    private fun isCurrent(handle: AccessKeyHold): Boolean =
        _state.value.owner == handle.owner && handles[handle.requestId] == handle.id

    /** Applies [transform] to [handle]'s open hold and stores it; false when the handle is stale. */
    private suspend fun moveHold(
        handle: AccessKeyHold,
        until: Long,
        bumpEpoch: Boolean = false,
        transform: (AccessKeyHoldRecord) -> AccessKeyHoldRecord,
    ): Boolean {
        var generation = 0
        val moved = holdLock.withLock {
            if (!isCurrent(handle)) return@withLock false
            val state = _state.value
            val hold = state.holds.firstOrNull { it.requestId == handle.requestId && it.isOpen }
                ?: return@withLock false
            generation = state.generation
            replaceHold(state.generation, transform(hold), bumpEpoch).also { if (it) armDeadline() }
        }
        if (moved) save(handle.owner, generation, handle.requestId, until)
        return moved
    }

    /**
     * Tries to resolve each open hold (or just [only]'s) and reruns an owed end-of-hold check. The
     * server answers first; a hold times out only when it doesn't settle it, failures included.
     * [until] is the caller's budget, when a payment waits on this.
     */
    private suspend fun settleHolds(only: String? = null, until: Long? = null) {
        val start = _state.value
        val owner = start.owner ?: return
        if (start.isHoldCheckOwed && start.holds.none(AccessKeyHoldRecord::isOpen)) {
            runCheck(start.generation, start.holdEpoch)
            return
        }
        start.holds
            .filter { it.isOpen && (only == null || it.requestId == only) }
            .forEach { resolveHold(owner, start.generation, it, until) }
        holdLock.withLock { armDeadline() }
    }

    private suspend fun resolveHold(owner: String, generation: Int, asked: AccessKeyHoldRecord, until: Long?) {
        var hold = asked
        val resolution = if (hold.paid) {
            Resolution.Paid
        } else if (hold.charge != Charge.Authorized) {
            // The device saw no charge, but the server's "paid" outranks it: the payment may have
            // gone through another way. A server that can't be asked leaves what the device saw.
            val facts = holdSource?.let { source -> fetch(until) { source.requestFacts(owner, hold.requestId) } }
                ?: RequestFacts.Unknown
            if (facts.intentStatus == IntentStatus.AlreadyPaid || facts.payerRecordPaid) {
                Resolution.Paid
            } else {
                Resolution.NotCharged
            }
        } else {
            val facts = holdSource?.let { source -> fetch(until) { source.requestFacts(owner, hold.requestId) } }
                ?: RequestFacts.Unknown
            // A check that fails or runs out of time can't rule a top-up out, so it reads as pending.
            val kept = fetch(until) { topUps.check(owner, hold.requestId) } ?: KeptTopUp.Pending
            if (kept is KeptTopUp.Landed) hold = landTopUp(owner, generation, hold, kept.observedAtMillis, until) ?: return
            val sinceAnchor = (now() - hold.anchorAtMillis).milliseconds
            val resolved = AccessKeyFunding.resolve(
                intentStatus = facts.intentStatus,
                payerRecordPaid = facts.payerRecordPaid,
                // A top-up order that failed is a charge that didn't happen (spec, "Not charged").
                charge = if (kept == KeptTopUp.Failed) Charge.TopUpFailed else hold.charge,
                requestState = facts.requestState,
                // Pending keeps the 10 minute deadline from running while the top-up stays unsettled.
                topUpPending = kept == KeptTopUp.Pending,
                sinceAnchor = sinceAnchor,
            )
            // The cap ends what pending keeps open, server answers or not (spec, row 3o). The top-up
            // record stays, so reopening the request resumes it and the resume moves the anchor.
            capped(resolved, sinceAnchor)
        }
        if (resolution == Resolution.Unknown) return
        val resolved = holdLock.withLock {
            val state = _state.value
            val latest = state.holds.firstOrNull { it.requestId == hold.requestId }
            // A newer Pay tap or resume since the answers were asked for keeps it open.
            if (state.generation != generation || latest == null || !latest.isOpen ||
                latest.anchorAtMillis != hold.anchorAtMillis
            ) {
                return@withLock false
            }
            if (!replaceHold(generation, latest.copy(resolution = resolution), bumpEpoch = false)) return@withLock false
            val after = _state.value
            if (after.holds.none(AccessKeyHoldRecord::isOpen)) {
                tail?.cancel()
                tail = scope.launch {
                    delay(HoldCheckDelay)
                    runCheck(after.generation, after.holdEpoch)
                }
            }
            true
        }
        if (resolved) save(owner, generation, hold.requestId, until)
    }

    /**
     * Moves [hold]'s anchor to [landedAt], when its kept top-up was seen landing (spec step 3), so
     * its deadline runs from then. The check has already cleared the record, so the move is made
     * even when the hold changed since it was read. Returns the moved hold to resolve, or null when
     * it changed (its own change settles it) or is no longer open.
     */
    private suspend fun landTopUp(
        owner: String,
        generation: Int,
        hold: AccessKeyHoldRecord,
        landedAt: Long,
        until: Long?,
    ): AccessKeyHoldRecord? {
        var unchanged = false
        val moved = holdLock.withLock {
            val state = _state.value
            val latest = state.holds.firstOrNull { it.requestId == hold.requestId }
            if (state.generation != generation || latest == null || !latest.isOpen) return@withLock null
            unchanged = latest == hold
            val moved = latest.copy(anchorAtMillis = maxOf(latest.anchorAtMillis, landedAt))
            if (!replaceHold(generation, moved, bumpEpoch = true)) return@withLock null
            armDeadline()
            moved
        } ?: return null
        save(owner, generation, hold.requestId, until)
        return moved.takeIf { unchanged }
    }

    /**
     * The end-of-hold check (step 4), for the hold set as it stood at [epoch]; a hold begun or moved
     * since, or another account opened, drops its answer. Holds are deleted only once the result is
     * written, so a failed fetch or write leaves the check owed for the next foreground.
     */
    private suspend fun runCheck(generation: Int, epoch: Int) {
        val state = _state.value
        if (state.generation != generation || state.holdEpoch != epoch) return
        if (state.holds.isEmpty() || state.holds.any(AccessKeyHoldRecord::isOpen)) return
        val owner = state.owner ?: return
        val first = state.holds.minBy(AccessKeyHoldRecord::startedAtMillis)
        val source = holdSource
        val page = source?.let { fetch { it.feedSince(owner, first.cursor) } }
        val balances = source?.let { fetch { it.balances(owner) } }
        val read = AccessKeyFunding.endOfHold(
            holdStartSeconds = first.startedAtMillis / 1000,
            cursorKnown = page?.cursorKnown ?: false,
            feed = page?.items,
            balances = balances,
            paid = state.holds.all { it.resolution == Resolution.Paid },
            topUpMint = Mint.usdf.base58(),
            dustFloorQuarks = AccessKeyFunding.TopUpDustFloorQuarks,
        )
        // A feed read cut off at its page cap may have missed a transfer, so it fails toward the
        // prompt rather than reading as "nothing received".
        val check = if (read == Check.NotEligible && page?.isTruncated == true) Check.Eligible else read
        val checked = state.holds.map(AccessKeyHoldRecord::requestId)
        // A check that can't finish by the cap gives up, so no hold keeps an account held longer
        // than that after its last anchor (spec, row 3o).
        val pastCap = (now() - state.holds.maxOf(AccessKeyHoldRecord::anchorAtMillis)).milliseconds >= HoldCap
        var gaveUp = false
        // The store calls below run outside the lock, so a stuck store can't hold up a payment.
        var funded = holdLock.withLock {
            val latest = _state.value
            if (latest.generation != generation || latest.holdEpoch != epoch) return
            if (check == Check.Owed) {
                if (!pastCap) {
                    putState(generation) { it.copy(isHoldCheckOwed = true) }
                    armDeadline()
                    return
                }
                gaveUp = true
            }
            AccessKeyBackupPolicy.funded(latest.record, true)
                ?.takeIf { check == Check.Eligible && it != latest.record }
        }
        // The record is stored before the holds go, so a kill between them reruns this check.
        if (funded != null && !write(owner, funded)) {
            if (!pastCap) {
                holdLock.withLock {
                    if (_state.value.holdEpoch == epoch) {
                        putState(generation) { it.copy(isHoldCheckOwed = true) }
                        armDeadline()
                    }
                }
                return
            }
            funded = null
            gaveUp = true
        }
        var cleared = false
        holdLock.withLock {
            putState(generation) {
                val record = if (funded != null) AccessKeyBackupPolicy.funded(it.record, true) ?: it.record else it.record
                cleared = it.holdEpoch == epoch
                if (cleared) {
                    evaluate(
                        it.copy(
                            record = record,
                            holds = emptyList(),
                            isHoldCheckOwed = false,
                            unsavedHolds = it.unsavedHolds + checked,
                        ),
                    )
                } else {
                    // A hold begun during the write keeps the set for the next check. The funding
                    // stored stands: the balances it read came before that hold began.
                    it.copy(record = record)
                }
            }
        }
        // A hold the store keeps reruns this check at the next launch, which lands the same way.
        if (cleared) checked.forEach { save(owner, generation, it) }
        // The check never judged the balance, so the latest one reported while held is applied now.
        if (cleared && gaveUp && latestHoldsBalance) balanceDidChange(holdsBalance = true)
    }

    /**
     * Stores [requestId]'s hold as memory has it once the store is free, or removes it when memory
     * has none. Writes run one at a time and each reads memory when its turn comes, so the last to
     * run stores the newest. The wait for the store counts against [until]; a write that fails or
     * runs out of time leaves the request in [State.unsavedHolds] for the next foreground.
     */
    private suspend fun save(owner: String, generation: Int, requestId: String, until: Long? = null) {
        fetch(until) {
            storeLock.withLock {
                val current = _state.value
                if (current.generation != generation) return@withLock
                val hold = current.holds.firstOrNull { it.requestId == requestId }
                if (hold != null) holdStore.putHold(owner, hold) else holdStore.removeHold(owner, requestId)
                putState(generation) { state ->
                    // A change since the read has its own write queued behind this one.
                    if (state.holds.firstOrNull { it.requestId == requestId } != hold) {
                        state
                    } else {
                        state.copy(unsavedHolds = state.unsavedHolds - requestId)
                    }
                }
            }
        }
    }

    /** Stores again each hold an earlier write missed. */
    private suspend fun saveUnsaved() {
        val state = _state.value
        val owner = state.owner ?: return
        state.unsavedHolds.forEach { save(owner, state.generation, it) }
    }

    /**
     * Stores the holds kept from accounts that are no longer open; one that fails stays kept. Each
     * write reads what is kept when the store frees up, as [save] does: a request whose account
     * has reopened since is no longer kept, and the reopened account's own write stores it, so a
     * write made from an earlier look would put an older hold over a newer one.
     */
    private suspend fun saveParked() {
        val kept = holdLock.withLock { parkedHolds.mapValues { it.value.keys.toList() } }
        for ((owner, ids) in kept) {
            for (id in ids) {
                var written: Written? = null
                val stored = fetch {
                    storeLock.withLock {
                        val entries = holdLock.withLock { parkedHolds[owner]?.takeIf { id in it }?.toMap() }
                        if (entries != null) {
                            val hold = entries[id]
                            if (hold != null) holdStore.putHold(owner, hold) else holdStore.removeHold(owner, id)
                            written = Written(hold)
                        }
                    }
                    true
                } ?: false
                if (!stored) continue
                val done = written ?: continue
                holdLock.withLock {
                    val entries = parkedHolds[owner] ?: return@withLock
                    // A newer park for this request has its own write to make.
                    if (entries.containsKey(id) && entries[id] == done.hold) entries.remove(id)
                    if (entries.isEmpty()) parkedHolds.remove(owner)
                }
            }
        }
    }

    /** What [saveParked] wrote for a request; a null hold is a removal. */
    private class Written(val hold: AccessKeyHoldRecord?)

    /** Puts [hold] in place of its request's, if [generation] is still open. Call under [holdLock]. */
    private fun replaceHold(generation: Int, hold: AccessKeyHoldRecord, bumpEpoch: Boolean): Boolean =
        putState(generation) { state ->
            state.copy(
                holds = state.holds.filterNot { it.requestId == hold.requestId } + hold,
                holdEpoch = if (bumpEpoch) state.holdEpoch + 1 else state.holdEpoch,
                isHoldCheckOwed = false,
                unsavedHolds = state.unsavedHolds + hold.requestId,
            )
        }

    private fun putState(generation: Int, transform: (State) -> State): Boolean {
        var applied = false
        _state.update {
            applied = it.generation == generation
            if (applied) transform(it) else it
        }
        return applied
    }

    /**
     * Wakes a resolve attempt at the next deadline still ahead: [AccessKeyFunding.HoldTimeout] or
     * [HoldCap] after an open hold's anchor, or [HoldCap] after a resolved hold's while its end-of-hold
     * check is owed. An open hold past the first and short of the second is held by a pending
     * top-up, whose landing moves the anchor. Call under [holdLock].
     */
    private fun armDeadline() {
        deadline?.cancel()
        val state = _state.value
        val at = now()
        val due = state.holds
            .flatMap {
                when {
                    it.isOpen -> listOf(
                        it.anchorAtMillis + AccessKeyFunding.HoldTimeout.inWholeMilliseconds,
                        it.anchorAtMillis + HoldCap.inWholeMilliseconds,
                    )
                    // A resolved hold whose check is owed still ends at the cap.
                    state.isHoldCheckOwed -> listOf(it.anchorAtMillis + HoldCap.inWholeMilliseconds)
                    else -> emptyList()
                }
            }
            .filter { it > at }
            .minOrNull() ?: return
        val generation = state.generation
        deadline = scope.launch {
            delay((due - now()).milliseconds)
            if (_state.value.generation == generation) scope.launch { settleHolds() }
        }
    }

    /**
     * When an operation that starts now must be done: [FetchTimeout] from now. Every call inside it
     * passes this to [fetch], so the operation as a whole, lock waits included, takes no longer.
     */
    private fun budget(): Long = now() + FetchTimeout.inWholeMilliseconds

    /**
     * [block], or null when it fails or doesn't answer in [FetchTimeout] or by [until], whichever
     * comes first. A call whose budget has run out fails without running.
     */
    private suspend fun <T : Any> fetch(until: Long? = null, block: suspend () -> T?): T? {
        val limit = until?.let { minOf(FetchTimeout, (it - now()).milliseconds) } ?: FetchTimeout
        if (!limit.isPositive()) return null
        return try {
            withTimeoutOrNull(limit) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        /** How long after the last open hold resolves the end-of-hold check runs (step 4). */
        val HoldCheckDelay: Duration = 10.seconds

        /**
         * How long a hold's server or store call may take before it counts as failed, and the
         * budget each payment step's calls share.
         */
        val FetchTimeout: Duration = 15.seconds

        /**
         * How long after its anchor a hold resolves as timed out even with a pending top-up or
         * server calls that fail (spec, row 3o). No account stays held longer behind a hold.
         */
        val HoldCap: Duration = 1.hours

        /**
         * [resolved] as the cap leaves it: an answer still unknown [HoldCap] after the anchor is
         * timed out, and any other answer stands. It runs on the result of [AccessKeyFunding.resolve],
         * after the server has been asked, so a late paid or closed answer still wins. The shared
         * vectors' cap rows run through this and [AccessKeyFunding.resolve] together.
         */
        internal fun capped(resolved: Resolution, sinceAnchor: Duration): Resolution =
            if (resolved == Resolution.Unknown && sinceAnchor >= HoldCap) Resolution.TimedOut else resolved
    }

    /**
     * The Access Key was backed up. The account moves to backed up at once, so the success state
     * shows whatever the store does, and the "Access Key Backed Up" event fires once. The record is
     * stored after, best effort: a write that fails or doesn't answer is tried again at the next
     * foreground. Returns whether the account no longer owes a backup: false when no account is
     * open, true when it was already backed up.
     */
    suspend fun recordBackup(method: AccessKeyBackupMethod): Boolean {
        val current = _state.value
        val owner = current.owner ?: return false
        if (!current.owesBackup) return true
        val generation = current.generation
        var moved = false
        _state.update {
            moved = it.generation == generation && it.owesBackup
            if (moved) it.copy(record = AccessKeyBackupRecord.BackedUp) else it
        }
        if (!moved) return _state.value.let { it.generation == generation && !it.owesBackup }
        _backups.tryEmit(method)
        unsavedBackups.update { it + owner }
        scope.launch { saveBackup(owner) }
        return true
    }

    /** Stores [owner]'s backup; one that fails stays unsaved for the next foreground. */
    private suspend fun saveBackup(owner: String) {
        if (write(owner, AccessKeyBackupRecord.BackedUp)) unsavedBackups.update { it - owner }
    }

    /** The prompt finished its success state and leaves; push asks wait for the next foreground. */
    fun promptDidFinish() {
        _state.update {
            if (!it.isPresenting || it.owesBackup) {
                it
            } else {
                it.copy(
                    isPresenting = false,
                    isForegroundArmed = false,
                    isAwaitingForegroundAfterPrompt = true,
                )
            }
        }
    }

    /**
     * Puts the account back to owing a backup, so the prompt can be exercised on a device. [record]
     * is [AccessKeyBackupRecord.RequiredFunded] to owe the prompt at once, since the balance feed
     * does not repeat a value it already reported.
     */
    fun resetForTesting(record: AccessKeyBackupRecord = AccessKeyBackupRecord.Required) {
        var owner: String? = null
        _state.update {
            owner = it.owner
            if (it.owner == null) {
                it
            } else {
                evaluate(
                    it.copy(
                        record = record,
                        isPresenting = false,
                        isAwaitingForegroundAfterPrompt = false,
                    ),
                )
            }
        }
        owner?.let { reset ->
            unsavedBackups.update { it - reset }
            scope.launch { store.overwrite(reset, record) }
        }
    }

    /** Stores [record]; false when the store failed or didn't answer by [until]. */
    private suspend fun write(owner: String, record: AccessKeyBackupRecord, until: Long? = null): Boolean =
        fetch(until) { store.write(owner, record); true } ?: false

    private fun evaluate(state: State): State {
        if (state.isPresenting) return state
        // A foreground only counts for a prompt already owed; money that arrives later waits for
        // the Groups root. The arm survives a settling payment or an open sheet, and an account
        // whose record has not loaded yet.
        val armed = state.isForegroundArmed &&
            (!state.isLoaded || state.record == AccessKeyBackupRecord.RequiredFunded)
        val settled = state.copy(isForegroundArmed = armed)
        return if (AccessKeyBackupPolicy.shouldPresent(settled.isEligible, armed, settled.surface)) {
            settled.copy(isPresenting = true)
        } else {
            settled
        }
    }
}
