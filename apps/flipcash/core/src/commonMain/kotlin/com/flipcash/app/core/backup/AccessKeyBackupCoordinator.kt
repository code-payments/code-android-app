package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyFunding.Holding
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The owner of the bar messages the Access Key prompt raises (its save error and screenshot
 * confirmation), so its overlay hosts them and no other host does.
 */
const val AccessKeyBackupBarOwner = "access-key-backup"

/** The Dollars mint, base58: the one token whose funding minimum is a cent rather than a quark. */
private val UsdfMint: String by lazy { Mint.usdf.base58() }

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

/** Whether [owner] has a top-up record that hasn't resolved: a request payment a kill cut short. */
interface AccessKeyPendingTopUps {
    /** True when a pending top-up record exists, whatever its request has become. */
    suspend fun hasPending(owner: String): Boolean

    /**
     * [hasPending] for the reads at launch, after a payment and on foreground: a record counts only
     * while the payment request it was ordered for is still open, or when this session's own payment
     * left it. A record whose request has ended is ignored, since nothing is left to pay.
     */
    suspend fun hasPendingForOpenRequest(owner: String): Boolean = hasPending(owner)

    companion object {
        /** No record, for a build that keeps none. */
        val None: AccessKeyPendingTopUps = object : AccessKeyPendingTopUps {
            override suspend fun hasPending(owner: String): Boolean = false
        }
    }
}

/** Fetches the account's balances from the server, for the refresh that follows a payment. */
fun interface AccessKeyBalanceRefresher {
    /** The holdings the server reported, or null when the fetch failed. */
    suspend fun refresh(): List<Holding>?
}

/**
 * Decides when the blocking Access Key backup prompt presents for the signed-in account, and holds
 * every push ask while it is owed (spec A1–A3, B5).
 *
 * The shell reports what is on screen, the session reports the current balances, and the root
 * overlay shows the prompt while [State.isPresenting] is true. Funding is never stored: the
 * balances are read at each presentation point, and a request payment in flight holds the prompt
 * until the balance refresh that follows its result (spec, "Direct request payments"). Every rule
 * is in [AccessKeyFunding], [AccessKeyBackupPolicy] and [PushAskGate].
 */
class AccessKeyBackupCoordinator(
    private val store: AccessKeyBackupStore,
    private val scope: CoroutineScope,
    private val pendingTopUps: AccessKeyPendingTopUps = AccessKeyPendingTopUps.None,
) {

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
        val settlingScreens: Int = 0,
        /** Bumped each time [open] switches accounts, so a late read or write can tell it is stale. */
        internal val generation: Int = 0,
        /**
         * Whether [record] is the stored record for [owner]; false while the read is in flight, and
         * after a read that failed until one succeeds.
         */
        val isLoaded: Boolean = false,
        /** The last read of [owner]'s record failed; the next foreground reads again. */
        internal val isLoadFailed: Boolean = false,
        /** What the account holds now, as the session last reported it. */
        val holdings: List<Holding> = emptyList(),
        /** This session has loaded balances from the server; a cached balance never counts (A2). */
        val isBalanceLoaded: Boolean = false,
        /** Request payments between their Pay tap and their result. */
        val paymentsInFlight: Int = 0,
        /** A pending top-up record exists for [owner]. */
        val hasPendingTopUp: Boolean = false,
        /** A payment ended and the balance refresh that follows its result hasn't arrived. */
        val isBalanceRefreshOwed: Boolean = false,
        /** Bumped whenever a payment begins or ends, so a refresh started before then is dropped. */
        internal val paymentEpoch: Int = 0,
    ) {
        /** Whether the account still owes a backup, funded or not. */
        val owesBackup: Boolean get() = record?.needsBackup == true

        internal fun presentation(atPresentationPoint: Boolean) = AccessKeyFunding.Presentation(
            backedUp = !owesBackup,
            firstLoadDone = isBalanceLoaded,
            atPresentationPoint = atPresentationPoint,
            paymentInFlight = paymentsInFlight > 0,
            pendingTopUpRecord = hasPendingTopUp,
            balanceRefreshOwed = isBalanceRefreshOwed,
            holdings = holdings,
        )

        /**
         * Whether the account is eligible (A2): not backed up and funded now, by balances read from
         * the server. Nothing else enters: a payment in flight, a counting top-up record or a
         * refresh still owed only hold the prompt's presentation, not the account's eligibility, so
         * push asks and the arm of a foreground read this and not [presentation].
         */
        val isEligible: Boolean
            get() = isLoaded && owesBackup && isBalanceLoaded && AccessKeyFunding.isFunded(holdings, UsdfMint)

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
                isSettling = settlingScreens > 0,
            )
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** Where a payment's balance refresh reads the server; the session sets it once at start. */
    @Volatile
    private var refresher: AccessKeyBalanceRefresher? = null

    private val _backups = MutableSharedFlow<AccessKeyBackupMethod>(extraBufferCapacity = 4)

    /** Accounts backed up in memory whose record the store hasn't taken yet. */
    private val unsavedBackups = MutableStateFlow<Set<String>>(emptySet())

    /** Each time an account moves to backed up, with how; feeds the "Access Key Backed Up" event. */
    val backups: SharedFlow<AccessKeyBackupMethod> = _backups.asSharedFlow()

    /**
     * Switches to [owner]'s record, or to none when signed out. The previous account's prompt,
     * balances, in-flight payments and push gate end at once, before the read, so nothing of it can
     * show for the new account while its record loads; the read applies only if [owner] is still the
     * current account when it returns. Transient state belongs to the session, so it starts over;
     * what the shell has on screen carries across, and so does a foreground that arrived before the
     * first account loaded, since the launch's `onStart` can beat the read.
     */
    suspend fun open(owner: String?) {
        val generation = _state.updateAndGet {
            it.copy(
                generation = it.generation + 1,
                owner = owner,
                record = null,
                isLoaded = owner == null,
                isLoadFailed = false,
                isPresenting = false,
                isAwaitingForegroundAfterPrompt = false,
                isForegroundArmed = it.isForegroundArmed && (it.owner == null || it.owner == owner),
                holdings = emptyList(),
                isBalanceLoaded = false,
                paymentsInFlight = 0,
                hasPendingTopUp = false,
                isBalanceRefreshOwed = false,
                paymentEpoch = it.paymentEpoch + 1,
            )
        }.generation
        if (owner == null) return
        load(owner, generation)
    }

    /**
     * Reads [owner]'s record and pending top-up record. A record read that fails or doesn't answer
     * in [FetchTimeout] leaves the account unloaded, so nothing is evaluated for it and push asks
     * keep waiting, until a read at a later foreground succeeds. A top-up read that fails leaves
     * the record counting, and the foreground reads it again.
     */
    private suspend fun load(owner: String, generation: Int) {
        val record = fetch { Loaded(store.read(owner)) }
        if (record == null) {
            putState(generation) { it.copy(isLoadFailed = true) }
            return
        }
        // A read that fails or doesn't answer can't rule a record out, so it counts until a read
        // at a later foreground finds none (spec A2, "Direct request payments").
        val pending = fetch { pendingTopUps.hasPendingForOpenRequest(owner) } ?: true
        // A backup this process recorded stands, though its write hasn't landed yet.
        val unsaved = owner in unsavedBackups.value && record.value?.needsBackup == true
        val opened = putState(generation) {
            evaluate(
                it.copy(
                    record = if (unsaved) AccessKeyBackupRecord.BackedUp else record.value,
                    isLoaded = true,
                    isLoadFailed = false,
                    hasPendingTopUp = pending,
                ),
            )
        }
        if (opened && unsaved) scope.launch { saveBackup(owner) }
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
     * Takes the account's current [holdings] from a balance update. [isServerLoaded] is whether
     * this session has fetched balances from the server, so a cached balance is never read at the
     * launch check. Nothing is stored: the prompt decides on what the account holds when it is
     * evaluated, so money that arrives and leaves before a presentation point never prompts.
     */
    fun balanceDidChange(holdings: List<Holding>, isServerLoaded: Boolean) {
        _state.update {
            if (it.holdings == holdings && it.isBalanceLoaded == isServerLoaded) {
                it
            } else {
                evaluate(it.copy(holdings = holdings, isBalanceLoaded = isServerLoaded))
            }
        }
    }

    /** Where a payment's balance refresh reads the server; the session sets it once at start. */
    fun setBalanceRefresher(refresher: AccessKeyBalanceRefresher) {
        this.refresher = refresher
    }

    /**
     * A request payment's wallet sheet is opening (spec, "Direct request payments"): the prompt
     * waits, at both presentation points, until [paymentDidEnd] and the balance refresh after it.
     * Pair every call with one [paymentDidEnd], whatever the payment's outcome.
     */
    fun paymentDidBegin() {
        _state.update {
            evaluate(it.copy(paymentsInFlight = it.paymentsInFlight + 1, paymentEpoch = it.paymentEpoch + 1))
        }
    }

    /**
     * A payment was sent, failed or was cancelled before a charge. When none is left in flight the
     * prompt keeps waiting for a balance refresh that starts now, and for the pending top-up record
     * to be read again, then reads the current balance.
     */
    fun paymentDidEnd() {
        var epoch = 0
        var generation = 0
        var last = false
        _state.update {
            if (it.paymentsInFlight == 0) {
                last = false
                it
            } else {
                val remaining = it.paymentsInFlight - 1
                last = remaining == 0
                epoch = it.paymentEpoch + 1
                generation = it.generation
                evaluate(
                    it.copy(
                        paymentsInFlight = remaining,
                        isBalanceRefreshOwed = it.isBalanceRefreshOwed || last,
                        paymentEpoch = epoch,
                    ),
                )
            }
        }
        if (last) scope.launch { refreshAfterPayment(generation, epoch) }
    }

    /**
     * Reads the pending top-up record and the server balances once, after a payment's result. The
     * result applies only while the account and the epoch are the ones it started under, so a
     * refresh that began before another payment is dropped. A refresh that fails leaves the prompt
     * waiting; the next foreground tries again.
     */
    private suspend fun refreshAfterPayment(generation: Int, epoch: Int) {
        val owner = _state.value.owner ?: return
        val pending = fetch { pendingTopUps.hasPendingForOpenRequest(owner) }
        val fresh = fetch { refresher?.refresh() }
        _state.update {
            if (it.generation != generation || it.paymentEpoch != epoch) {
                it
            } else {
                evaluate(
                    it.copy(
                        hasPendingTopUp = pending ?: it.hasPendingTopUp,
                        holdings = fresh ?: it.holdings,
                        isBalanceRefreshOwed = fresh == null,
                    ),
                )
            }
        }
    }

    /**
     * The app came to the foreground: the prompt may present over the restored screen, push asks
     * held after a completed prompt are released, a backup the store missed is stored again, and a
     * refresh a failed fetch left owed is tried again. A record still counting is read again, so
     * one that an offline launch couldn't judge stops blocking once its request is found ended.
     */
    fun appDidBecomeActive() {
        unsavedBackups.value.forEach { scope.launch { saveBackup(it) } }
        var reload = false
        var refresh = false
        var recheck = false
        val active = _state.updateAndGet {
            reload = it.isLoadFailed && it.owner != null
            refresh = it.isBalanceRefreshOwed && it.paymentsInFlight == 0
            recheck = it.hasPendingTopUp && it.paymentsInFlight == 0 && it.owner != null
            evaluate(it.copy(isAwaitingForegroundAfterPrompt = false, isForegroundArmed = true, isLoadFailed = false))
        }
        val owner = active.owner
        if (reload && owner != null) {
            scope.launch { load(owner, active.generation) }
            return
        }
        if (refresh) {
            scope.launch { refreshAfterPayment(active.generation, active.paymentEpoch) }
        } else if (recheck && owner != null) {
            scope.launch { recheckPending(owner, active.generation, active.paymentEpoch) }
        }
    }

    /**
     * Reads the pending top-up record again. The answer applies only under the account and epoch it
     * started with, and a read that fails leaves the record counting.
     */
    private suspend fun recheckPending(owner: String, generation: Int, epoch: Int) {
        val pending = fetch { pendingTopUps.hasPendingForOpenRequest(owner) } ?: return
        _state.update {
            if (it.generation != generation || it.paymentEpoch != epoch) it
            else evaluate(it.copy(hasPendingTopUp = pending))
        }
    }

    /** A processing screen or a settling payment is showing; the prompt waits until it ends. */
    fun beginSettling() {
        _state.update { it.copy(settlingScreens = it.settlingScreens + 1) }
    }

    /** Ends a hold from [beginSettling]. */
    fun endSettling() {
        _state.update { evaluate(it.copy(settlingScreens = maxOf(0, it.settlingScreens - 1))) }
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
     * [block], or null when it fails or doesn't answer in [FetchTimeout]. The record's read and
     * write, the pending top-up read and the balance refresh each get this bound, so a store or
     * server that never answers leaves the account as it was.
     */
    private suspend fun <T : Any> fetch(block: suspend () -> T?): T? = try {
        withTimeoutOrNull(FetchTimeout) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** How long a store or server call may take before it counts as failed. */
        val FetchTimeout: Duration = 15.seconds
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
     * Puts the account back to owing a backup, so the prompt can be exercised on a device. The
     * prompt then presents as soon as the account is funded at a presentation point.
     */
    fun resetForTesting() {
        var owner: String? = null
        _state.update {
            owner = it.owner
            if (it.owner == null) {
                it
            } else {
                evaluate(
                    it.copy(
                        record = AccessKeyBackupRecord.Required,
                        isPresenting = false,
                        isAwaitingForegroundAfterPrompt = false,
                    ),
                )
            }
        }
        owner?.let { reset ->
            unsavedBackups.update { it - reset }
            scope.launch { store.overwrite(reset, AccessKeyBackupRecord.Required) }
        }
    }

    /** Stores [record]; false when the store failed or didn't answer in time. */
    private suspend fun write(owner: String, record: AccessKeyBackupRecord): Boolean =
        fetch { store.write(owner, record); true } ?: false

    /**
     * Presents the prompt when the inputs allow it. A foreground arms the check over whatever
     * screen the app restored to, and the arm survives only while the answer can still turn out
     * yes: the record or first balance load is pending, a processing screen is settling, or the
     * account is eligible (funded and not backed up) behind an open sheet or a payment in flight.
     * Anything else spends it, so money that arrives later waits for the Groups root.
     */
    private fun evaluate(state: State): State {
        if (state.isPresenting) return state
        val input = state.presentation(atPresentationPoint = true)
        val canStillBeOwed = !state.isLoaded ||
            (state.owesBackup && (!state.isBalanceLoaded || state.settlingScreens > 0 || state.isEligible))
        val armed = state.isForegroundArmed && canStillBeOwed
        val settled = state.copy(isForegroundArmed = armed)
        val atPoint = AccessKeyBackupPolicy.atPresentationPoint(armed, settled.surface)
        return if (settled.isLoaded && AccessKeyFunding.shouldPresent(input.copy(atPresentationPoint = atPoint), UsdfMint)) {
            settled.copy(isPresenting = true)
        } else {
            settled
        }
    }
}
