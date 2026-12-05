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
     * The USDC, in its own base unit (6 digits), each sweep turned into Dollars, with the account it
     * belonged to. Emitted once the swap has returned success and the account's refreshed Dollars
     * balance is above what it was before the sweep, so a collector can show the deposit as in the
     * wallet. It follows [UsdcSweepMilestone.Swapped]. The balance is watched with no time limit
     * while the wait is live, so a deposit that is slow to show still emits; a watch that ends
     * because nobody is waiting emits nothing. [milestones] carries no amount.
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
                balance
            } ?: return@launch
            // When this sweep saw the USDC it is about to swap; a wait armed after this moment
            // can't have been waiting for it.
            val observedAt = clock()
            _milestones.tryEmit(UsdcSweepMilestone.UsdcSeen)

            // The Dollars the account held before this swap, so a balance that was already there
            // doesn't pass for the deposit.
            val preSweep = balancePoller.refreshedBalance(Mint.usdf)

            trace(tag = TAG, message = "Swapping $amount USDC to USDF", type = TraceType.Process)

            transactionOperations.swapUsdc(
                owner = owner,
                amount = amount,
            ).onSuccess {
                trace(tag = TAG, message = "USDC→USDF sweep completed")
                _milestones.tryEmit(UsdcSweepMilestone.Swapped)
                // Watched on its own job: a deposit that never shows must not keep the next sweep
                // from running, and the watch can outlast the sweep by as long as the wait is live.
                val ownerKey = owner.authorityPublicKey.base58()
                scope.launch { watchForCredit(ownerKey, preSweep, amount, observedAt) }
            }.onFailure { error ->
                trace(tag = TAG, message = "USDC→USDF sweep failed: ${error.message}", error = error)
            }
        }
    }

    /**
     * Watches the Dollars balance for the rise [usdcMicros] of swept USDC causes, then reports the
     * deposit. It never gives up while [owner]'s wait is live: the first [pollMaxAttempts] looks are
     * [pollInterval] apart, the rest [slowPollInterval], and once the wait is gone (a bill showed,
     * a logout, an account switch) the watch ends at its next look. It looks only while the app is
     * in the foreground and picks up on return. A look that fails, as it does offline, is
     * not a rise: the watch says nothing and looks again.
     */
    private suspend fun watchForCredit(owner: String, preSweep: Fiat, usdcMicros: Long, observedAt: Long) {
        var looks = 0
        while (true) {
            // Nothing is asked while the app is hidden.
            foreground.first { it }
            val fast = looks < pollMaxAttempts
            if (!fast && !isWaitLive(owner)) {
                trace(tag = TAG, message = "No longer waiting for the credit; stopped watching", type = TraceType.Log)
                return
            }
            val current = try {
                balancePoller.refreshedBalance(Mint.usdf)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                trace(tag = TAG, message = "USDF balance look failed: ${e.message}", type = TraceType.Log)
                null
            }
            if (current != null && current > preSweep) {
                _swept.tryEmit(SweptDeposit(owner = owner, usdcMicros = usdcMicros, observedAt = observedAt))
                return
            }
            looks++
            delay(if (looks < pollMaxAttempts) pollInterval else slowPollInterval)
        }
    }

    fun cancel() {
        // The sweep and every credit watch it started.
        scope.coroutineContext[Job]?.cancelChildren()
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
 * A sweep that turned [usdcMicros] of USDC into Dollars for [owner], the account's authority key in
 * base58. The wait that armed it matches on [owner], so another account's sweep can't end it.
 * [observedAt] is when the sweep saw that USDC, on [monotonicMillis]; a wait armed after it was not
 * waiting for this deposit. [usdcMicros] is the account's whole USDC balance at that moment, so
 * transfers that landed before the sweep read it are one deposit for their sum.
 */
data class SweptDeposit(val owner: String, val usdcMicros: Long, val observedAt: Long)

enum class UsdcSweepMilestone {
    /** The sweep found a nonzero USDC balance. */
    UsdcSeen,

    /** The USDC to USDF swap returned success. */
    Swapped,
}
