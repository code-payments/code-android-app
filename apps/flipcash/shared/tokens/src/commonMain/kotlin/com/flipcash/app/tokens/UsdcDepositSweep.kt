package com.flipcash.app.tokens

import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountFilter
import com.getcode.opencode.model.accounts.AccountType
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.utils.TraceType
import com.flipcash.libs.coroutines.DispatcherProvider
import com.getcode.utils.network.retryable
import com.getcode.utils.trace
import com.getcode.opencode.model.financial.Fiat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Singleton
class UsdcDepositSweep(
    private val transactionOperations: TransactionOperations,
    private val accountController: AccountController,
    private val balancePoller: BalancePoller,
    private val dispatchers: DispatcherProvider,
    private val maxRetries: Int = MAX_RETRIES,
    private val initialDelay: Duration = INITIAL_DELAY,
    private val backoffFactor: Double = BACKOFF_FACTOR,
    private val pollInterval: Duration = POLL_INTERVAL,
    private val pollMaxAttempts: Int = POLL_MAX_ATTEMPTS,
    private val slowPollInterval: Duration = SLOW_POLL_INTERVAL,
    private val foreground: Flow<Boolean> = processForeground,
    private val clock: () -> Long = ::monotonicMillis,
) {
    @Inject constructor(
        transactionOperations: TransactionOperations,
        accountController: AccountController,
        balancePoller: BalancePoller,
        dispatchers: DispatcherProvider,
    ) : this(
        transactionOperations = transactionOperations,
        accountController = accountController,
        balancePoller = balancePoller,
        dispatchers = dispatchers,
        maxRetries = MAX_RETRIES,
        initialDelay = INITIAL_DELAY,
        backoffFactor = BACKOFF_FACTOR,
        pollInterval = POLL_INTERVAL,
        pollMaxAttempts = POLL_MAX_ATTEMPTS,
        slowPollInterval = SLOW_POLL_INTERVAL,
        foreground = processForeground,
        clock = ::monotonicMillis,
    )

    private val scope = CoroutineScope(dispatchers.IO + SupervisorJob())
    private var activeJob: Job? = null

    /**
     * Whether [owner]'s wait for a deposit is still open (the base58 authority key of the account
     * that armed it). The watch for the credit that follows a swap keeps going past its first
     * [pollMaxAttempts] looks only while this says yes; `DepositWait` supplies it, since the wait
     * depends on this sweep and not the other way round.
     */
    @Volatile
    var isWaitLive: (owner: String) -> Boolean = { false }

    private val _milestones = MutableSharedFlow<UsdcSweepMilestone>(extraBufferCapacity = 2)

    /**
     * Each sweep's progress, whoever started it. A caller that finds a sweep already in flight
     * still sees that sweep's milestones here.
     */
    val milestones: SharedFlow<UsdcSweepMilestone> = _milestones.asSharedFlow()

    private val _swept = MutableSharedFlow<SweptDeposit>(extraBufferCapacity = 2)

    /**
     * The USDC, in its own base unit (6 digits), the sweeps turned into Dollars, with the account it
     * belonged to. One emission covers every sweep still owed: it comes once the Dollars balance has
     * risen past its pre-sweep level by at least their total, so a collector can show the deposit as
     * in the wallet. A partial rise emits nothing. It follows [UsdcSweepMilestone.Swapped]. The
     * balance is watched with no time limit while the wait is live, so a deposit that is slow to show
     * still emits; a watch that ends because nobody is waiting emits nothing. [milestones] carries
     * no amount.
     */
    val swept: SharedFlow<SweptDeposit> = _swept.asSharedFlow()

    /**
     * Looks for USDC in [owner]'s account and swaps what it finds; a call while a sweep is running
     * does nothing.
     *
     * With [retry] (the default) an empty account is read again with backoff, up to about a minute,
     * for a deposit that is known to be on its way. Without it the account is read once and the
     * sweep ends, for a caller that asks again on its own timer: the Deposit USDC screen, whose
     * cadence is then its own and not the backoff's gaps of up to 32 seconds.
     */
    fun execute(owner: AccountCluster, retry: Boolean = true) {
        if (activeJob?.isActive == true) return
        activeJob = scope.launch {
            // The start of the read that found the USDC. It is stamped before the read, not after
            // the response: a Copy that lands while the read is in flight can't have been waiting
            // for funds the read was already looking at.
            var observedAt = 0L
            val amount = retryable(
                maxRetries = if (retry) maxRetries else 1,
                delayDuration = initialDelay,
                backoffFactor = backoffFactor,
                // An empty account on a timer's single look is the normal case, not an error to trace.
                onError = { startTime ->
                    if (retry) {
                        trace(
                            tag = TAG,
                            message = "No USDC after $maxRetries attempts in ${startTime.elapsedNow().inWholeMilliseconds} ms",
                            type = TraceType.Error,
                        )
                    }
                },
            ) {
                val readStartedAt = clock()
                val usdcAccount = accountController.getAccount(
                    accountOwner = owner,
                    requestingOwner = owner,
                    filter = AccountFilter.MintAddress(Mint.usdc),
                ).getOrNull()?.takeIf { account ->
                    account.accountType == AccountType.AssociatedToken
                }

                usdcAccount?.let {
                    trace(tag = TAG, message = "USDC ATA found. => ${it.address.base58()}")
                } ?: trace(tag = TAG, message = "USDC ATA not found")

                val balance = usdcAccount?.balance ?: 0L
                check(balance > 0L) { "USDC balance <= 0. nothing to sweep" }
                observedAt = readStartedAt
                balance
            } ?: return@launch
            _milestones.tryEmit(UsdcSweepMilestone.UsdcSeen)

            // The Dollars the account held before this swap, so a balance that was already there
            // doesn't pass for the deposit.
            // A read that fails ends this attempt before the swap: the USDC stays where it is and
            // the next execute (the deposit screen's timer, or the next trigger) sweeps it.
            val preSweep = try {
                balancePoller.refreshedBalance(Mint.usdf)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                trace(
                    tag = TAG,
                    message = "USDF balance read before the swap failed; leaving the USDC for the next sweep: ${e.message}",
                    type = TraceType.Error,
                    error = e,
                )
                return@launch
            }

            trace(tag = TAG, message = "Swapping $amount USDC to USDF", type = TraceType.Process)

            transactionOperations.swapUsdc(
                owner = owner,
                amount = amount,
            ).onSuccess {
                trace(tag = TAG, message = "USDC→USDF sweep completed")
                _milestones.tryEmit(UsdcSweepMilestone.Swapped)
                // Watched off this job: a deposit that never shows must not keep the next sweep
                // from running, and the watch can outlast the sweep by as long as the wait is live.
                // One watch per account: a sweep that lands while it runs joins it.
                watchForCredit(owner.authorityPublicKey.base58(), PendingCredit(preSweep, amount, observedAt))
            }.onFailure { error ->
                trace(tag = TAG, message = "USDC→USDF sweep failed: ${error.message}", error = error)
            }
        }
    }

    /** A swept deposit whose Dollars have not shown yet. */
    private class PendingCredit(val preSweep: Fiat, val usdcMicros: Long, val observedAt: Long)

    /** [owner]'s one watch: the swept deposits it still owes a report for, oldest first. */
    private class CreditWatch {
        val pending = ArrayDeque<PendingCredit>()

        /** Looks made since the last deposit joined, so each deposit gets its own fast looks. */
        var looks = 0
        var job: Job? = null
    }

    private val watchLock = Any()
    private val watches = HashMap<String, CreditWatch>()

    /**
     * Adds [credit] to [owner]'s watch for the Dollars balance, starting the watch when none is
     * running. A second sweep that lands while it runs joins it, so there is never more than one
     * watch per account and every deposit it sees is reported, in order.
     */
    private fun watchForCredit(owner: String, credit: PendingCredit) {
        val toStart = synchronized(watchLock) {
            val watch = watches.getOrPut(owner) { CreditWatch() }
            watch.pending.addLast(credit)
            watch.looks = 0
            if (watch.job == null) {
                scope.launch(start = CoroutineStart.LAZY) { runWatch(owner, watch) }.also { watch.job = it }
            } else {
                null
            }
        }
        toStart?.start()
    }

    /**
     * Watches the Dollars balance for the rise the pending deposits cause, then reports them as one
     * credit for their total. The balance must rise past the oldest pending deposit's pre-sweep read
     * by at least that total, so a balance that was already there is not the deposit and a partial
     * rise reports nothing. It never gives up while [owner]'s
     * wait is live: the first [pollMaxAttempts] looks after a deposit joins are [pollInterval] apart,
     * the rest [slowPollInterval], and once the wait is gone (a bill showed, a logout, an account
     * switch) the watch ends at its next look. It looks only while the app is in the foreground and
     * picks up on return. A look that fails, as it does offline, is not a rise: the watch says
     * nothing and looks again. The watch ends when nothing is pending.
     */
    private suspend fun runWatch(owner: String, watch: CreditWatch) {
        try {
            while (true) {
                // Nothing is asked while the app is hidden.
                foreground.first { it }
                val fast = synchronized(watchLock) { watch.looks < pollMaxAttempts }
                if (!fast && !isWaitLive(owner)) {
                    // Leaves under the lock a joining sweep takes: one that joined since the check
                    // above gets its fast looks, and one that arrives after starts a new watch.
                    if (leaveIfSlow(owner, watch)) {
                        trace(tag = TAG, message = "No longer waiting for the credit; stopped watching", type = TraceType.Log)
                        return
                    }
                    continue
                }
                val current = try {
                    balancePoller.refreshedBalance(Mint.usdf)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    trace(tag = TAG, message = "USDF balance look failed: ${e.message}", type = TraceType.Log)
                    null
                }
                val delayFor = synchronized(watchLock) {
                    val oldest = watch.pending.firstOrNull()
                    if (current != null && oldest != null) {
                        // The swap returns what it was given and takes no fee, so the deposits
                        // pending are credited once the balance has risen past the oldest one's
                        // pre-sweep read by at least their total. Two deposits swept before the
                        // first credit are one report for the sum, never one for a partial rise.
                        val parts = watch.pending.map { SweptPart(it.usdcMicros, it.observedAt) }
                        val total = parts.fold(0L) { sum, part -> saturatingAdd(sum, part.usdcMicros) }
                        if (current.quarks - oldest.preSweep.quarks >= total) {
                            watch.pending.clear()
                            _swept.tryEmit(
                                SweptDeposit(
                                    owner = owner,
                                    usdcMicros = total,
                                    observedAt = parts.maxOf { it.observedAt },
                                    parts = parts,
                                ),
                            )
                        }
                    }
                    // Ending is decided under the lock a joining sweep takes, so none slips in unseen.
                    if (watch.pending.isEmpty()) {
                        if (watches[owner] === watch) watches.remove(owner)
                        return
                    }
                    watch.looks++
                    if (watch.looks < pollMaxAttempts) pollInterval else slowPollInterval
                }
                delay(delayFor)
            }
        } finally {
            // A cancelled watch leaves the map too; one that ended above is already gone.
            synchronized(watchLock) {
                if (watches[owner] === watch) watches.remove(owner)
            }
        }
    }

    /** Ends [watch] when it has had all its fast looks, and says whether it did. */
    private fun leaveIfSlow(owner: String, watch: CreditWatch): Boolean = synchronized(watchLock) {
        if (watch.looks < pollMaxAttempts) return@synchronized false
        if (watches[owner] === watch) watches.remove(owner)
        true
    }

    /**
     * Pauses for the background: ends a sweep that is still looking for USDC, and leaves every
     * watch for a credit as it is, with its pending deposits. A watch asks nothing while the app is
     * hidden ([foreground]) and carries on when it returns, so a deposit swept just before the user
     * left still gets its bill. It ends only when the wait settles or on [cancel].
     */
    fun pause() {
        activeJob?.cancel()
        activeJob = null
    }

    /** Stops the sweep and every watch, dropping what they owe: a logout or an account switch. */
    fun cancel() {
        // The sweep and every credit watch it started.
        scope.coroutineContext[Job]?.cancelChildren()
        synchronized(watchLock) { watches.clear() }
        activeJob = null
    }

    companion object {
        private const val TAG = "UsdcDepositSweep"
        // Solana (Alpenglow) finalizes faster, so retry sooner. Waits are 1s doubling across 7 tries
        // (~63s of waiting vs ~75s before) and the post-sweep poll covers the same 60s at 1s.
        internal const val MAX_RETRIES = 7
        internal val INITIAL_DELAY = 1.seconds
        internal const val BACKOFF_FACTOR = 2.0
        internal val POLL_INTERVAL = 1.seconds
        internal const val POLL_MAX_ATTEMPTS = 60

        // After the first minute of looks the wait goes on at a slower cadence, with no end.
        internal val SLOW_POLL_INTERVAL = 10.seconds
    }
}

/**
 * The USDC that turned into Dollars for [owner], the account's authority key in base58, as one
 * credit. The wait that armed it matches on [owner], so another account's sweep can't end it.
 * [usdcMicros] is the total of every sweep behind the credit (each sweep swaps the account's whole
 * USDC balance, so transfers that landed before it read are one deposit for their sum). [observedAt]
 * is the latest moment a sweep saw its USDC, on [monotonicMillis], taken before the account read.
 */
data class SweptDeposit(
    val owner: String,
    val usdcMicros: Long,
    val observedAt: Long,
    /**
     * The sweeps behind one credit, each with the moment it saw its USDC. [usdcMicros] is their
     * sum and [observedAt] the latest. The wait counts only the parts that saw their USDC after it
     * was armed, so a deposit that was already there is not billed on a later copy.
     */
    val parts: List<SweptPart> = listOf(SweptPart(usdcMicros, observedAt)),
)

/** One sweep inside a [SweptDeposit]: [usdcMicros] it swapped, seen at [observedAt]. */
data class SweptPart(val usdcMicros: Long, val observedAt: Long)

internal fun saturatingAdd(a: Long, b: Long): Long {
    val sum = a + b
    return if (((a xor sum) and (b xor sum)) < 0) Long.MAX_VALUE else sum
}

enum class UsdcSweepMilestone {
    /** The sweep found a nonzero USDC balance. */
    UsdcSeen,

    /** The USDC to USDF swap returned success. */
    Swapped,
}
