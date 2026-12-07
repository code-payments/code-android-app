package com.flipcash.app.deposit.internal

import android.content.ClipboardManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.core.extensions.setText
import com.flipcash.app.tokens.DepositWait
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.ResourceUsdcDepositStrings
import com.flipcash.app.tokens.UsdcDepositSuggestionFormatter
import com.flipcash.app.tokens.UsdcDepositSweep
import com.flipcash.app.tokens.currencyOrNull
import com.flipcash.app.tokens.toSuggestion
import com.flipcash.app.tokens.usdRateOrNull
import com.flipcash.features.deposit.R
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.CollectionFunder
import com.flipcash.shared.payments.request.CollectionFundingPlanner
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.util.resources.ResourceHelper
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The Deposit USDC screen: the owner authority's Solana address, what the request needs deposited, and
 * the wait that starts once the address is copied.
 *
 * Copying makes the snapshot again at the app's current rate, then arms the app-scoped [DepositWait]
 * at that snapshot's rate (the card shows the same snapshot), so the bill still shows if this
 * screen is left. While the screen is in the foreground ([onForegroundChanged]) it asks the sweep
 * for the deposit on arrival and every [POLL_INTERVAL], armed or not, with one account read per
 * tick (as iOS polls on a fixed timer); the sweep ignores a call while a sweep is running.
 */
@HiltViewModel(assistedFactory = UsdcDepositViewModel.Factory::class)
internal class UsdcDepositViewModel @AssistedInject constructor(
    @Assisted private val purpose: DepositUsdcPurpose,
    private val userManager: UserManager,
    private val clipboardManager: ClipboardManager,
    private val resources: ResourceHelper,
    private val analytics: FlipcashAnalytics,
    private val wait: DepositWait,
    private val sweep: UsdcDepositSweep,
    private val payments: CollectionFundingPlanner,
    private val funder: CollectionFunder,
    private val dispatchers: DispatcherProvider,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(purpose: DepositUsdcPurpose): UsdcDepositViewModel
    }

    /** What the screen draws. */
    data class State(
        val address: String,
        /** The card's label, amount and breakdown; null on the Money tab, which asks for no amount. */
        val card: Card?,
        val isCopied: Boolean,
        val isWaiting: Boolean,
        /**
         * A deposit landed but could not be restated for the bill: the screen offers a retry in place
         * of the waiting badge.
         */
        val restatementFailed: Boolean = false,
        /** A retry is running: the row is dimmed and ignores taps until it ends. */
        val isRetrying: Boolean = false,
        val isMoney: Boolean,
    )

    data class Card(
        val label: String,
        val amount: String,
        val includes: String?,
    )

    /** One-shot instructions for the screen. */
    sealed interface Effect {
        /** The armed wait ended with no bill to show: close as Put in Wallet does. */
        data object Close : Effect
    }

    private val localState = MutableStateFlow(LocalState())
    private val _effects = Channel<Effect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private val address: String =
        userManager.accountCluster?.authorityPublicKey?.base58().orEmpty()

    /**
     * The one snapshot the card and the armed rate both read: the payload the screen opened with,
     * made again at the app's rate each time the address is copied.
     */
    private var snapshot: DepositUsdcPurpose = purpose

    private fun cardFor(purpose: DepositUsdcPurpose): Card? = (purpose as? DepositUsdcPurpose.Request)?.let { request ->
        val currency = request.currencyOrNull()
        if (currency == null) {
            null
        } else {
            val formatter = UsdcDepositSuggestionFormatter(
                currency = currency,
                minorDigits = currency.fractionDigits,
                strings = ResourceUsdcDepositStrings(resources),
            )
            val suggestion = request.toSuggestion()
            Card(
                label = formatter.cardLabel(suggestion),
                amount = formatter.cardAmount(suggestion),
                includes = formatter.includesLine(suggestion),
            )
        }
    }

    private val card: Card? = cardFor(purpose)

    val state: StateFlow<State> = combine(localState, wait.state) { local, waiting ->
        State(
            address = address,
            card = local.card ?: card,
            isCopied = local.isCopied,
            isWaiting = waiting.armed != null,
            restatementFailed = waiting.unrestated?.owner == address,
            isRetrying = local.isRetrying,
            isMoney = purpose is DepositUsdcPurpose.Money,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = State(
            address = address,
            card = card,
            isCopied = false,
            isWaiting = wait.state.value.armed != null,
            isMoney = purpose is DepositUsdcPurpose.Money,
        ),
    )

    private var resetJob: Job? = null
    private var pollJob: Job? = null

    init {
        // The wait ends with no bill and nothing to retry when it was cleared some other way (a
        // logout): close the screen as Put in Wallet would. A bill that exists is the host's to close,
        // and a landed deposit that couldn't be restated keeps the screen open on the retry row.
        viewModelScope.launch {
            var wasArmed = false
            wait.state.collect { now ->
                val armed = now.armed != null
                if (wasArmed && !armed && now.receipt == null && now.unrestated == null) {
                    _effects.trySend(Effect.Close)
                }
                wasArmed = armed
            }
        }
    }

    /** Copies the address and arms the wait at the snapshot's rate; Money reads the held rate (see [armedRate]). */
    fun copyAddress() {
        if (address.isEmpty()) return
        clipboardManager.setText(
            text = address,
            label = resources.getString(R.string.title_clipboardLabelDepositAddress),
        )
        analytics.track(AddMoneyEvents.addressCopied(Mint.usdc.base58()))

        val (request, refreshed) = refreshSnapshot()

        val (currency, rate) = armedRate()
        if (currency != null && rate != null) {
            // Armed again on every copy, so the wait always reads the newest snapshot. The address is
            // the signed-in account's key, so only this account's sweep ends the wait.
            wait.arm(owner = address, currency = currency, usdRate = rate)
        }

        localState.update {
            it.copy(
                isCopied = true,
                card = if (refreshed != null && refreshed != request) cardFor(refreshed) else it.card,
            )
        }
        resetJob?.cancel()
        resetJob = viewModelScope.launch(dispatchers.Default) {
            delay(COPIED_RESET)
            localState.update { it.copy(isCopied = false) }
        }
    }

    /**
     * The currency and rate the wait is armed with at this Copy. A Money payload is read fresh: its
     * rate is the one held when the wallet row was tapped, so this re-reads the rate the app holds now
     * (memory only, no fetch), and with none usable the bill is USD at 1:1. As on iOS
     * (`UsdcDepositScreen.copied`, `MoneyDepositBill.rate`). Any other payload arms at its snapshot.
     */
    private fun armedRate(): Pair<CurrencyCode?, Rational?> {
        val current = snapshot
        if (current !is DepositUsdcPurpose.Money) return current.currencyOrNull() to current.usdRateOrNull()
        val currency = current.currencyOrNull() ?: return CurrencyCode.USD to USD_PAR
        val held = payments.heldRate(currency) ?: return CurrencyCode.USD to USD_PAR
        return currency to held
    }

    /**
     * The rate can move while the screen is open: makes the snapshot again at the app's rate now, so
     * the card and the wait's armed rate agree on it. This re-reads the rate the app holds; it
     * fetches nothing. The funder quotes it, so the sources funding left out stay out, as in the
     * offer the screen opened with. Returns the snapshot before and the one it was made again as
     * (null when there is none or it did not change).
     */
    private fun refreshSnapshot(): Pair<DepositUsdcPurpose.Request?, DepositUsdcPurpose.Request?> {
        val request = snapshot as? DepositUsdcPurpose.Request
        val refreshed = request?.let(funder::refreshed)
        if (refreshed != null && refreshed != request) {
            snapshot = refreshed
        }
        return request to refreshed
    }

    /**
     * The retry row's tap: restates the landed deposit at the rate the app holds now. A bill shows
     * when it fits; otherwise the row stays.
     */
    fun retryRestatement() {
        val unrestated = wait.state.value.unrestated?.takeIf { it.owner == address } ?: return
        if (localState.value.isRetrying) return
        localState.update { it.copy(isRetrying = true) }
        viewModelScope.launch(dispatchers.Default) {
            try {
                // The rate the app holds now; with none usable, the deposit restates in USD at 1:1.
                val held = payments.heldRate(unrestated.currency)
                if (held != null) {
                    wait.retryRestatement(currency = unrestated.currency, usdRate = held)
                } else {
                    wait.retryRestatement(currency = CurrencyCode.USD, usdRate = USD_PAR)
                }
            } finally {
                localState.update { it.copy(isRetrying = false) }
            }
        }
    }

    /**
     * The screen reports whether it is in the foreground. While it is, the deposit is looked for at
     * once and then every [POLL_INTERVAL], whether or not the address has been copied: money sent
     * before the copy, or from a wallet that never touched the clipboard, still lands. In the
     * background nothing is asked.
     */
    fun onForegroundChanged(foreground: Boolean) {
        if (foreground) startPolling() else stopPolling()
    }

    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = viewModelScope.launch(dispatchers.Default) {
            while (true) {
                sweepIfNeeded()
                delay(POLL_INTERVAL)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    // Mirrors `DepositDelegate.sweepIfNeeded`, which the session interface doesn't expose.
    private fun sweepIfNeeded() {
        val owner = userManager.accountCluster ?: return
        // One look per tick: the tick is this screen's cadence, not the sweep's backoff.
        if (userManager.authState.canAccessAuthenticatedApis) sweep.execute(owner, retry = false)
    }

    override fun onCleared() {
        resetJob?.cancel()
        stopPolling()
        // A failed restatement stays in the wait: the next visit shows the retry row again.
        super.onCleared()
    }

    private data class LocalState(
        val isCopied: Boolean = false,
        val card: Card? = null,
        val isRetrying: Boolean = false,
    )

    internal companion object {
        private val USD_PAR = requireNotNull(Rational.parse("1"))

        val COPIED_RESET = 1500.milliseconds
        val POLL_INTERVAL = 5.seconds
    }
}
