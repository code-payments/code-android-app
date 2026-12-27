package com.flipcash.shared.payments.withdrawal

import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.tokens.ApplicationScope
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.Fiat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** A withdrawal of [account] whose end isn't known yet. [amount] is null when its record can't be read. */
data class UnresolvedWithdrawal(val account: String, val amount: Fiat?, val startedAtMillis: Long)

/**
 * Withdraw v2's entry to [WithdrawalExecutor]. Reports each withdrawal's outcome to the shipped
 * `Withdrawal` event once (Q32), and acknowledges it only after that, so an outcome whose caller was
 * cancelled or killed first is reported by the next call that returns it. A pending outcome reports nothing.
 *
 * A swipe runs in the app's scope and not its screen's, so leaving Still Processing doesn't stop it. It ends
 * early only with the process or its session: signing the same account back in ends it too. [withdraw] is the
 * one way to send; everything else here reads.
 */
@Singleton
class WithdrawSubmission @Inject constructor(
    private val executor: WithdrawalExecutor,
    private val analytics: FlipcashAnalytics,
    private val userManager: UserManager,
    @param:ApplicationScope private val scope: CoroutineScope,
) {
    /** Compared by identity, so a swipe only ever clears its own. */
    private class Held(val item: UnresolvedWithdrawal, val running: Boolean)

    private val held = MutableStateFlow<Held?>(null)

    /** What a new withdrawal may draw on now. See [WithdrawalExecutor.availability]. */
    fun availability(): WithdrawalAvailability = executor.availability()

    /**
     * The swipe: authorizes, then submits that authorization once, for [owner] only. [onAuthorized] gets
     * the id to look it up by. A failure means nothing was sent: [authorize]'s own, or
     * [WithdrawalError.EarlierUnresolved] while an earlier withdrawal of this account has no end yet, or
     * [WithdrawalError.AccountChanged] once the session [owner] came from is over.
     *
     * Cancelling the caller leaves the withdrawal running. Its outcome then has no screen, so it counts as
     * [seen] once it is reported.
     */
    suspend fun withdraw(
        owner: AccountCluster,
        amount: Fiat,
        swipedAtMillis: Long,
        onAuthorized: (String) -> Unit = {},
        authorize: suspend () -> Result<WithdrawalAuthorization>,
    ): Result<WithdrawalOutcome> {
        if (!signedIn(owner)) return Result.failure(WithdrawalError.AccountChanged())
        val account = owner.withdrawalAccount
        val claim = Held(UnresolvedWithdrawal(account, amount, swipedAtMillis), running = true)
        val before = held.getAndUpdate { if (it.of(account)?.running == true) it else claim }.of(account)
        if (before?.running == true) return Result.failure(WithdrawalError.EarlierUnresolved())

        // Until the earlier withdrawal is known to have ended, it is what stays if this one stops.
        var left: Held? = before
        val run = scope.async(start = CoroutineStart.LAZY) {
            val earlier = attempting({ executor.reconcile(owner).also { if (signedIn(owner)) report(owner, it) } }) {
                return@async Result.failure(it)
            }
            // What was found is left as it was, for the session that is signed in now to report.
            if (!signedIn(owner)) return@async Result.failure(WithdrawalError.AccountChanged())
            if (earlier.isUnresolved) {
                if (earlier.accountChanged) return@async Result.failure(WithdrawalError.AccountChanged())
                left = before ?: keptItem(owner)?.let { Held(it, running = false) }
                return@async Result.failure(WithdrawalError.EarlierUnresolved())
            }
            left = null
            val authorization = attempting({ authorize() }) { Result.failure(it) }
                .getOrElse { return@async Result.failure(it) }
            if (!signedIn(owner)) return@async Result.failure(WithdrawalError.AccountChanged())
            onAuthorized(authorization.id)
            // Nothing in an exception from here on says the send didn't go out.
            val outcome = attempting({ submit(authorization, owner, swipedAtMillis) }) {
                WithdrawalOutcome.Pending(swipedAtMillis, it)
            }
            if (outcome.isUnresolved) left = Held(claim.item, running = false)
            Result.success(outcome)
        }
        val guard = scope.launch {
            // Misses the same account signing back in when nothing else about the state changed, since the two are
            // equal. Whatever the run does next asks for itself.
            userManager.state.first { it.cluster !== owner }
            run.cancel()
        }
        run.invokeOnCompletion {
            held.compareAndSet(claim, left)
            guard.cancel()
        }
        return try {
            run.await()
        } catch (e: CancellationException) {
            if (currentCoroutineContext().isActive) {
                Result.success(WithdrawalOutcome.Pending(swipedAtMillis, WithdrawalError.AccountChanged()))
            } else {
                seenUnattended(owner, run)
                throw e
            }
        }
    }

    /** Whether the session [owner] came from is still the signed-in one. A new one of the same account isn't. */
    private fun signedIn(owner: AccountCluster): Boolean = userManager.state.value.cluster === owner

    private fun seenUnattended(owner: AccountCluster, run: Deferred<Result<WithdrawalOutcome>>) {
        scope.launch { run.await().getOrNull()?.let { seen(owner, it) } }
    }

    /** See [WithdrawalExecutor.submit]. */
    internal suspend fun submit(
        authorization: WithdrawalAuthorization,
        owner: AccountCluster,
        swipedAtMillis: Long,
    ): WithdrawalOutcome = executor.submit(authorization, owner, swipedAtMillis).also { report(owner, it) }

    // A flow may outlive its session or overlap the next flow during a navigation transition.
    private val openFlows = MutableStateFlow(0)

    /** The withdrawal flow owns status checks until the entire v2 route closes or the account changes. */
    fun pauseEntryPolling(owner: AccountCluster, flowScope: CoroutineScope) {
        flowScope.launch(start = CoroutineStart.UNDISPATCHED) {
            openFlows.update { it + 1 }
            try {
                userManager.state.first { it.cluster !== owner }
            } finally {
                openFlows.update { it - 1 }
            }
        }
    }

    private val visibleProcessing = MutableStateFlow<UnresolvedWithdrawal?>(null)

    /** Only the resumed Money page displays this placeholder. Entry collectors alone show no result. */
    fun showingProcessing(startedAtMillis: Long): AutoCloseable {
        val owner = userManager.accountCluster ?: return AutoCloseable {}
        val item = held.value.of(owner.withdrawalAccount)?.item
            ?.takeIf { it.startedAtMillis == startedAtMillis } ?: return AutoCloseable {}
        visibleProcessing.value = item
        return AutoCloseable { visibleProcessing.compareAndSet(item, null) }
    }

    /** Money's processing row and both entry checks share one lookup loop for the signed-in account. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val unresolved: Flow<UnresolvedWithdrawal?> = userManager.state
        .map { it.cluster }
        .distinctUntilChangedBy { it?.withdrawalAccount }
        .flatMapLatest { owner -> if (owner == null) flowOf(null) else unresolved(owner) }
        .distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    private fun unresolved(owner: AccountCluster): Flow<UnresolvedWithdrawal?> = channelFlow {
        val own = held.map { it.of(owner.withdrawalAccount) }
        launch { own.collect { send(it?.item) } }
        combine(own, openFlows) { attempt, flows -> attempt?.running != true && flows == 0 }
            .distinctUntilChanged()
            .collectLatest { poll ->
                if (poll) while (openFlows.value == 0 && lookUp(owner)) delay(LOOK_UP_EVERY_MILLIS)
            }
    }

    /** One look at [owner]'s withdrawal for Money. True while it has no end. */
    private suspend fun lookUp(owner: AccountCluster): Boolean {
        val item = held.value.of(owner.withdrawalAccount)?.item
        val outcome = attempting({ reconcile(owner) }) { return true }
        // A result replayed for a different swipe is not the end of the row on screen.
        if (item != null && visibleProcessing.value === item && openFlows.value == 0) {
            when (outcome) {
                is WithdrawalOutcome.Sent -> if (outcome.startedAtMillis == item.startedAtMillis) seen(owner, outcome)
                is WithdrawalOutcome.Failed -> if (outcome.startedAtMillis == item.startedAtMillis) seen(owner, outcome)
                is WithdrawalOutcome.Pending, WithdrawalOutcome.Idle -> Unit
            }
        }
        return outcome.isUnresolved
    }

    /** Whether an earlier withdrawal of [owner] has no end yet, so a new one can't start. Only reads. */
    suspend fun blocks(owner: AccountCluster): Boolean =
        held.value.of(owner.withdrawalAccount)?.running == true ||
            attempting({ reconcile(owner).let { it.isUnresolved && !it.accountChanged } }) { true }

    /** Check Status for the withdrawal on [authorizationId]. Never submits. See [WithdrawalExecutor.status]. */
    suspend fun checkStatus(owner: AccountCluster, authorizationId: String): WithdrawalOutcome =
        tracking(owner) { executor.status(owner, authorizationId) }

    /** The read on returning to the app. Never submits. See [WithdrawalExecutor.reconcile]. */
    suspend fun reconcile(owner: AccountCluster): WithdrawalOutcome =
        tracking(owner) { executor.reconcile(owner) }

    /** Keeps [held] in step with what [read] found. A running swipe's own entry is left to it. */
    private suspend fun tracking(owner: AccountCluster, read: suspend () -> WithdrawalOutcome): WithdrawalOutcome {
        val current = held.value
        val before = current.of(owner.withdrawalAccount)
        val outcome = read().also { report(owner, it) }
        if (!outcome.isUnresolved) {
            if (before?.running == false) held.compareAndSet(before, null)
        } else if (before == null && !outcome.accountChanged) {
            keptItem(owner)?.let { held.compareAndSet(current, Held(it, running = false)) }
        }
        return outcome
    }

    /** The kept attempt as Money shows it. A record that can't be read may be a withdrawal in flight. */
    private suspend fun keptItem(owner: AccountCluster): UnresolvedWithdrawal? =
        when (val stored = executor.kept(owner)) {
            is StoredWithdrawal.Unreadable ->
                UnresolvedWithdrawal(owner.withdrawalAccount, amount = null, startedAtMillis = 0L)
            is StoredWithdrawal.Available -> stored.attempt?.let {
                val reviewed = it.authorization
                UnresolvedWithdrawal(reviewed.account, Fiat(reviewed.amountMicros, reviewed.currency), it.startedAtMillis)
            }
        }

    /**
     * The screen calls this once it shows [outcome]. Until then [reconcile] returns it again, so a process
     * that dies between the report and the screen doesn't lose the receipt.
     */
    suspend fun seen(owner: AccountCluster, outcome: WithdrawalOutcome) {
        when (outcome) {
            is WithdrawalOutcome.Sent -> executor.seen(owner, outcome.receipt.authorizationId, outcome.startedAtMillis)
            is WithdrawalOutcome.Failed -> executor.seen(owner, outcome.authorizationId, outcome.startedAtMillis)
            is WithdrawalOutcome.Pending, WithdrawalOutcome.Idle -> Unit
        }
    }

    /** What is kept for [owner]. See [WithdrawalExecutor.kept]. */
    suspend fun kept(owner: AccountCluster): StoredWithdrawal = executor.kept(owner)

    private suspend fun report(owner: AccountCluster, outcome: WithdrawalOutcome) {
        when (outcome) {
            is WithdrawalOutcome.Sent -> if (outcome.firstReport) {
                acknowledge(owner, outcome.receipt.authorizationId, outcome.startedAtMillis) {
                    analytics.track(TransferEvents.withdrawal(AnalyticsState.SUCCESS, outcome.amount.analytics, null))
                }
            }
            is WithdrawalOutcome.Failed -> if (outcome.firstReport) {
                acknowledge(owner, outcome.authorizationId, outcome.startedAtMillis) {
                    analytics.track(
                        TransferEvents.withdrawal(AnalyticsState.FAILURE, outcome.amount.analytics, outcome.cause?.analytics),
                    )
                }
            }
            is WithdrawalOutcome.Pending, WithdrawalOutcome.Idle -> Unit
        }
    }

    /** Runs to the end even when the caller is cancelled: the outcome is in hand and only has to be kept as taken. */
    private suspend fun acknowledge(owner: AccountCluster, authorizationId: String, startedAtMillis: Long, consume: () -> Unit) {
        withContext(NonCancellable) { executor.acknowledge(owner, authorizationId, startedAtMillis, consume) }
    }

    private companion object {
        const val LOOK_UP_EVERY_MILLIS = 10_000L

        fun Held?.of(account: String): Held? = this?.takeIf { it.item.account == account }

        val WithdrawalOutcome.isUnresolved: Boolean
            get() = this is WithdrawalOutcome.Pending ||
                this is WithdrawalOutcome.Failed && screen == WithdrawalScreen.StillProcessing

        /** The read was refused because another account is signed in, which says nothing about a withdrawal. */
        val WithdrawalOutcome.accountChanged: Boolean
            get() = this is WithdrawalOutcome.Pending && cause is WithdrawalError.AccountChanged

        inline fun <T> attempting(block: () -> T, onError: (Exception) -> T): T = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
        }
    }
}
