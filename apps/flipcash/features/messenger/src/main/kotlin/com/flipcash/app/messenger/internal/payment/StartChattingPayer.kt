package com.flipcash.app.messenger.internal.payment

import androidx.annotation.StringRes
import com.flipcash.analytics.AddMoneySource
import com.flipcash.analytics.Amount
import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.tokens.TokenSyncState
import com.flipcash.features.messenger.R
import com.flipcash.services.models.TipAction
import com.flipcash.services.models.TipOrigin
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.minus
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds

/** How long a payer's method choice waits for the server flags on a cold start. */
private val ONRAMP_SETTLE_TIMEOUT = 5.seconds

/** How long a confirmed payment waits to read the wallet or the price before giving up unpaid. */
private val BALANCE_TIMEOUT = 2.seconds

/** How long a confirmed payment waits for fresh rates, or for the wallet's first sync. */
private val PRICING_TIMEOUT = 10.seconds

/**
 * The money side of paying a recipient's fee to start a chat: the gate before anything is offered,
 * and the payment itself. Lifted out of `ChatViewModel` so the chat and the other-user profile
 * share one copy of the alerts and the checks.
 *
 * Nothing here navigates. An alert's action calls back into the caller, which owns where "Add
 * Money" and "Discover Currencies" lead.
 */
internal interface StartChattingPayer {

    /** The token the sender's payment would come from. */
    fun observeSelectedToken(): Flow<Token>

    /**
     * Whether the sender holds anything to pay with. When not, an alert has been raised offering
     * the way out and the caller should stop: [onAddMoney] for an empty account,
     * [onDiscoverCurrencies] for one that only holds reserves. [noBalanceMessage] is the empty
     * account alert's subtitle.
     */
    suspend fun mayProceed(
        onAddMoney: () -> Unit,
        onDiscoverCurrencies: () -> Unit,
        @StringRes noBalanceMessage: Int = R.string.description_noBalanceYetToSend,
    ): Boolean

    /** Over balance, with something in the account. [onAddMoney] is the alert's action. */
    fun presentInsufficientBalance(
        onAddMoney: () -> Unit,
        @StringRes message: Int = R.string.description_insufficientBalanceToUse,
    )

    /** The deposit screen to open for an "Add Money" action, or null when there is none to open. */
    suspend fun depositRoute(): AppRoute?

    /**
     * True only when the Coinbase onramp is known to be off for this account. False while the
     * server flags are still loading, so an account that does get the onramp never sees the
     * deposit-USDC path in that window.
     */
    fun onRampIsOff(): Boolean

    /**
     * Waits (a few seconds at most) until [onRampIsOff] is an answer, which it is not on a cold
     * start while the server flags load. A caller that routes a short payer by it awaits this
     * first, so an account whose onramp is off is not sent to Google Pay because it asked early.
     * Returns whether it settled. On timeout it returns false and [onRampIsOff] keeps its "not off"
     * default, which is not an answer: the caller routes such a payer as off, so it is not sent to
     * a top-up the flags never confirmed it may use.
     */
    suspend fun awaitOnRampSettled(): Boolean

    /** [onRampIsOff] as it changes, starting with its current value. */
    fun onRampIsOffChanges(): Flow<Boolean>

    /**
     * Pays [fee] to [recipient] from the selected token, the payment that opens the DM with them.
     *
     * [origin] is the profile the payment was made from, and decides what the payment is: a tip
     * when the profile came from a Flipcard ([ProfileOrigin.Scan], a scan or a tip-card link), a
     * send from anywhere else. The server stores that action on the cash message, so it is what
     * the DM's first bubble reads as on both ends.
     *
     * A failure that is a [PaymentBlocked] has already told the user why (balance, limit, stale
     * rates); any other failure has not, and is the caller's to present. A caller that says the
     * balance is short in its own words passes [onShortfall], which is given the missing amount in
     * place of the alert.
     *
     * With a [consent] the payment is held to what the sender confirmed: the account, token, price
     * and offer it names, read again as the money leaves, else [ConsentChanged]. It also waits on
     * nothing without a limit before submitting, and reports every failure before submission as one
     * that paid nothing ([ConsentChanged], [PaymentBlocked] or [NotSubmitted]).
     */
    suspend fun pay(
        recipient: ID,
        fee: Fiat,
        origin: ProfileOrigin,
        onAddMoney: () -> Unit,
        onShortfall: ((Fiat) -> Unit)? = null,
        consent: Consent? = null,
    ): Result<ChatId?>

    /** What the sender saw when they confirmed. */
    class Consent(
        /** The account that confirmed it. */
        val owner: ID,
        /** The token on screen, null when none had loaded. */
        val mint: Mint?,
        /** Whether the price is still the one the sender saw, emitting once it is known. */
        val priceHolds: Flow<Boolean>,
        /**
         * Whether the price is the one the sender saw at the instant of the call. [priceHolds]
         * answers once the price is known; this confirms that answer as the money leaves.
         */
        val priceHoldsNow: () -> Boolean,
        /** Whether what was confirmed is still on screen. */
        val stillOffered: () -> Boolean,
    )

    /** A payment that was stopped by a check, after the user was told. Not worth a second message. */
    class PaymentBlocked : Exception()

    /** Stopped because what would be paid is no longer what the sender confirmed. */
    class ConsentChanged : Exception()

    /** A failure before the payment was submitted: nothing was paid. */
    class NotSubmitted(cause: Throwable? = null) : Exception(cause)
}

internal class DefaultStartChattingPayer @Inject constructor(
    private val tokenCoordinator: TokenCoordinator,
    private val exchange: Exchange,
    private val userManager: UserManager,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val tipPaymentDelegate: TipPaymentDelegate,
    private val purchaseMethodController: PurchaseMethodController,
    private val analytics: FlipcashAnalytics,
    private val resources: ResourceHelper,
) : StartChattingPayer {

    override fun observeSelectedToken(): Flow<Token> =
        tokenCoordinator.observeSelectedTokenMint()
            .flatMapLatest { mint ->
                tokenCoordinator.tokenBalances.map { tokens ->
                    tokens.find { it.token.address == mint }?.token
                }
            }
            .filterNotNull()

    override suspend fun mayProceed(
        onAddMoney: () -> Unit,
        onDiscoverCurrencies: () -> Unit,
        @StringRes noBalanceMessage: Int,
    ): Boolean {
        if (tokenCoordinator.hasGiveableBalance()) return true
        if (!tokenCoordinator.hasBalance()) {
            presentAddMoney(onAddMoney, noBalanceMessage)
        } else {
            presentDiscoverCurrencies(onDiscoverCurrencies)
        }
        return false
    }

    override fun presentInsufficientBalance(onAddMoney: () -> Unit, @StringRes message: Int) {
        BottomBarManager.showInfo(
            title = resources.getString(R.string.title_insufficientBalance),
            message = resources.getString(message),
            actions = listOf(
                BottomBarAction(text = resources.getString(R.string.action_addMoney)) { onAddMoney() },
            ),
            showCancel = true,
        )
    }

    override fun onRampIsOff(): Boolean = purchaseMethodController.state.value.coinbaseOnRampOff

    override suspend fun awaitOnRampSettled(): Boolean {
        val settled = withTimeoutOrNull(ONRAMP_SETTLE_TIMEOUT) {
            purchaseMethodController.state.first { it.coinbaseOnRampSettled }
        } != null
        if (!settled) {
            trace(
                tag = "OnRamp",
                message = "Onramp eligibility did not settle within $ONRAMP_SETTLE_TIMEOUT; routing as off",
                type = TraceType.Error,
            )
        }
        return settled
    }

    override fun onRampIsOffChanges(): Flow<Boolean> =
        purchaseMethodController.state.map { it.coinbaseOnRampOff }.distinctUntilChanged()

    override suspend fun depositRoute(): AppRoute? {
        analytics.track(AddMoneyEvents.opened(AddMoneySource.CHAT))
        return purchaseMethodController.presentDepositOptions()
    }

    override suspend fun pay(
        recipient: ID,
        fee: Fiat,
        origin: ProfileOrigin,
        onAddMoney: () -> Unit,
        onShortfall: ((Fiat) -> Unit)?,
        consent: StartChattingPayer.Consent?,
    ): Result<ChatId?> {
        if (consent == null) {
            return submit(recipient, fee, origin, onAddMoney, onShortfall, consent = null, onSubmit = {})
        }
        var submitted = false
        val result = try {
            submit(recipient, fee, origin, onAddMoney, onShortfall, consent) { submitted = true }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        return when (val error = result.exceptionOrNull()) {
            null,
            is CancellationException,
            is StartChattingPayer.PaymentBlocked,
            is StartChattingPayer.ConsentChanged -> result
            else -> if (submitted) result else Result.failure(StartChattingPayer.NotSubmitted(error))
        }
    }

    private suspend fun submit(
        recipient: ID,
        fee: Fiat,
        origin: ProfileOrigin,
        onAddMoney: () -> Unit,
        onShortfall: ((Fiat) -> Unit)?,
        consent: StartChattingPayer.Consent?,
        onSubmit: () -> Unit,
    ): Result<ChatId?> {
        val owner = userManager.accountCluster
            ?: return Result.failure(IllegalStateException("no account"))
        if (consent != null && userManager.accountId != consent.owner) {
            return Result.failure(StartChattingPayer.ConsentChanged())
        }
        val token = if (consent == null) {
            observeSelectedToken().first()
        } else {
            confirmedToken(consent, owner, fee, onAddMoney, onShortfall)
                .getOrElse { return Result.failure(it) }
        }
        val rate = exchange.preferredRate
        val balance = tokenCoordinator.balanceForToken(token)

        // A fee can be priced in another currency than the preferred one (no rate when it was
        // localized), and amounts only compare within one.
        val priced = fee.pricedIn(rate) ?: return Result.failure(StartChattingPayer.NotSubmitted())
        val spendable = balance.convertingTo(rate)
        if (priced.valueGreaterThan(spendable)) {
            if (onShortfall != null) onShortfall(priced - spendable) else presentInsufficientBalance(onAddMoney)
            return Result.failure(StartChattingPayer.PaymentBlocked())
        }
        // USD and the preferred currency price as they are; a third currency is restated first.
        val charged = if (fee.currencyCode == CurrencyCode.USD || fee.currencyCode == rate.currency) {
            fee
        } else {
            priced.roundedUp()
        }
        if (tipPaymentDelegate.exceedsSendLimit(charged)) {
            BottomBarManager.showAlert(
                resources.getString(R.string.error_title_sendLimitReached),
                resources.getString(R.string.error_description_sendLimitReached),
            )
            return Result.failure(StartChattingPayer.PaymentBlocked())
        }

        val price = suspend {
            verifiedFiatCalculator.compute(amount = charged, token = token, balance = balance, rate = rate)
        }
        // Fresh rates can be awaited from a stream that never answers; a confirmed swipe gives up.
        val computed = if (consent == null) {
            price()
        } else {
            withTimeoutOrNull(PRICING_TIMEOUT) { price() }
                ?: return Result.failure(StartChattingPayer.NotSubmitted())
        }
        val verifiedFiat = computed.getOrElse { error ->
            val (title, message) = when (error) {
                is ComputeVerifiedFiatError.AmountBelowMinimum ->
                    R.string.error_title_amountTooSmall to R.string.error_description_amountTooSmall
                else -> R.string.error_title_staleRates to R.string.error_description_staleRates
            }
            BottomBarManager.showAlert(
                title = resources.getString(title),
                message = resources.getString(message),
            )
            return Result.failure(StartChattingPayer.PaymentBlocked())
        }
        // The transfer refuses this too, but only after the point where it counts as submitted.
        if (consent != null && verifiedFiat.verifiedState == null) {
            return Result.failure(StartChattingPayer.NotSubmitted())
        }

        val action = if (origin == ProfileOrigin.Scan) TipAction.TIP else TipAction.SEND
        val source = owner.withTimelockForToken(token)
        // FLIPCARD on the wire for every opener: the server is known to accept SEND with it, and
        // CHAT on an opening payment is unconfirmed.
        val wireOrigin = TipOrigin.TIPCARD
        val result = if (consent == null) {
            tipPaymentDelegate.send(recipient, verifiedFiat, token, source, wireOrigin, action)
        } else {
            // Reading the token suspends, so the read alone can be a turn old when it returns. The
            // mark taken before it is compared again in commit, where nothing suspends.
            var selection: Long? = null
            tipPaymentDelegate.sendGuarded(
                recipient, verifiedFiat, token, source, wireOrigin, action,
                commit = {
                    if (!agreedNow(consent, owner, selection)) throw StartChattingPayer.ConsentChanged()
                    onSubmit()
                },
            ) {
                selection = tokenCoordinator.selectionStamp()
                if (selection == null || !stillAgreed(consent, owner)) {
                    throw StartChattingPayer.ConsentChanged()
                }
            }
        }
        if (result.exceptionOrNull() is StartChattingPayer.ConsentChanged) return result
        val sentAmount = verifiedFiat.localFiat.analytics
        val sent = { state: AnalyticsState, amount: Amount, error: String? ->
            when (action) {
                TipAction.TIP -> TransferEvents.sentTip(state, amount, error)
                TipAction.SEND -> TransferEvents.sentCash(state, amount, error, SendContext.DIRECT)
            }
        }
        analytics.track(
            result.fold(
                onSuccess = { sent(AnalyticsState.SUCCESS, sentAmount, null) },
                onFailure = { sent(AnalyticsState.FAILURE, sentAmount, it.analytics) },
            )
        )
        return result
    }

    /**
     * Whether everything [consent] names still holds. The token and price are read together; the
     * account and the offer are read after them, with nothing suspending in between or after.
     */
    private suspend fun stillAgreed(
        consent: StartChattingPayer.Consent,
        paying: AccountCluster,
    ): Boolean {
        val tokenAndPrice = withTimeoutOrNull(BALANCE_TIMEOUT) {
            combine(tokenCoordinator.observeSelectedTokenMint(), consent.priceHolds) { mint, priceHolds ->
                mint == consent.mint && priceHolds
            }.first()
        } == true
        return tokenAndPrice &&
            userManager.accountId == consent.owner &&
            userManager.accountCluster == paying &&
            consent.stillOffered()
    }

    /**
     * Whether what [stillAgreed] found still holds, read without suspending: the selected token has
     * not been written since [selection] was taken, and the price, account and offer are as agreed.
     */
    private fun agreedNow(
        consent: StartChattingPayer.Consent,
        paying: AccountCluster,
        selection: Long?,
    ): Boolean =
        selection != null &&
            tokenCoordinator.selectionStamp() == selection &&
            consent.priceHoldsNow() &&
            userManager.accountId == consent.owner &&
            userManager.accountCluster == paying &&
            consent.stillOffered()

    /** The token the sender confirmed, or why it can't be paid with. */
    private suspend fun confirmedToken(
        consent: StartChattingPayer.Consent,
        paying: AccountCluster,
        fee: Fiat,
        onAddMoney: () -> Unit,
        onShortfall: ((Fiat) -> Unit)?,
    ): Result<Token> {
        var balances = withTimeoutOrNull(BALANCE_TIMEOUT) { tokenCoordinator.tokenBalances.first() }
            ?: return Result.failure(StartChattingPayer.NotSubmitted())
        // Empty before the first sync, or after one that could not read an account holding money,
        // is unknown, not zero: fetch it before calling it short.
        val unknown = tokenCoordinator.syncState.value != TokenSyncState.Synced || tokenCoordinator.hasUnreadFunds()
        if (!tokenCoordinator.hasBalance() && unknown) {
            val synced = withTimeoutOrNull(PRICING_TIMEOUT) { tokenCoordinator.refresh() } == true
            if (!synced) return Result.failure(StartChattingPayer.NotSubmitted())
            balances = withTimeoutOrNull(BALANCE_TIMEOUT) { tokenCoordinator.tokenBalances.first() }
                ?: return Result.failure(StartChattingPayer.NotSubmitted())
        }
        // An empty wallet has no token to select, so waiting for one would never end.
        if (!tokenCoordinator.hasBalance()) {
            // Money the fetch still could not read is not a shortfall: nothing is known to be missing.
            if (tokenCoordinator.hasUnreadFunds()) return Result.failure(StartChattingPayer.NotSubmitted())
            if (onShortfall != null) {
                onShortfall(fee.pricedIn(exchange.preferredRate) ?: fee)
            } else {
                presentInsufficientBalance(onAddMoney)
            }
            return Result.failure(StartChattingPayer.PaymentBlocked())
        }
        val token = balances.find { it.token.address == consent.mint }?.token
        if (token == null || !stillAgreed(consent, paying)) {
            return Result.failure(StartChattingPayer.ConsentChanged())
        }
        return Result.success(token)
    }

    /** This amount in [rate]'s currency, through USD; null when its currency has no rate. */
    private fun Fiat.pricedIn(rate: Rate): Fiat? {
        if (currencyCode == rate.currency) return this
        val usd = if (currencyCode == CurrencyCode.USD) {
            this
        } else {
            exchange.rateToUsd(currencyCode)?.let { convertingTo(it) } ?: return null
        }
        return usd.convertingTo(rate)
    }

    private fun presentAddMoney(onAddMoney: () -> Unit, @StringRes message: Int) {
        BottomBarManager.showInfo(
            title = resources.getString(R.string.title_noBalanceYet),
            message = resources.getString(message),
            actions = listOf(
                BottomBarAction(text = resources.getString(R.string.action_addMoney)) { onAddMoney() },
            ),
            showCancel = true,
        )
    }

    private fun presentDiscoverCurrencies(onDiscover: () -> Unit) {
        BottomBarManager.showInfo(
            title = resources.getString(R.string.title_noCommunityCurrenciesYet),
            message = resources.getString(R.string.description_noCommunityCurrenciesYet),
            actions = listOf(
                BottomBarAction(text = resources.getString(R.string.action_discoverCurrencies)) {
                    onDiscover()
                },
            ),
            showCancel = true,
        )
    }
}
