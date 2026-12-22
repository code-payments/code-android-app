package com.flipcash.app.messenger.internal.request

import com.flipcash.analytics.ChatKind
import com.flipcash.analytics.SendContext
import com.flipcash.analytics.State as AnalyticsState
import com.flipcash.analytics.events.PaymentRequestEvents
import com.flipcash.analytics.events.TransferEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.analytics
import com.flipcash.app.analytics.analyticsId
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.backup.AccessKeyBackupCoordinator
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.core.tokens.FundingSource
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.messenger.internal.swipepay.SwipePayActions
import com.flipcash.app.tokens.CollectionFundingFormatter
import com.flipcash.app.tokens.CollectionFundingPlan
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.ResourceCollectionFundingStrings
import com.flipcash.app.tokens.ResourceUsdcDepositStrings
import com.flipcash.app.tokens.UsdcDepositSuggestionFormatter
import com.flipcash.app.tokens.currencyOrNull
import com.flipcash.app.tokens.fiatMicrosFromUsd
import com.flipcash.app.tokens.toSuggestion
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.solana.keys.base58
import com.flipcash.app.core.tokens.brandedName
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.CollectionFundingError
import com.flipcash.shared.payments.request.CollectionFundingInputs
import com.flipcash.shared.payments.request.CollectionTopUp
import com.flipcash.shared.payments.request.DepositOffer
import com.flipcash.shared.payments.request.PaymentNotConfirmed
import com.flipcash.shared.payments.request.PaymentRequestPaymentDelegate
import com.flipcash.shared.payments.request.ShareToPay
import com.flipcash.shared.payments.request.TopUpBlock
import com.flipcash.shared.payments.request.TopUpResult
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.controllers.TransactionController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Fiat.FormattingRule
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithLocalizedBalance
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.LoadingSuccessState
import com.getcode.view.PaymentSuccessHoldDuration
import com.getcode.view.holdPaymentSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Paying the viewer's share of one payment request: refetch for the intent id, the swipe sheet,
 * the post-swipe balance and limit check against the token picked in the sheet, and every outcome
 * that follows. Shared by Request details and the chat, which each own an instance on their own
 * scope and draw the sheet from [state].
 *
 * The share's payment intent id lives in [ready] only, for as long as the sheet is up. It is never
 * put in [State], so it can't reach a log through the state's toString.
 *
 * The sheet draws from [State.amount] and [State.creator], not the live request: once the payment
 * lands, the request reads paid (or closes, or leaves the deck) during the success hold, and the
 * sheet has to keep its amount through the checkmark and the dismiss.
 */
internal class RequestPayFlow(
    private val scope: CoroutineScope,
    private val payments: PaymentRequestPaymentDelegate,
    /** Adds the Dollars a collection payment is short by, through Google Pay. */
    private val topUp: CollectionTopUp,
    private val payer: StartChattingPayer,
    private val tokenCoordinator: TokenCoordinator,
    private val transactionController: TransactionController,
    private val exchange: Exchange,
    private val userManager: UserManager,
    private val resources: ResourceHelper,
    private val analytics: FlipcashAnalytics,
    /** Where "Add Money" goes, once the sheet has closed. */
    private val openScreen: (AppRoute) -> Unit,
    /**
     * Opens the phone or email check Coinbase asks for before a top-up, for a result: the host
     * answers [onVerified] with whether it passed.
     */
    private val verify: (AppRoute.Verification) -> Unit,
    /** The server has no payment intent for the viewer on this request any more. */
    private val onNothingToPay: () -> Unit = {},
    /** The viewer can no longer reach the request (a collection's DENIED or NOT_FOUND). */
    private val onUnavailable: () -> Unit = {},
    /** The payment landed, before the refetched request may say so. */
    private val onPaid: () -> Unit = {},
    /** The wait before a payment that failed after a top-up is tried again. */
    private val payRetryInterval: Duration = 2.seconds,
    /**
     * Told when a payment starts and ends, so the Access Key prompt waits for it and reads the
     * balance afterwards.
     */
    private val accessKeyBackup: AccessKeyBackupCoordinator? = null,
    /** Where Pay Another Way goes: the pending DM, or the requester's existing one with the draft in it. */
    private val payAnotherWayRoute: suspend (AppRoute.Messaging.PendingDm) -> AppRoute = { it },
    /** The requester's display name, for the DM the send-limit alert's Pay Another Way opens. */
    private val requesterName: (ID) -> String = { "" },
    /**
     * Pay Another Way on a DM request: the draft goes in that chat's composer. No chat is opened or
     * created, since the request already lives in the DM with the requester.
     */
    private val composeDraft: (String) -> Unit,
    /** Resolves private group vs community for a group payment request's `Chat` analytics property. */
    private val chatKind: suspend (ChatId) -> ChatKind = { ChatKind.PRIVATE_GROUP },
    /**
     * The balances and the rail's minimum a collection's plan in a token is made from, for the Pay
     * tray's funding line and currency menu; null when no plan can be made.
     */
    private val fundingInputs: (Fiat, Token) -> CollectionFundingInputs? = { _, _ -> null },
) {
    data class State(
        val requestId: ID? = null,
        /** Refetching before the sheet opens: the caller's Pay button spins. */
        val preparing: Boolean = false,
        /** The swipe sheet is up. */
        val open: Boolean = false,
        val progress: LoadingSuccessState = LoadingSuccessState(),
        /** What the open sheet pays, as fetched when it opened: a split's share or a collection's amount. */
        val amount: Fiat? = null,
        /** Who it is paid to. */
        val creator: ID? = null,
        /**
         * Group Money is on and the open sheet pays a collection: a short balance in [token] is
         * covered by converting the viewer's other balances first, and [token] is the collection's
         * own currency, not the wallet's selected one (group-collections spec, "Funding a payment").
         */
        val funding: Boolean = false,
        /** Whether the open sheet pays a 1:1 DM request (whole amounts drop ".00" to match the card). */
        val isDm: Boolean = false,
        /**
         * "Finishing Payment" in the sheet, in place of its content: a top-up has been charged and
         * its Dollars are landing, then the payment runs (frames 1.3, 4.4, 7.5, 8.4). Every write
         * of it opens the sheet, whichever entry started the top-up.
         */
        val finishing: Boolean = false,
        /**
         * The Request screen's own button started the top-up (sections 1 and 2): no balance funds
         * the collection, or a kept top-up is resuming. The button spins while Google Pay is up
         * with no sheet; the sheet opens on [finishing]. A top-up that stops closes the sheet back
         * to the button, which has no short state of its own.
         */
        val direct: Boolean = false,
        /**
         * Select Payment Method is up in place of the swipe sheet: the balances can't cover the
         * collection and the onramp isn't offered, so the way to pay is a deposit or another way
         * (deposit-USDC spec, Q4). Null otherwise.
         */
        val paymentMethod: PaymentMethod? = null,
        /**
         * The one-tray Pay flow (spec R11–R23) draws this payment: over today's limit, a top-up
         * still on its way and a refused payment after a top-up are pages of the tray, not alerts
         * over it, and Select Payment Method never opens (the tray's Add Money page replaces it).
         */
        val tray: Boolean = false,
        /** The tray's "Over today’s limit", with Pay Another Way in the slot (R22). */
        val overLimit: Boolean = false,
        /** Whether Google Pay can add money here, read once as the tray opens. */
        val offersRail: Boolean = false,
        /** The tray's "Your $5.00 is still on its way": the added amount, when it hasn't arrived. */
        val topUpPending: String? = null,
        /**
         * The tray's "Your $5.00 is safe in your Dollars": the added amount, when it landed but the
         * payment after it was refused and the Dollars are known to be unspent.
         */
        val topUpSafe: String? = null,
        /**
         * The tray's note under the amount, the request's title as typed ("For lift tickets"). Null
         * for a DM (R31: a DM pay has no note) and for a title the viewer can't read.
         */
        val title: String? = null,
        /**
         * Whether Pay Another Way has somewhere to go: a DM draft for a DM request, or a DM to the
         * requester for a group one. The tray hides the row and the slot's action without it.
         */
        val offersAnotherWay: Boolean = false,
    )

    /** What Select Payment Method draws and hands to the Deposit USDC route. */
    data class PaymentMethod(
        /** The Deposit USDC route's payload; null when no deposit can be suggested. */
        val purpose: DepositUsdcPurpose?,
        /** Whether the Deposit USDC row is drawn; decided where there is no suggestion by [showDepositWhenQuoteUnavailable]. */
        val showDeposit: Boolean = purpose != null,
        /** Whether the Pay Another Way row is drawn: false when the request gives no DM to open (no group chat, no fixed amount). */
        val showPayAnotherWay: Boolean = true,
        /** "You have {have}. Add {add} to pay.", above the rows; null when the balances hold nothing. */
        val balanceLine: String?,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    /** The currency picked in the open collection sheet; null until the viewer picks one. */
    private val collectionPick = MutableStateFlow<Mint?>(null)

    /**
     * The plan [pay] pays with, from the payment through its success hold, so the sheet draws what
     * it paid (frame 3.3) rather than a replan of the balances the payment left: once section 1's
     * payment spends the Dollars it added, that replan is short. Null otherwise.
     */
    private val payingPlan = MutableStateFlow<CollectionFundingPlan?>(null)

    /**
     * What the sheet pays from. A split pays from the wallet's selected token. A collection being
     * funded pays in the currency picked in its sheet, else the one the viewer last paid a
     * collection in, else Dollars, and shows it whatever its balance.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val token: StateFlow<Token?> = _state.map { it.funding }.distinctUntilChanged()
        .flatMapLatest { funding -> if (funding) collectionToken() else payer.observeSelectedToken() }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    private fun collectionToken(pick: Flow<Mint?> = collectionPick): Flow<Token> =
        combine(pick, payments.lastPaidCollectionCurrency(), tokenCoordinator.tokens) { pick, lastPaid, tokens ->
            val known = tokens.associateBy { it.address }
            listOfNotNull(pick, lastPaid).firstNotNullOfOrNull { known[it] } ?: known[Mint.usdf] ?: Token.usdf
        }

    /**
     * How the open collection sheet's amount would be paid in [token] from the balances as they
     * stand, for its fee line and Payment Details. Null unless [State.funding]. Planning moves no
     * money: picking another currency only replans.
     */
    val plan: StateFlow<CollectionFundingPlan?> = combine(
        _state,
        token,
        tokenCoordinator.tokenBalances.map { }.onStart { emit(Unit) },
        payingPlan,
    ) { state, token, _, paying ->
        val amount = state.amount
        if (!state.funding || amount == null || token == null) null else paying ?: payments.planCollection(amount, token)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The open collection sheet's "Select Payment Currency" rows (frame 6.3), valued in the
     * request's currency for their order. Empty unless [State.funding].
     */
    val collectionCurrencies: StateFlow<List<TokenWithLocalizedBalance>> = combine(
        _state,
        token,
        tokenCoordinator.tokenBalances,
    ) { state, token, balances ->
        val amount = state.amount
        if (!state.funding || amount == null) return@combine emptyList()
        val rate = exchange.rateFor(amount.currencyCode) ?: exchange.rateForUsd()
        collectionCurrencies(balances, token, rate)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** The open collection sheet's fee line and Payment Details, from [plan]. */
    val fundingUi: StateFlow<CollectionFundingUi?> = combine(_state, plan) { state, plan ->
        val amount = state.amount
        if (plan == null || amount == null) return@combine null
        fundingUi(plan, amount)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /**
     * The Request screen's Pay for a collection of [amount], before anything opens: non-null when no
     * balance funds it (sections 1 and 2), so the button is the top-up and [start] with `direct`
     * opens Google Pay without the sheet. Null when a balance funds part of it and Pay opens the
     * sheet. Planned as [start] plans it, in the collection's default currency.
     *
     * Null as well when the onramp is off: the tap then opens Select Payment Method, so the label
     * reads "Pay" and the Google Pay minimum footnote, which describes a top-up the payer can't
     * make, is not drawn. Re-evaluated when the flags change, so a cold start's top-up label
     * becomes "Pay" once they resolve.
     */
    fun directPay(amount: Flow<Fiat?>): Flow<CollectionDirectPayUi?> = combine(
        amount,
        collectionToken(pick = flowOf(null)),
        tokenCoordinator.tokenBalances.map { }.onStart { emit(Unit) },
        // The label follows the flags: a cold start reads "not off" until they load.
        payer.onRampIsOffChanges().map { }.onStart { emit(Unit) },
    ) { amount, token, _, _ ->
        if (amount == null || payer.onRampIsOff()) return@combine null
        val plan = payments.planCollection(amount, token)?.takeIf { it.fundedByTopUpAlone } ?: return@combine null
        val short = fundingUi(plan, amount).short ?: return@combine null
        if (short.topUpIsAmount) CollectionDirectPayUi() else CollectionDirectPayUi(short.addButton, short.footnote)
    }

    /**
     * The Pay tray's plan with the inputs it was made from, for its funding line and currency menu.
     * Null unless [State.tray], and while no plan can be made.
     */
    val payFunding: StateFlow<PaymentRequestPayFunding?> = combine(_state, plan, token) { state, plan, token ->
        val amount = state.amount
        if (!state.tray || plan == null || amount == null || token == null) return@combine null
        val inputs = fundingInputs(amount, token) ?: return@combine null
        val known = knownTokens()
        PaymentRequestPayFunding(
            plan = plan,
            amountMicros = amount.quarks,
            balances = inputs.balances,
            minimumTopUpMicros = inputs.minimumTopUpMicros,
            dollarsId = Mint.usdf.base58(),
            nameOf = { id -> known[id]?.brandedName(resources) ?: id },
            formatter = CollectionFundingFormatter(
                currency = amount.currencyCode,
                minorDigits = amount.currencyCode.fractionDigits,
                topUpSourceName = resources.getString(R.string.label_topUpSourceGooglePay),
                strings = ResourceCollectionFundingStrings(resources),
            ),
            imageOf = { id -> known[id]?.imageUrl },
        )
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** The tokens a planner id can name. The stub only stands in for a reserve the cache lacks; it has no image. */
    private fun knownTokens(): Map<String, Token> =
        mapOf(Token.usdf.address.base58() to Token.usdf) +
            tokenCoordinator.cachedTokens().associateBy { it.address.base58() }

    private fun fundingUi(plan: CollectionFundingPlan, amount: Fiat): CollectionFundingUi {
        val known = knownTokens()
        return collectionFundingUi(
            plan = plan,
            amount = amount,
            tokenOf = known::get,
            nameOf = { it.brandedName(resources) },
            topUpSourceName = resources.getString(R.string.label_topUpSourceGooglePay),
            topUpFootnote = resources.getString(
                R.string.label_collectionTopUpMinimum,
                resources.getString(R.string.label_topUpSourceGooglePay),
                payments.collectionTopUpMinimum.formatted(FormattingRule.Truncated),
            ),
            strings = ResourceCollectionFundingStrings(resources),
        )
    }

    private var ready: ShareToPay.Ready? = null

    /**
     * A top-up stopped for the verification Coinbase asks for, and the payment in [ready] waits on
     * its result ([onVerified]). True whether the sheet or the Request screen's button started it.
     */
    private var awaitingVerification = false

    /**
     * A payment from this sheet failed, so whether it landed is unknown: the next swipe asks for
     * the intent id again before paying, and stops if it landed (spec, pay step 4). The next
     * payment clears it, since every payment but the plain swipe already asks just before it, and
     * so does closing the sheet, since opening one always asks. A refetch alone doesn't: a top-up
     * closed in Google Pay leaves the swipe after it still asking.
     */
    private var retryAsksFirst = false

    /**
     * Whether this flow has told the Access Key prompt a request payment is in flight (spec,
     * "Direct request payments"). Set where a wallet sheet can open, cleared when the payment's
     * coroutine ends, so every begin has one end.
     */
    private var paymentInFlight = false

    /**
     * The top-up whose Dollars the tray's current payment pays from, as "$5.00": set as they land
     * when the payment is in Dollars, and cleared by any other payment. Null otherwise.
     */
    private var landedTopUp: String? = null

    /**
     * A payment from [landedTopUp]'s Dollars ended with no answer, or in a way that may have moved
     * them, so the tray can't say they are safe.
     */
    private var landedTopUpMayBeSpent = false

    private val viewerId: ID? get() = userManager.accountId

    /** Everything the sheet asks of this flow, in one place. */
    val actions = SwipePayActions(onConfirm = ::confirm, onDismiss = ::dismiss)

    /** The short state's "Add $5.00 and Pay $11.00" (frames 4.2, 7.2, 8.2). */
    val onAddAndPay: () -> Unit = { addAndPay(checkGates = true) }

    /**
     * "Send <share>" / the deck's Pay: refetch for the intent id, then show the sheet if there is
     * still a share to pay. [fund] is the Group Money flag: with it, a collection is paid in its
     * own currency and funded by conversion when short (see [State.funding]). [direct] is the
     * Request screen's button, which is the top-up itself when no balance funds the collection
     * (see [State.direct]); the chat's deck always opens the sheet. [tray] draws a funded
     * collection in the one Pay tray (see [State.tray]); a split ignores it.
     */
    fun start(requestId: ID, fund: Boolean = false, direct: Boolean = false, tray: Boolean = false) {
        val viewer = viewerId ?: return
        val now = _state.value
        // One payment at a time: a refetch, the sheet, or the Request screen's top-up.
        if (now.preparing || now.open || (now.direct && !now.progress.isIdle)) return
        // A new Pay replaces a payment still waiting on a verification result.
        awaitingVerification = false
        _state.update { it.copy(requestId = requestId, preparing = true) }
        scope.launch {
            payments.prepare(requestId, viewer)
                .onSuccess { found ->
                    when (found) {
                        is ShareToPay.Ready -> begin(found, fund, direct, tray)
                        is ShareToPay.NothingToPay -> {
                            _state.update { it.copy(preparing = false) }
                            onNothingToPay()
                        }
                        is ShareToPay.Closed -> {
                            _state.update { it.copy(preparing = false) }
                            presentClosed()
                        }
                        is ShareToPay.Unavailable -> {
                            _state.update { it.copy(preparing = false) }
                            onUnavailable()
                        }
                    }
                }
                .onFailure {
                    _state.update { it.copy(preparing = false) }
                    presentSendFailed()
                }
        }
    }

    /** The refetch found a share to pay: open the sheet, or with [direct], maybe top up without it. */
    private suspend fun begin(found: ShareToPay.Ready, fund: Boolean, direct: Boolean, tray: Boolean) {
        val funding = fund && found.request.collection != null
        if (funding && tray) {
            openTray(found)
            return
        }
        if (!funding) {
            _state.update { it.copy(preparing = false) }
            // The same gate as Send, after the refetch so a closed request still reads "Request
            // Closed": with nothing to give, say so before the sheet opens, since it would have no
            // token to show or swipe with.
            if (!payer.mayProceed(
                    onAddMoney = { scope.launch { payer.depositRoute()?.let(openScreen) } },
                    onDiscoverCurrencies = { openScreen(AppRoute.Token.Discovery) },
                    noBalanceMessage = R.string.description_noBalanceYetToPayRequest,
                )
            ) return
            // No per-share balance check here: the payer picks the token in the sheet, and the
            // check runs against that pick when they swipe.
            ready = found
            collectionPick.value = null
            _state.update {
                it.copy(
                    open = true,
                    progress = LoadingSuccessState(),
                    amount = found.amount,
                    creator = found.request.creator,
                    funding = false,
                    isDm = found.request.isDm,
                    direct = false,
                )
            }
            return
        }
        // A collection being funded always has a token, Dollars, and an empty wallet reaches its
        // top-up. Its default currency is read here: [token] can still hold the wallet's selected
        // one until it sees [State.funding].
        val token = collectionToken(pick = flowOf(null)).first()
        // A top-up kept from before a relaunch or a failed attempt is waited on and then paid;
        // nothing new is ordered. The sheet shows the currency it was picked for, so a tap after
        // a wait that timed out pays in it too.
        val kept = topUp.kept(found.request.id)
        // No onramp to top up with: a short balance is covered by a deposit, not Google Pay. A
        // kept top-up is resumed as before, since it was ordered while the onramp was offered.
        if (kept == null) {
            val choice = paymentMethodFor(found, token)
            if (choice is MethodChoice.Alerted) {
                _state.update { it.copy(preparing = false) }
                return
            }
            (choice as? MethodChoice.Sheet)?.method?.let { method ->
                ready = found
                collectionPick.value = null
                _state.update {
                    it.copy(
                        preparing = false,
                        open = false,
                        direct = false,
                        progress = LoadingSuccessState(),
                        amount = found.amount,
                        creator = found.request.creator,
                        funding = true,
                        isDm = found.request.isDm,
                        paymentMethod = method,
                    )
                }
                return
            }
        }
        val withoutSheet = direct &&
            (kept != null || payments.planCollection(found.amount, token)?.fundedByTopUpAlone == true)
        ready = found
        collectionPick.value = kept?.payingCurrency
        _state.update {
            it.copy(
                preparing = false,
                open = !withoutSheet,
                direct = withoutSheet,
                progress = LoadingSuccessState(),
                amount = found.amount,
                creator = found.request.creator,
                funding = true,
                isDm = found.request.isDm,
            )
        }
        when {
            kept != null -> resumeTopUp(found, token)
            withoutSheet -> addAndPay(checkGates = true, token = token)
        }
    }

    /**
     * The Pay tray on a funded collection. A kept top-up resumes in it, as in the sheet. Otherwise it
     * opens on the plan: over today's limit it says so in place of the title (R22), and a balance
     * nothing can top up opens its Add Money page from the slot, so no alert and no Select Payment
     * Method opens before it.
     */
    private suspend fun openTray(found: ShareToPay.Ready) {
        val token = collectionToken(pick = flowOf(null)).first()
        val kept = topUp.kept(found.request.id)
        // As paymentMethodFor reads it: flags that never settle are no rail.
        val offersRail = payer.awaitOnRampSettled() && !payer.onRampIsOff()
        ready = found
        collectionPick.value = kept?.payingCurrency
        clearLandedTopUp()
        _state.update {
            it.copy(
                preparing = false,
                open = true,
                direct = false,
                progress = LoadingSuccessState(),
                amount = found.amount,
                creator = found.request.creator,
                funding = true,
                isDm = found.request.isDm,
                tray = true,
                overLimit = overSendLimit(found.amount),
                offersRail = offersRail,
                topUpPending = null,
                topUpSafe = null,
                title = (found.request.collection?.text as? PaymentRequestText.Plain)?.title
                    ?.takeUnless { found.request.isDm },
                offersAnotherWay = offersAnotherWay(found.request),
            )
        }
        if (kept != null) resumeTopUp(found, token)
    }

    /**
     * The tray's Try Again on "still on its way": waits on the same top-up and pays once it lands,
     * or pays from the balances; never a second order while one is kept.
     */
    fun tryAgain() {
        if (!_state.value.tray) return
        clearTrayNotices()
        // The page promised no second charge: with no top-up kept any more, this pays from the
        // balances or leaves the Pay page to say what's short.
        addAndPay(checkGates = true, mayOrder = false)
    }

    /** The tray's Add Money page's Deposit USDC: the tray closes, then the deposit screen opens. */
    fun depositUsdcFromTray() {
        val pending = ready ?: return
        if (!_state.value.tray || !_state.value.progress.isIdle) return
        val token = token.value ?: Token.usdf
        val purpose = when (val offer = payments.collectionDepositOffer(pending.amount, token)) {
            is DepositOffer.Suggested -> offer.purpose
            is DepositOffer.Unavailable -> offer.purpose
            // The balances cover it after all, so the page on screen is stale: refresh them, and the
            // plan moves the tray to the Pay page, which swipes. Never a tap that does nothing.
            is DepositOffer.Covered -> {
                scope.launch { tokenCoordinator.update() }
                return
            }
        }
        dismiss()
        openScreen(AppRoute.Transfers.DepositUsdc(purpose))
    }

    /** The tray's Pay Another Way, on its Add Money page or over today's limit. */
    fun payAnotherWayFromTray(recipientName: String) {
        if (!_state.value.tray || !_state.value.progress.isIdle) return
        openPayAnotherWay(ready?.request, recipientName)
    }

    private fun clearTrayNotices() {
        _state.update { it.copy(topUpPending = null, topUpSafe = null) }
    }

    private fun clearLandedTopUp() {
        landedTopUp = null
        landedTopUpMayBeSpent = false
    }

    /**
     * Over today's limit: the tray says so on its Pay page (R22), anything else alerts. True when
     * the tray took it.
     */
    private fun trayOverLimit(): Boolean {
        if (!_state.value.tray) return false
        _state.update { it.copy(overLimit = true, progress = LoadingSuccessState(), finishing = false) }
        return true
    }

    /**
     * The swipe. A swipe after a failed payment asks for the intent id again first
     * ([retryAsksFirst]): it stops if the failed one landed, and otherwise pays under the id the
     * server gives, which is the same one, so only one payment can land.
     */
    fun confirm() {
        val pending = ready ?: return
        val token = token.value ?: run {
            // No token to pay from means nothing to give; never a silent swipe.
            if (_state.value.progress.isIdle) present(PayBlock.OverBalance)
            return
        }
        val owner = userManager.accountCluster ?: return
        if (!_state.value.progress.isIdle) return
        val funding = _state.value.funding
        val tray = _state.value.tray
        // The token or the balance can change while the sheet is up; the modal shows over it.
        payBlock(pending.amount, token, funding)?.let { blocked ->
            // A swipe that goes nowhere must still show it did: the Retry page and the pending
            // page give way to the Pay page, where the block reads.
            clearTrayNotices()
            if (blocked == PayBlock.OverSendLimit && trayOverLimit()) return
            present(blocked)
            return
        }

        // In the tray the swipe is "Paying Sam" from its first frame, and a notice from an earlier
        // attempt never outlives it.
        clearLandedTopUp()
        _state.update {
            if (tray) {
                it.copy(progress = LoadingSuccessState(loading = true), finishing = true, topUpPending = null, topUpSafe = null)
            } else {
                it.copy(progress = LoadingSuccessState(loading = true))
            }
        }
        launchDirectPayment {
            // A retry pays from the Dollars an earlier top-up left, so it is a payment in flight.
            if (retryAsksFirst) beginPayment()
            val swipe: suspend () -> Unit = {
                // The tray's swipe always asks for the intent id inside the request's lock, so a
                // payment another screen made while the tray was up is never sent twice.
                val payable = if (retryAsksFirst || (tray && funding)) refetch(pending) else pending
                if (payable != null) pay(payable, token, owner)
            }
            if (funding) {
                // One payment per request at a time, so it can't run beside a top-up's.
                topUp.exclusive(pending.request.id) { swipe() }
            } else {
                swipe()
            }
        }
    }

    /**
     * Pays [pending]. After a top-up lands, [retries] is how many more times a failed payment is
     * tried before the sheet asks for a swipe (see [retryAfterTopUp]); a swipe's payment gets none.
     */
    private suspend fun pay(pending: ShareToPay.Ready, token: Token, owner: AccountCluster, retries: Int = 0) {
        // The limit can be known or tighten after the sheet opened (a top-up landing, a refreshed
        // limit): a funded payment is checked again here, as iOS's submitFundedCollection does, so a
        // payment the server would refuse is never sent. The tap's own checks alert before they get here.
        if (_state.value.funding && overSendLimit(pending.amount)) {
            stopTopUp()
            if (!trayOverLimit()) presentSendLimit(pending.request)
            return
        }
        retryAsksFirst = false
        if (_state.value.funding) payingPlan.value = payments.planCollection(pending.amount, token)
        // In the tray the payment itself is "Paying <name>", whichever way it started: the swipe,
        // Try Again, or Dollars that already cover it (Google Pay not opened, or already charged).
        _state.update { it.copy(progress = LoadingSuccessState(loading = true), finishing = it.finishing || it.tray) }
        payments.pay(pending, token, owner.withTimelockForToken(token), fund = _state.value.funding)
            .onSuccess {
                val paidEvent = paymentRequestPaid(AnalyticsState.SUCCESS, pending, resolveChatKind(pending.request), null)
                onPaid()
                // Outside the caller's lock, so the hold doesn't keep another screen's Pay waiting.
                scope.launch {
                    holdPaymentSuccess(
                        hold = if (_state.value.tray) TRAY_PAID_HOLD else PaymentSuccessHoldDuration,
                        show = {
                            _state.update { it.copy(progress = LoadingSuccessState(success = true), finishing = false) }
                        },
                        release = {
                            analytics.track(sentCash(AnalyticsState.SUCCESS, pending, null))
                            paidEvent?.let(analytics::track)
                            dismiss()
                        },
                    )
                }
            }
            .onFailure { cause ->
                payingPlan.value = null
                // Only a payment the server refused leaves the Dollars where they were.
                if (!cause.isRefusal) landedTopUpMayBeSpent = true
                if (cause is CollectionFundingError.Short) {
                    // Conversions can't cover it, so nothing was paid. Fresh balances replan the
                    // sheet into the short state, which asks before adding anything. Nothing waits
                    // on the refresh, so a server that doesn't answer can't hold the request's lock.
                    showShortState()
                    scope.launch { tokenCoordinator.update() }
                } else if (retries > 0 && cause.retriesAfterTopUp) {
                    retryAfterTopUp(pending, token, owner, retries, cause)
                } else {
                    afterFailedPayment(pending, token, cause)
                }
            }
    }

    /**
     * The Dollars a top-up added are on the device, but a payment sent from them can still fail
     * once before the server takes them. That isn't the user's to retry: after [payRetryInterval]
     * the intent id is asked for again and the payment sent under it, still in Finishing Payment.
     * The id is the same one, so only one payment can land; a first try that landed after all, or
     * a request closed meanwhile, ends the sheet as a failed payment's refetch does. A refetch
     * that gets no answer stops the retries.
     */
    private suspend fun retryAfterTopUp(
        pending: ShareToPay.Ready,
        token: Token,
        owner: AccountCluster,
        retries: Int,
        cause: Throwable,
    ) {
        delay(payRetryInterval)
        val viewer = viewerId ?: return afterFailedPayment(pending, token, cause)
        when (val found = payments.prepare(pending.request.id, viewer).getOrNull()) {
            null -> afterFailedPayment(pending, token, cause)
            is ShareToPay.Ready -> {
                ready = found
                _state.update { it.copy(amount = found.amount, creator = found.request.creator) }
                pay(found, token, owner, retries - 1)
            }
            else -> {
                _state.update { it.copy(progress = LoadingSuccessState(), finishing = false) }
                showRefetched(found)
            }
        }
    }

    /**
     * Adds the Dollars the open collection sheet is short by, then pays once they land, with no
     * second confirmation (group-collections spec, "Adding money and recovery"). Inside the
     * request's lock, a top-up already kept is waited on and nothing new is ordered; otherwise the
     * share is refetched (stopping if it's paid or closed) and replanned, so a second tap after the
     * Dollars landed pays instead of ordering. Conversions an earlier attempt kept settle before the
     * top-up is sized ([settledTopUpCents]). The send limit is checked before any order, so no
     * Dollars are bought that couldn't then be sent. [checkGates] false is "Continue Anyway".
     * [token] is the currency to pay in, when the caller has it; otherwise the sheet's.
     */
    /** [mayOrder] false resumes a kept top-up or pays from the balances, but never orders one. */
    private fun addAndPay(checkGates: Boolean, token: Token? = null, mayOrder: Boolean = true) {
        val pending = ready ?: return
        val owner = userManager.accountCluster ?: return
        if (!_state.value.funding || !_state.value.progress.isIdle) return
        if (overSendLimit(pending.amount)) {
            if (!trayOverLimit()) present(PayBlock.OverSendLimit)
            return
        }
        // A top-up landed earlier no longer vouches for this attempt.
        clearLandedTopUp()
        _state.update { it.copy(progress = LoadingSuccessState(loading = true)) }
        launchDirectPayment {
            val token = token ?: this@RequestPayFlow.token.filterNotNull().first()
            topUp.exclusive(pending.request.id) {
                // Resuming a kept top-up is a payment in flight, as starting one is. Read before the
                // wait, which drops the record once the Dollars land.
                val record = topUp.kept(pending.request.id)
                if (record != null) {
                    beginPayment()
                    // The charge already happened: the tray is "Paying" while the kept top-up lands.
                    if (_state.value.tray) _state.update { it.copy(finishing = true) }
                }
                val kept = topUp.resume(pending.request.id, owner)
                if (kept != null) {
                    afterTopUp(pending, token, owner, kept, record?.usdCents)
                    return@exclusive
                }
                val found = refetch(pending) ?: return@exclusive
                val plan = payments.planCollection(found.amount, token)
                if (plan == null) {
                    payOrOfferWithoutPlan(found, token, owner)
                    return@exclusive
                }
                if (plan.payableWithoutTopUp) {
                    pay(found, token, owner)
                    return@exclusive
                }
                if (!mayOrder) {
                    _state.update { it.copy(progress = LoadingSuccessState(), finishing = false) }
                    return@exclusive
                }
                when (val choice = paymentMethodFor(found, token)) {
                    is MethodChoice.Sheet -> {
                        showPaymentMethod(choice.method)
                        return@exclusive
                    }
                    MethodChoice.Alerted -> {
                        stopTopUp()
                        return@exclusive
                    }
                    MethodChoice.None -> Unit
                }
                val seen = payments.collectionTopUpCents(plan, found.amount) ?: run {
                    stopTopUp()
                    presentTopUpFailed()
                    return@exclusive
                }
                val cents = settledTopUpCents(found, token, owner, seen) ?: return@exclusive
                // In flight before Google Pay opens, so the Dollars it adds never prompt on their own.
                beginPayment()
                val result = topUp.topUp(
                    requestId = found.request.id,
                    usdCents = cents,
                    payingCurrency = token.address,
                    owner = owner,
                    checkGates = checkGates,
                    onCharged = {
                        _state.update { it.copy(finishing = true, open = true) }
                    },
                )
                afterTopUp(found, token, owner, result, cents)
            }
        }
    }

    /**
     * Launches [block] as a payment that may tell the Access Key prompt it is in flight (spec,
     * "Direct request payments"). Whatever [beginPayment] took is ended when [block] ends, on
     * success, failure and cancellation alike, so a sheet the user cancels before a charge ends it
     * too.
     */
    private fun launchDirectPayment(block: suspend CoroutineScope.() -> Unit) = scope.launch {
        try {
            block()
        } finally {
            endPayment()
        }
    }

    /** Tells the Access Key prompt a request payment is in flight, once per payment. */
    private fun beginPayment() {
        val backup = accessKeyBackup ?: return
        if (paymentInFlight) return
        paymentInFlight = true
        backup.paymentDidBegin()
    }

    private fun endPayment() {
        if (!paymentInFlight) return
        paymentInFlight = false
        accessKeyBackup?.paymentDidEnd()
    }

    /**
     * The top-up to order once the conversions an earlier attempt kept have settled, or null when
     * there is nothing to order now (spec, "Adding money and recovery" item 3). A top-up sized
     * while a kept conversion's Dollars were on their way would charge for them again, so:
     * - nothing settled: [seen], the amount sized from the balances as they stood;
     * - settled, and the balances now cover the payment: it is paid, and Google Pay never opens;
     * - settled, and the top-up is no longer [seen]: the short state shows the new amount, so
     *   nothing is ordered the user hasn't seen;
     * - still pending, or failing to settle: nothing is ordered, and the sheet says why.
     */
    private suspend fun settledTopUpCents(found: ShareToPay.Ready, token: Token, owner: AccountCluster, seen: Long): Long? {
        val settled = payments.settleKeptConversions(found, owner.withTimelockForToken(token)).getOrElse { cause ->
            stopTopUp()
            presentPaymentError(cause)
            return null
        }
        if (!settled) return seen
        val plan = payments.planCollection(found.amount, token)
        if (plan == null) {
            payOrOfferWithoutPlan(found, token, owner)
            return null
        }
        if (plan.payableWithoutTopUp) {
            pay(found, token, owner)
            return null
        }
        val cents = payments.collectionTopUpCents(plan, found.amount) ?: run {
            stopTopUp()
            presentTopUpFailed()
            return null
        }
        if (cents != seen) {
            showShortState()
            return null
        }
        return cents
    }

    /**
     * Pay opened on a request with a top-up kept: "Finishing Payment" until it lands and pays, in
     * the currency the top-up was picked for, even after a relaunch (spec, "Adding money and
     * recovery" item 1). A top-up an older build kept has no currency and pays in [default].
     */
    private fun resumeTopUp(pending: ShareToPay.Ready, default: Token) {
        val owner = userManager.accountCluster ?: return
        _state.update { it.copy(progress = LoadingSuccessState(loading = true), finishing = true, open = true) }
        launchDirectPayment {
            topUp.exclusive(pending.request.id) {
                // Read before the wait, which drops the record once the Dollars land.
                val record = topUp.kept(pending.request.id)
                val payingCurrency = record?.payingCurrency
                if (record != null) beginPayment()
                val kept = topUp.resume(pending.request.id, owner)
                if (kept != null) {
                    // Looked up after the wait, which loads the balances: early in a relaunch the
                    // wallet can list Dollars alone.
                    val token = if (payingCurrency == null) default else heldToken(payingCurrency)
                    afterTopUp(pending, token, owner, kept, record?.usdCents)
                } else {
                    // Another screen's top-up settled while this one waited; it may have paid.
                    refetch(pending)?.let { stopTopUp() }
                }
            }
        }
    }

    /** [mint]'s token while the wallet holds it, else null. Dollars always has one. */
    private suspend fun heldToken(mint: Mint): Token? =
        tokenCoordinator.tokens.first().firstOrNull { it.address == mint }
            ?: Token.usdf.takeIf { mint == Mint.usdf }

    /**
     * Once the Dollars land, refetch (another member may have paid meanwhile, or the request
     * closed) and replan from the balances as observed: pay if they cover it, else draw the short
     * state again so the user confirms any further top-up. The Dollars stay either way. A null
     * [token] is a currency the top-up was picked for that can no longer be paid in: the sheet
     * opens on the balances as they stand rather than pay in another currency unasked.
     *
     * [usdCents] is the top-up's amount, which the tray names on its pending and retry pages.
     */
    private suspend fun afterTopUp(
        pending: ShareToPay.Ready,
        token: Token?,
        owner: AccountCluster,
        result: TopUpResult,
        usdCents: Long?,
    ) {
        val topUpText = usdCents?.let(::topUpText)
        clearLandedTopUp()
        when (result) {
            TopUpResult.Landed -> {
                // Paying in Dollars spends nothing else first, so a refused payment leaves them.
                if (_state.value.tray && token?.address == Mint.usdf) landedTopUp = topUpText
                val found = refetch(pending) ?: return
                if (token == null) {
                    showShortState()
                    return
                }
                val plan = payments.planCollection(found.amount, token)
                val covered = if (plan == null) payingBalanceCovers(found.amount, token) else plan.payableWithoutTopUp
                if (covered) {
                    _state.update { it.copy(finishing = true, open = true) }
                    pay(found, token, owner, retries = PAY_RETRIES_AFTER_TOP_UP)
                } else if (plan == null) {
                    payOrOfferWithoutPlan(found, token, owner)
                } else {
                    showShortState()
                }
            }
            TopUpResult.NotCharged -> {
                stopTopUp()
            }
            TopUpResult.Failed -> {
                stopTopUp()
                presentTopUpFailed()
            }
            TopUpResult.StillPending -> {
                stopTopUp()
                if (_state.value.tray && topUpText != null) {
                    _state.update { it.copy(topUpPending = topUpText) }
                    return
                }
                BottomBarManager.showError(
                    title = resources.getString(R.string.error_title_collectionTopUpPending),
                    message = resources.getString(R.string.error_description_collectionTopUpPending),
                )
            }
            is TopUpResult.Blocked -> {
                // The order failed before Google Pay opened, so nothing was charged.
                stopTopUp()
                present(result.block)
            }
        }
    }

    /**
     * GetPaymentIntentId again before a top-up, before paying after one, and before paying again
     * after a failed payment: null, with the outcome shown, when there is no longer a share to pay
     * or the refetch failed. A share still to pay answers [retryAsksFirst] for the payment that
     * follows it, which clears it.
     */
    private suspend fun refetch(pending: ShareToPay.Ready): ShareToPay.Ready? {
        val viewer = viewerId ?: return null
        val found = payments.prepare(pending.request.id, viewer).getOrElse {
            stopTopUp()
            presentSendFailed()
            return null
        }
        when (found) {
            is ShareToPay.Ready -> {
                ready = found
                _state.update { it.copy(amount = found.amount, creator = found.request.creator) }
                return found
            }
            is ShareToPay.NothingToPay -> {
                close()
                onNothingToPay()
            }
            is ShareToPay.Closed -> {
                close()
                presentClosed()
            }
            is ShareToPay.Unavailable -> {
                close()
                onUnavailable()
            }
        }
        return null
    }

    /**
     * Back to the sheet as the balances now plan it: the short state, or the swipe. A top-up the
     * Request screen's button started ([State.direct]) closes the sheet back to the button, which
     * plans again when tapped: sections 1 and 2 have no short state in a sheet.
     */
    private fun stopTopUp() {
        _state.update {
            it.copy(progress = LoadingSuccessState(), finishing = false, open = it.open && !it.direct)
        }
    }

    /**
     * Still short after money landed: the short state again, so the user confirms any further
     * top-up (spec, "Adding money and recovery" item 3). The Request screen's button has no short
     * state of its own, so a payment it started opens the sheet for it.
     */
    private fun showShortState() {
        _state.update { it.copy(progress = LoadingSuccessState(), finishing = false, open = true, direct = false) }
    }

    /**
     * Select Payment Method for a collection the balances can't cover, or null when the onramp can
     * top it up, the balances do cover it, or there is no action to offer.
     *
     * The requester's DM does not depend on the quote: when no deposit can be suggested the sheet
     * still opens with Pay Another Way, and the Deposit row stays when
     * [showDepositWhenQuoteUnavailable] says so (it does: a deposit is USDC at 1:1 and needs no
     * quote). [PaymentMethod.purpose] is what the Deposit USDC screen opens with: the suggestion, or
     * the unpriced payload (no amount card, bill at the held rate or USD 1:1).
     */
    private suspend fun paymentMethodFor(found: ShareToPay.Ready, token: Token): MethodChoice {
        // A cold start reads "not off" until the flags load, which would send a payer whose onramp
        // is off to Google Pay. Wait for the answer (bounded), then choose. Flags that never settle
        // are no answer either: route as off, so the payer can use Deposit USDC rather than a
        // top-up the flags never confirmed (the cost: an eligible payer misses the card option
        // until the flags load; the payer reports the timeout).
        val settled = payer.awaitOnRampSettled()
        if (settled && !payer.onRampIsOff()) return MethodChoice.None
        // The row is drawn only when the DM can be built, so a tap on it always opens something.
        val another = PayAnotherWay.canMessage(found.request)
        val offer = payments.collectionDepositOffer(found.amount, token)
        if (offer !is DepositOffer.Covered && overSendLimit(found.amount)) {
            // A deposit can't make a payment over the per-transaction limit payable, so don't solicit
            // one: say why, on the alert that carries Pay Another Way when the DM can open (no
            // method sheet over it), or with OK alone when there is nobody to message. Either way the
            // alert is the answer: nothing else opens, so no second alert follows on the same tap.
            presentSendLimit(found.request)
            return MethodChoice.Alerted
        }
        val method: PaymentMethod? = when (offer) {
            is DepositOffer.Covered -> null
            is DepositOffer.Suggested -> {
                val purpose = offer.purpose
                // An unknown currency code can't be formatted, but the deposit is still the way to
                // pay: the sheet opens without its balance line rather than falling to a top-up the
                // onramp-off payer can't use.
                val line = purpose.currencyOrNull()?.let { currency ->
                    UsdcDepositSuggestionFormatter(
                        currency = currency,
                        minorDigits = currency.fractionDigits,
                        strings = ResourceUsdcDepositStrings(resources),
                    ).balanceLine(purpose.toSuggestion())
                }
                PaymentMethod(purpose = purpose, balanceLine = line, showPayAnotherWay = another)
            }
            // The sheet needs an action the payer can take: with the Deposit row left out and nobody to
            // message, there is none, so the legacy path handles it.
            is DepositOffer.Unavailable -> {
                val deposit = showDepositWhenQuoteUnavailable()
                if (deposit || another) {
                    PaymentMethod(
                        purpose = offer.purpose.takeIf { deposit },
                        balanceLine = null,
                        showDeposit = deposit,
                        showPayAnotherWay = another,
                    )
                } else {
                    null
                }
            }
        }
        return method?.let(MethodChoice::Sheet) ?: MethodChoice.None
    }

    /** What [paymentMethodFor] decided: pay by the legacy path, open the sheet, or an alert already says what to do. */
    private sealed interface MethodChoice {
        data object None : MethodChoice
        data class Sheet(val method: PaymentMethod) : MethodChoice
        /** The send-limit alert is up (with Pay Another Way when the DM can open); nothing else opens. */
        data object Alerted : MethodChoice
    }

    /**
     * "Transaction Limit Reached", the one alert every pay path shows. When [request]'s requester
     * can be messaged the actions are Pay Another Way (the same DM the method sheet's row opens) and
     * Not Now; with nobody to message, OK alone.
     */
    private fun presentSendLimit(request: PaymentRequest?) {
        val title = resources.getString(R.string.error_title_sendLimitReached)
        val message = resources.getString(R.string.error_description_sendLimitReached)
        if (request == null || !PayAnotherWay.canMessage(request)) {
            BottomBarManager.showAlert(title, message)
            return
        }
        BottomBarManager.showAlert(
            title = title,
            message = message,
            actions = listOf(
                BottomBarAction(
                    text = resources.getString(R.string.action_payAnotherWay),
                    style = BottomBarManager.BottomBarButtonStyle.Filled,
                ) { openPayAnotherWay(request, requesterName(request.creator)) },
                BottomBarAction(
                    text = resources.getString(R.string.action_notNow),
                    style = BottomBarManager.BottomBarButtonStyle.Text,
                ) {},
            ),
        )
    }

    /**
     * The swipe sheet gives way to Select Payment Method, with nothing ordered. The tray has no such
     * sheet: the rail is off after all, so its Pay page shows Add Money in the slot instead.
     */
    private fun showPaymentMethod(method: PaymentMethod) {
        if (_state.value.tray) {
            _state.update { it.copy(progress = LoadingSuccessState(), finishing = false, offersRail = false) }
            return
        }
        _state.update {
            it.copy(
                progress = LoadingSuccessState(),
                finishing = false,
                open = false,
                direct = false,
                paymentMethod = method,
            )
        }
    }

    /** Select Payment Method's "Deposit USDC": the sheet closes, then the deposit screen opens. */
    fun depositUsdc() {
        val purpose = _state.value.paymentMethod?.purpose ?: return
        dismiss()
        openScreen(AppRoute.Transfers.DepositUsdc(purpose))
    }

    /**
     * Select Payment Method's "Pay Another Way": the sheet closes, then the requester's DM opens
     * with a draft that states the amount. Nothing is sent and no chat made until the payer sends.
     */
    fun payAnotherWay(recipientName: String) {
        if (_state.value.paymentMethod == null) return
        openPayAnotherWay(ready?.request, recipientName)
    }

    /** Closes whatever is up, then opens [request]'s requester's DM when one can be built. */
    /** Whether [openPayAnotherWay] would open anything for [request]: the same two branches it takes. */
    private fun offersAnotherWay(request: PaymentRequest): Boolean =
        (request.isDm && request.collection?.amountEach != null) || PayAnotherWay.canMessage(request)

    private fun openPayAnotherWay(request: PaymentRequest?, recipientName: String) {
        // Read before dismiss() drops the request.
        val dm = request?.let { PayAnotherWay.dm(it, recipientName) }
        val draft = request?.takeIf { it.isDm }?.collection?.amountEach?.let(PayAnotherWay::draft)
        dismiss()
        if (draft != null) {
            composeDraft(draft)
            return
        }
        if (dm == null) return
        scope.launch { openScreen(payAnotherWayRoute(dm)) }
    }

    /** Select Payment Method's Cancel, or a tap outside it. */
    fun cancelPaymentMethod() = dismiss()

    /** Closes the sheet mid top-up, where [dismiss] would wait for the spinner. */
    private fun close() {
        stopTopUp()
        dismiss()
    }

    /**
     * The currency pill's pick in an open collection sheet. It replans [plan] and buys nothing:
     * the wallet's selected token and the last paid currency stay as they were.
     */
    fun pickCollectionCurrency(mint: Mint) {
        val now = _state.value
        // Not while a top-up or the payment is under way: the page stays live behind the ring, and
        // a pick would replan the currency that is being paid. A pick also retires the last top-up's
        // "safe in your Dollars" claim, which names Dollars only.
        if (!now.funding || !now.progress.isIdle || now.finishing) return
        clearLandedTopUp()
        collectionPick.value = mint
    }

    /**
     * The outcome is unknown, so refetch: a share that landed after all is paid, and a request
     * closed meanwhile is "Request Closed". The next swipe asks again ([retryAsksFirst]), since the
     * payment can still land after this refetch.
     *
     * A payment the server didn't confirm in time ([PaymentNotConfirmed]) unlocks the sheet and
     * says so before refetching (spec, pay step 4): that server may not answer the refetch either,
     * so it runs outside the request's lock and the user can leave meanwhile.
     *
     * The sheet stays up for the retry, even on a payment the Request screen's top-up started: it
     * is no longer [State.direct], so a stop from this sheet leaves it up.
     */
    private suspend fun afterFailedPayment(pending: ShareToPay.Ready, token: Token, cause: Throwable) {
        analytics.track(sentCash(AnalyticsState.FAILURE, pending, cause.analytics))
        paymentRequestPaid(AnalyticsState.FAILURE, pending, resolveChatKind(pending.request), cause.analytics)
            ?.let(analytics::track)
        retryAsksFirst = true
        val viewer = viewerId
        // Only a refusal in Dollars proves the landed top-up is unspent. Keep the ring locked
        // through the bounded recheck, then close or publish Retry and unlock in one state change.
        val safe = landedTopUp?.takeIf {
            _state.value.tray && !landedTopUpMayBeSpent && cause.isRefusal && token.address == Mint.usdf
        }
        if (safe != null && viewer != null) {
            clearLandedTopUp()
            try {
                showRefetched(payments.prepare(pending.request.id, viewer).getOrNull(), close = ::resetSheet)
            } finally {
                // A terminal answer already dismissed the tray. Cancellation must also release it.
                _state.update {
                    if (!it.finishing) it else it.copy(
                        progress = LoadingSuccessState(), finishing = false, direct = false, topUpSafe = safe,
                    )
                }
            }
            return
        }
        _state.update { it.copy(progress = LoadingSuccessState(), finishing = false, direct = false) }
        if (viewer == null) return
        if (cause is PaymentNotConfirmed) {
            presentPaymentError(cause)
            scope.launch {
                val found = payments.prepare(pending.request.id, viewer).getOrNull()
                // Only onto the sheet it was asked for, and not over a swipe already under way.
                if (ready?.request?.id == pending.request.id && _state.value.progress.isIdle) showRefetched(found)
            }
            return
        }
        clearLandedTopUp()
        if (showRefetched(payments.prepare(pending.request.id, viewer).getOrNull())) presentPaymentError(cause)
    }

    /** A top-up of [usdCents], as "$5.00". */
    private fun topUpText(usdCents: Long): String = CollectionFundingFormatter(
        currency = CurrencyCode.USD,
        minorDigits = CurrencyCode.USD.fractionDigits,
        topUpSourceName = resources.getString(R.string.label_topUpSourceGooglePay),
        strings = ResourceCollectionFundingStrings(resources),
    ).amount(usdCents * MICROS_PER_CENT)

    /**
     * What a refetch after a failed payment found: true while there may still be a share to pay
     * (the refetch failed, or found one), false once the sheet closed with the outcome shown.
     */
    private fun showRefetched(found: ShareToPay?, close: () -> Unit = ::dismiss): Boolean {
        when (found) {
            is ShareToPay.Closed -> {
                close()
                presentClosed()
            }
            is ShareToPay.NothingToPay -> close()
            is ShareToPay.Unavailable -> {
                close()
                onUnavailable()
            }
            is ShareToPay.Ready -> {
                ready = found
                _state.update { it.copy(amount = found.amount, creator = found.request.creator) }
                return true
            }
            null -> return true
        }
        return false
    }

    private fun sentCash(state: AnalyticsState, pending: ShareToPay.Ready, error: String?) =
        TransferEvents.sentCash(state, pending.amount.analytics, error, SendContext.PAYMENT_REQUEST)

    private suspend fun resolveChatKind(request: PaymentRequest): ChatKind {
        if (request.isDm) return ChatKind.DM
        val chatId = request.requestChatId ?: return ChatKind.PRIVATE_GROUP
        return chatKind(chatId)
    }

    private fun paymentRequestPaid(
        state: AnalyticsState,
        pending: ShareToPay.Ready,
        chat: ChatKind,
        error: String?,
    ) = pending.request.requestChatId?.let { requestChatId ->
        PaymentRequestEvents.paid(
            requestId = pending.request.id.analyticsId,
            requesterId = pending.request.creator.analyticsId,
            chatId = requestChatId.analyticsId,
            chat = chat,
            state = state,
            amount = pending.amount.analytics,
            error = error,
        )
    }

    fun dismiss() {
        if (!_state.value.progress.isIdle && !_state.value.progress.success) return
        resetSheet()
    }

    private fun resetSheet() {
        ready = null
        retryAsksFirst = false
        awaitingVerification = false
        collectionPick.value = null
        _state.update {
            it.copy(
                open = false,
                progress = LoadingSuccessState(),
                amount = null,
                creator = null,
                funding = false,
                isDm = false,
                finishing = false,
                direct = false,
                paymentMethod = null,
                tray = false,
                overLimit = false,
                offersRail = false,
                topUpPending = null,
                topUpSafe = null,
                title = null,
                offersAnotherWay = false,
            )
        }
        clearLandedTopUp()
        // After the sheet's state, so no frame replans the open sheet from the balances left.
        payingPlan.value = null
    }

    /**
     * The verification [verify] opened has closed: [verified] when it passed. A pass resumes the
     * payment that stopped for it, in the sheet, or with no sheet when the Request screen's button
     * started it (the sheet opens on Finishing Payment, as for any top-up). Backing out closes it.
     */
    fun onVerified(verified: Boolean) {
        if (!awaitingVerification) return
        awaitingVerification = false
        if (ready == null) return
        if (!verified) {
            dismiss()
            return
        }
        if (!_state.value.direct) _state.update { it.copy(open = true) }
        addAndPay(checkGates = true)
    }

    /** "Add Money" from a modal: the sheet closes, then the deposit screen opens. */
    fun presentDeposit() {
        dismiss()
        scope.launch { payer.depositRoute()?.let(openScreen) }
    }

    private enum class PayBlock {
        OverBalance,
        OverSendLimit,

        /** A collection the balances can't cover: the sheet draws the short state, not a modal. */
        Short,
    }

    /**
     * Why [amount] can't be paid from [token] right now, or null when it can. Presents nothing.
     * With [funding], a short [token] balance is fine when converting other balances covers it.
     */
    private fun payBlock(amount: Fiat, token: Token, funding: Boolean): PayBlock? {
        if (funding) {
            val plan = payments.planCollection(amount, token)
            if (plan != null && !plan.payableWithoutTopUp) return PayBlock.Short
        } else {
            exchange.rateFor(amount.currencyCode)?.let { rate ->
                val balance = tokenCoordinator.balanceForToken(token).convertingTo(rate)
                if (amount.valueGreaterThan(balance)) return PayBlock.OverBalance
            }
        }
        if (overSendLimit(amount)) return PayBlock.OverSendLimit
        return null
    }

    /**
     * Whether the paying balance alone covers [amount], valued at a rate that can price money. With
     * no plan the wallet can't be planned, so only this is known: false when there is no such rate,
     * and false when the balance can't be valued at it inside signed 64 bits. A conversion that
     * overflows is no value, never a large one that reads as covered. The rate must make the same
     * exact fraction ([Rational.fromRate]) as the planner's balances. This is the question iOS
     * answers in `coversWithoutTopUp`, which guards the rate only with `fx > 0`; the overflow check
     * is Android's.
     */
    private fun payingBalanceCovers(amount: Fiat, token: Token): Boolean {
        val rate = exchange.rateFor(amount.currencyCode) ?: return false
        val usdRate = Rational.fromRate(rate.fx) ?: return false
        val balance = tokenCoordinator.balanceForToken(token)
        fiatMicrosFromUsd(balance.quarks, usdRate) ?: return false
        return !amount.valueGreaterThan(balance.convertingTo(rate))
    }

    /**
     * The sheet is open, and no plan can be made now (the rate can't price the wallet). A payer whose
     * paying balance covers the request pays; otherwise the unquoted deposit is offered where the
     * entry path offers it, and a payer with only the onramp is told the balance is short. Nothing is
     * ordered or sent on a guess.
     */
    private suspend fun payOrOfferWithoutPlan(found: ShareToPay.Ready, token: Token, owner: AccountCluster) {
        if (payingBalanceCovers(found.amount, token)) {
            pay(found, token, owner)
            return
        }
        when (val choice = paymentMethodFor(found, token)) {
            is MethodChoice.Sheet -> showPaymentMethod(choice.method)
            MethodChoice.Alerted -> stopTopUp()
            MethodChoice.None -> {
                stopTopUp()
                present(PayBlock.OverBalance)
            }
        }
    }

    private fun overSendLimit(amount: Fiat): Boolean {
        val limit = transactionController.limits.value?.sendLimitFor(amount.currencyCode) ?: return false
        return amount.toDouble() > limit.nextTransaction
    }

    private fun present(block: PayBlock) = when (block) {
        PayBlock.Short -> Unit
        PayBlock.OverBalance -> payer.presentInsufficientBalance(
            onAddMoney = ::presentDeposit,
            // A share is a fixed amount, so the way out is another currency, not a smaller amount.
            message = R.string.description_insufficientBalanceToPayRequest,
        )
        PayBlock.OverSendLimit -> presentSendLimit(ready?.request)
    }

    /** Why a top-up couldn't start, as the Add Cash screen says it (SwapViewModel's purchase gates). */
    private fun present(block: TopUpBlock) {
        when (block) {
            TopUpBlock.GooglePayNotSupported -> BottomBarManager.showAlert(
                title = resources.getString(R.string.error_title_onrampGooglePayNotSupported),
                message = resources.getString(R.string.error_description_onrampGooglePayNotSupported),
            )
            TopUpBlock.GooglePayNoPaymentMethod -> BottomBarManager.showAlert(
                title = resources.getString(R.string.error_title_onrampGooglePayNotReady),
                message = resources.getString(R.string.error_description_onrampGooglePayNotReady),
            )
            is TopUpBlock.WebViewWarning -> BottomBarManager.showAlert(
                title = resources.getString(R.string.error_title_onrampNonStableWebView),
                message = resources.getString(R.string.error_description_onrampNonStableWebView, block.channel),
                actions = listOf(
                    BottomBarAction(
                        text = resources.getString(R.string.action_cancel),
                        style = BottomBarManager.BottomBarButtonStyle.Filled,
                    ) {},
                    BottomBarAction(
                        text = resources.getString(R.string.action_continueAnyway),
                        style = BottomBarManager.BottomBarButtonStyle.Text,
                    ) { addAndPay(checkGates = false) },
                ),
            )
            // Coinbase needs a verified phone or email first. The payment is kept and the sheet
            // hides while the check is up; [onVerified] brings it back and adds and pays again.
            is TopUpBlock.Verification -> {
                stopTopUp()
                awaitingVerification = true
                _state.update { it.copy(open = false) }
                verify(
                    AppRoute.Verification(
                        origin = AppRoute.Token.Swap(SwapPurpose.Buy(Mint.usdf, FundingSource.Coinbase)),
                        includePhone = block.phone,
                        includeEmail = block.email,
                    )
                )
            }
            is TopUpBlock.OrderFailed -> presentTopUpFailed()
        }
    }

    private fun presentTopUpFailed() {
        BottomBarManager.showError(
            title = resources.getString(R.string.error_title_buySellFailed),
            message = resources.getString(R.string.error_description_buySellFailed),
        )
    }

    private fun presentClosed() {
        BottomBarManager.showAlert(
            resources.getString(R.string.error_title_requestClosed),
            resources.getString(R.string.error_description_requestClosed),
        )
    }

    private fun presentSendFailed() {
        BottomBarManager.showError(
            title = resources.getString(R.string.error_title_cashFailedToSend),
            message = resources.getString(R.string.error_description_cashFailedToSend),
        )
    }

    private fun presentPaymentError(cause: Throwable) {
        val (title, message) = when (cause) {
            is CollectionFundingError.ConversionPending ->
                R.string.error_title_collectionConversionPending to R.string.error_description_collectionConversionPending
            is PaymentNotConfirmed ->
                R.string.error_title_paymentNotConfirmed to R.string.error_description_paymentNotConfirmed
            is ComputeVerifiedFiatError.AmountBelowMinimum ->
                R.string.error_title_amountTooSmall to R.string.error_description_amountTooSmall
            is ComputeVerifiedFiatError ->
                R.string.error_title_staleRates to R.string.error_description_staleRates
            else ->
                R.string.error_title_cashFailedToSend to R.string.error_description_cashFailedToSend
        }
        BottomBarManager.showError(title = resources.getString(title), message = resources.getString(message))
    }
}

private const val MICROS_PER_CENT = 10_000L

/**
 * Whether the server answered and refused the payment, so nothing it carried moved. A duplicate
 * intent is not: the payment under that id may have landed.
 */
private val Throwable.isRefusal: Boolean
    get() = when (this) {
        is SubmitIntentError.StaleState -> !isIntentAlreadyExists
        is SubmitIntentError.Denied, is SubmitIntentError.InvalidIntent, is SubmitIntentError.Signature -> true
        else -> false
    }

/** How many more times a payment that failed after a top-up landed is sent before the sheet asks for a swipe. */
internal const val PAY_RETRIES_AFTER_TOP_UP = 3

/** How long the tray's Paid page holds before it closes into the ticket (R19); iOS holds 500 ms. */
internal val TRAY_PAID_HOLD = 500.milliseconds

/**
 * Whether a payment that failed after a top-up is worth sending again unasked. Not one the server
 * didn't confirm: the sheet unlocks on that and says so (spec, pay step 4). Not an amount below
 * the minimum or a currency the wallet no longer knows, which a retry can't change.
 */
private val Throwable.retriesAfterTopUp: Boolean
    get() = this !is CancellationException &&
        this !is PaymentNotConfirmed &&
        this !is ComputeVerifiedFiatError.AmountBelowMinimum &&
        this !is CollectionFundingError.UnknownCurrency

/**
 * The Request screen's Pay for a collection no balance funds. [button] and [footnote] are null when
 * the top-up is the amount and the button reads "Pay $10.00" as it always has (frame 1.1);
 * otherwise "Add $5.00 and Pay $2.00" over the minimum Google Pay takes (2.1).
 */
internal data class CollectionDirectPayUi(
    val button: String? = null,
    val footnote: String? = null,
)
