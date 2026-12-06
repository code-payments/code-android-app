package com.flipcash.app.core.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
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
import kotlin.concurrent.Volatile
import kotlin.time.Duration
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
 * shows the prompt while [State.isPresenting] is true. Every rule is in [AccessKeyBackupPolicy] and
 * [PushAskGate].
 */
class AccessKeyBackupCoordinator(
    private val store: AccessKeyBackupStore,
    private val scope: CoroutineScope,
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
        val settlingHolds: Int = 0,
        /** Bumped each time [open] switches accounts, so a late read or write can tell it is stale. */
        internal val generation: Int = 0,
        /** Whether [record] is the stored record for [owner]; false while the read is in flight. */
        val isLoaded: Boolean = false,
        internal val directPaymentHolds: Int = 0,
        /** True from a direct payment's start until its tail ends; balance updates are ignored. */
        internal val isInDirectPayment: Boolean = false,
        /** Bumped by every direct payment start and end, so an older tail's timer does nothing. */
        internal val directPaymentEpoch: Int = 0,
        /** A tail ended but its balance fetch failed; the next foreground tries again. */
        internal val isDirectPaymentCheckOwed: Boolean = false,
    ) {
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
    private var balanceCheck: (suspend () -> Boolean?)? = null

    private val _backups = MutableSharedFlow<AccessKeyBackupMethod>(extraBufferCapacity = 4)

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
        val generation = _state.updateAndGet {
            it.copy(
                generation = it.generation + 1,
                owner = owner,
                record = null,
                isLoaded = owner == null,
                isPresenting = false,
                isAwaitingForegroundAfterPrompt = false,
                isForegroundArmed = it.isForegroundArmed && (it.owner == null || it.owner == owner),
                directPaymentHolds = 0,
                isInDirectPayment = false,
                directPaymentEpoch = it.directPaymentEpoch + 1,
                isDirectPaymentCheckOwed = false,
            )
        }.generation
        if (owner == null) return
        val record = store.read(owner)
        _state.update {
            if (it.generation != generation) it else evaluate(it.copy(record = record, isLoaded = true))
        }
    }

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
     * Latches funding from a balance update, outside a direct payment and its tail. The record is
     * stored before the state moves, so a prompt never presents for a latch that a kill would lose;
     * a failed write leaves the account as it was.
     */
    suspend fun balanceDidChange(holdsBalance: Boolean) {
        val current = _state.value
        if (current.isInDirectPayment) return
        val owner = current.owner ?: return
        val updated = AccessKeyBackupPolicy.funded(current.record, holdsBalance) ?: return
        if (updated == current.record) return
        val generation = current.generation
        scope.async {
            if (!write(owner, updated)) return@async
            _state.update {
                val latched = AccessKeyBackupPolicy.funded(it.record, holdsBalance)
                if (it.generation != generation || latched == null || latched == it.record) {
                    it
                } else {
                    evaluate(it.copy(record = latched))
                }
            }
        }.await()
    }

    /**
     * The app came to the foreground: the prompt may present over the restored screen, push asks
     * held after a completed prompt are released, and a direct payment's failed balance check runs
     * again.
     */
    fun appDidBecomeActive() {
        val active = _state.updateAndGet {
            evaluate(it.copy(isAwaitingForegroundAfterPrompt = false, isForegroundArmed = true))
        }
        if (active.isDirectPaymentCheckOwed) scope.launch { checkBalanceAfterDirectPayment() }
    }

    /** A processing screen or a settling payment is showing; the prompt waits until it ends. */
    fun beginSettling() {
        _state.update { it.copy(settlingHolds = it.settlingHolds + 1) }
    }

    /** Ends a hold from [beginSettling]. */
    fun endSettling() {
        _state.update { evaluate(it.copy(settlingHolds = maxOf(0, it.settlingHolds - 1))) }
    }

    /**
     * Sets how the balance is read when a direct payment's tail ends: a fresh fetch that answers
     * whether the account holds money, or null when it could not be fetched. A cached balance would
     * be the wrong answer here, since it can still be the top-up seen before the spend's update.
     */
    fun setBalanceCheck(check: suspend () -> Boolean?) {
        balanceCheck = check
    }

    /**
     * A direct Google Pay request payment started (spec A2 row 3): money it adds passes straight
     * through to the request, so balance updates are ignored until its tail ends.
     */
    fun beginDirectPayment() {
        _state.update {
            it.copy(
                directPaymentHolds = it.directPaymentHolds + 1,
                isInDirectPayment = true,
                directPaymentEpoch = it.directPaymentEpoch + 1,
                isDirectPaymentCheckOwed = false,
            )
        }
    }

    /**
     * Ends a hold from [beginDirectPayment]. Updates stay ignored for [DirectPaymentTail], then the
     * balance is fetched once and counts if money is still held, such as a top-up a failed payment
     * left behind. A direct payment that starts meanwhile cancels the check.
     */
    fun endDirectPayment() {
        val ended = _state.updateAndGet {
            it.copy(
                directPaymentHolds = maxOf(0, it.directPaymentHolds - 1),
                isInDirectPayment = true,
                directPaymentEpoch = it.directPaymentEpoch + 1,
            )
        }
        if (ended.directPaymentHolds > 0) return
        val epoch = ended.directPaymentEpoch
        scope.launch {
            delay(DirectPaymentTail)
            var due = false
            _state.update {
                due = it.directPaymentEpoch == epoch && it.directPaymentHolds == 0
                if (due) it.copy(isInDirectPayment = false, isDirectPaymentCheckOwed = true) else it
            }
            if (due) checkBalanceAfterDirectPayment()
        }
    }

    /**
     * Applies a fresh balance once a direct payment's tail has ended. A fetch that fails latches
     * nothing and leaves the check owed for the next foreground.
     */
    private suspend fun checkBalanceAfterDirectPayment() {
        val holdsBalance = balanceCheck?.invoke() ?: return
        var applies = false
        _state.update {
            applies = it.isDirectPaymentCheckOwed && !it.isInDirectPayment
            if (applies) it.copy(isDirectPaymentCheckOwed = false) else it
        }
        if (applies) balanceDidChange(holdsBalance)
    }

    companion object {
        /** How long balance updates stay ignored after a direct payment ends. */
        val DirectPaymentTail: Duration = 10.seconds
    }

    /**
     * The Access Key was backed up. The record is stored before the account moves to backed up, so
     * a kill during the success state does not lose it, and the "Access Key Backed Up" event only
     * follows a stored record. Returns whether the account no longer owes a backup: false when the
     * write failed or no account is open, true when it was already backed up.
     */
    suspend fun recordBackup(method: AccessKeyBackupMethod): Boolean {
        val current = _state.value
        val owner = current.owner ?: return false
        if (!current.owesBackup) return true
        val generation = current.generation
        return scope.async {
            if (!write(owner, AccessKeyBackupRecord.BackedUp)) return@async false
            var moved = false
            _state.update {
                moved = it.generation == generation && it.owesBackup
                if (moved) it.copy(record = AccessKeyBackupRecord.BackedUp) else it
            }
            if (moved) _backups.tryEmit(method)
            moved || _state.value.let { it.generation == generation && !it.owesBackup }
        }.await()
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
        owner?.let { scope.launch { store.overwrite(it, record) } }
    }

    /** Stores [record]; false when the store failed. */
    private suspend fun write(owner: String, record: AccessKeyBackupRecord): Boolean = try {
        store.write(owner, record)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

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
