package com.flipcash.app.messenger.internal.payment

import androidx.annotation.StringRes
import com.flipcash.analytics.AddMoneySource
import com.flipcash.analytics.Amount
import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.analytics.events.DMSendEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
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
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.SubmitIntentError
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
import java.util.concurrent.ConcurrentHashMap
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
     * Holds [recipient] for the signed-in account so that no profile, this one or one opened
     * later, pays them again while this payment is out or may have landed. Call it before
     * anything awaits; [pay] then uses the hold. False when they are already held or no one is
     * signed in, and the caller pays nothing.
     */
    fun claim(recipient: ID): Boolean

    /** The recipients the signed-in account holds a start-chat payment to, from any profile. */
    fun observeHeld(): Flow<Set<ID>>

    /**
     * Pays [fee] to [recipient] from the selected token, the payment that opens the DM with them.
     *
     * [origin] is the profile the payment was made from, and decides what the payment is: a tip
     * when the profile came from a Flipcard ([ProfileOrigin.Scan], a scan or a tip-card link), a
     * send from anywhere else. The server stores that action on the cash message, so it is what
     * the DM's first bubble reads as on both ends.
     *
     * A failure that is a [PaymentBlocked] has already told the user why (balance, limit, stale
     * rates). A [PaymentUncertain] may have paid, so it is not a failure to report or retry. Any
     * other failure moved no money and has not been presented; it is the caller's to present.
     *
     * The hold from [claim] (taken here if the caller made none) goes when no transfer was sent or
     * the server refused it. Otherwise it stays until the DM shows, even if the caller is gone.
     *
     * [onShortfall] replaces the alert. [consent] requires the account, token, price and
     * offer to match at submission. Pre-submission failures are safe to retry.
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
        val owner: ID,
        val mint: Mint?,
        val priceHolds: Flow<Boolean>,
        // The last emission can be stale when the caller resumes.
        val priceHoldsNow: () -> Boolean,
        val stillOffered: () -> Boolean,
    )

    /** A payment that was stopped by a check, after the user was told. Not worth a second message. */
    class PaymentBlocked : Exception()

    /**
     * The transfer was sent and no definite answer came back, so it may have landed. [chatId] is
     * the DM it would have opened, when known; that DM is what shows whether the money arrived.
     * Nothing has been shown to the user.
     */
    class PaymentUncertain(val chatId: ChatId?, cause: Throwable) : Exception(cause)

    /** Stopped because what would be paid is no longer what the sender confirmed. */
    class ConsentChanged : Exception()

    /** A failure before the payment was submitted: nothing was paid. */
    class NotSubmitted(cause: Throwable? = null) : Exception(cause)
}

/**
 * True when the server answered a submitted transfer with a definite refusal, so no money moved.
 * Timeouts, stream errors and unknown failures carry no answer and stay false, as does "intent
 * already exists", which says an earlier submit of the same intent was accepted.
 */
internal val Throwable.refusedByServer: Boolean
    get() = when (this) {
        is SubmitIntentError.Denied,
        is SubmitIntentError.InvalidIntent,
        is SubmitIntentError.Signature -> true
        is SubmitIntentError.StaleState -> !isIntentAlreadyExists
        else -> false
    }

/**
 * True when this failure says no money moved: the server refused a submitted transfer, or the
 * paying account stopped being the signed-in one after the caller committed but before anything
 * was submitted. [TipPaymentDelegate.PayerChanged] is the second case; reading it as "no answer"
 * would hold the recipient for a payment that never left.
 */
internal val Throwable.movedNoMoney: Boolean
    get() = refusedByServer || this is TipPaymentDelegate.PayerChanged

internal class DefaultStartChattingPayer @Inject constructor(
    private val tokenCoordinator: TokenCoordinator,
    private val exchange: Exchange,
    private val userManager: UserManager,
    private val verifiedFiatCalculator: VerifiedFiatCalculator,
    private val tipPaymentDelegate: TipPaymentDelegate,
    private val purchaseMethodController: PurchaseMethodController,
    private val analytics: FlipcashAnalytics,
    private val resources: ResourceHelper,
    private val chatCoordinator: ChatCoordinator,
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

    /** This payer's own claims, waiting for [pay]. */
    private val claims = ConcurrentHashMap<ID, TipPaymentDelegate.StartChatHold>()

    override fun claim(recipient: ID): Boolean {
        val owner = userManager.accountId ?: return false
        val hold = TipPaymentDelegate.StartChatHold(owner = owner, recipient = recipient)
        if (!tipPaymentDelegate.claimStartChat(hold)) return false
        claims[recipient] = hold
        return true
    }

    override fun observeHeld(): Flow<Set<ID>> = tipPaymentDelegate.startChatHolds(userManager.accountId)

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
        // Nothing suspends before the try, so a caller cancelled from here on still settles it.
        val hold = claims.remove(recipient)
            ?: claims.takeIf { claim(recipient) }?.remove(recipient)
            ?: return Result.failure(IllegalStateException("a payment to this recipient is already out"))
        var entered = false
        var result: Result<ChatId?>? = null
        try {
            return payHeld(hold, fee, origin, onAddMoney, onShortfall, consent) {
                entered = true
                onSubmit()
            }.also { result = it }
        } finally {
            val cause = result?.exceptionOrNull()
            when {
                // Stopped by a check, or failed or cancelled before a transfer was sent.
                !entered -> tipPaymentDelegate.releaseStartChat(hold)
                // After the transfer, any failure but an uncertain one is the server's refusal.
                cause != null && cause !is StartChattingPayer.PaymentUncertain ->
                    tipPaymentDelegate.releaseStartChat(hold)
                // Paid, no answer, or cancelled mid-transfer: it may have landed. Settled on the
                // hold's own DM, whoever is signed in by now.
                else -> tipPaymentDelegate.settleStartChatOnDm(hold)
            }
        }
    }

    private suspend fun payHeld(
        hold: TipPaymentDelegate.StartChatHold,
        fee: Fiat,
        origin: ProfileOrigin,
        onAddMoney: () -> Unit,
        onShortfall: ((Fiat) -> Unit)?,
        consent: StartChattingPayer.Consent?,
        onTransferStart: () -> Unit,
    ): Result<ChatId?> {
        val recipient = hold.recipient
        val stillOwner = { userManager.accountId == hold.owner }
        if (!stillOwner()) return Result.failure(IllegalStateException("the account changed"))
        val owner = userManager.accountCluster
            ?: return Result.failure(IllegalStateException("no account"))
        // The DM this payment opens, fixed to the account that claimed it.
        val dm = tipPaymentDelegate.startChatDm(hold)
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
        // A USDF price can come back without its proof, which the transfer refuses. Stopped here,
        // like any other price that can't be used, so nothing counts as sent and the hold goes.
        if (verifiedFiat.verifiedState == null) {
            if (consent != null) return Result.failure(StartChattingPayer.NotSubmitted())
            BottomBarManager.showAlert(
                title = resources.getString(R.string.error_title_staleRates),
                message = resources.getString(R.string.error_description_staleRates),
            )
            return Result.failure(StartChattingPayer.PaymentBlocked())
        }

        val action = if (origin == ProfileOrigin.Scan) TipAction.TIP else TipAction.SEND
        val source = owner.withTimelockForToken(token)
        // FLIPCARD on the wire for every opener: the server is known to accept SEND with it, and
        // CHAT on an opening payment is unconfirmed.
        val wireOrigin = TipOrigin.TIPCARD
        var entered = false
        val markEntered = {
            entered = true
            onTransferStart()
        }
        val result = if (consent == null) {
            tipPaymentDelegate.send(
                recipient, verifiedFiat, token, source, wireOrigin, action,
                expectedChatId = dm,
                beforeTransfer = { stillOwner() },
                onTransferStart = markEntered,
            )
        } else {
            // Reading the token suspends, so the read alone can be a turn old when it returns. The
            // mark taken before it is compared again in commit, where nothing suspends.
            var selection: Long? = null
            tipPaymentDelegate.sendGuarded(
                recipient, verifiedFiat, token, source, wireOrigin, action,
                expectedChatId = dm,
                commit = {
                    if (!agreedNow(consent, owner, selection)) throw StartChattingPayer.ConsentChanged()
                    markEntered()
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
        if (action == TipAction.SEND) {
            val dmChatId = result.getOrNull() ?: chatCoordinator.generateChatId(recipient).getOrNull()
            if (dmChatId != null) {
                analytics.track(
                    result.fold(
                        onSuccess = {
                            DMSendEvents.sent(
                                recipientId = recipient.analyticsId,
                                chatId = dmChatId.analyticsId,
                                sendBack = false,
                                state = AnalyticsState.SUCCESS,
                                amount = sentAmount,
                                error = null,
                            )
                        },
                        onFailure = {
                            DMSendEvents.sent(
                                recipientId = recipient.analyticsId,
                                chatId = dmChatId.analyticsId,
                                sendBack = false,
                                state = AnalyticsState.FAILURE,
                                amount = sentAmount,
                                error = it.analytics,
                            )
                        },
                    )
                )
            }
        }
        val cause = result.exceptionOrNull()
        if (cause != null && entered && !cause.movedNoMoney) {
            return Result.failure(
                StartChattingPayer.PaymentUncertain(
                    chatId = dm,
                    cause = cause,
                )
            )
        }
        return result
    }

    private fun stillOffered(consent: StartChattingPayer.Consent, paying: AccountCluster) =
        userManager.accountId == consent.owner && userManager.accountCluster == paying && consent.stillOffered()

    private suspend fun stillAgreed(consent: StartChattingPayer.Consent, paying: AccountCluster): Boolean {
        val tokenAndPrice = withTimeoutOrNull(BALANCE_TIMEOUT) {
            combine(tokenCoordinator.observeSelectedTokenMint(), consent.priceHolds) { mint, priceHolds ->
                mint == consent.mint && priceHolds
            }.first()
        } == true
        return tokenAndPrice && stillOffered(consent, paying)
    }

    // Nothing can suspend between this check and submission.
    private fun agreedNow(consent: StartChattingPayer.Consent, paying: AccountCluster, selection: Long?) =
        selection != null && tokenCoordinator.selectionStamp() == selection &&
            consent.priceHoldsNow() && stillOffered(consent, paying)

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
