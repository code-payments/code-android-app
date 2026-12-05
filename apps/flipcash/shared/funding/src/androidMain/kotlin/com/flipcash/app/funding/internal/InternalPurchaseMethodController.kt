package com.flipcash.app.funding.internal

import com.flipcash.analytics.AddMoneyMethod
import com.flipcash.analytics.events.AddMoneyEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.tokens.FundingSource
import com.flipcash.app.core.tokens.SwapPurpose
import com.flipcash.app.core.ui.forViewer
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.featureflags.observeForceOnrampOff
import com.flipcash.app.funding.PaymentAction
import com.flipcash.app.funding.PurchaseMethod
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.funding.PurchaseMethodMetadata
import com.flipcash.app.funding.PurchaseMethodSelection
import com.flipcash.app.funding.PurchaseMethodState
import com.flipcash.app.funding.PurchasePurpose
import com.flipcash.app.funding.coinbaseOnRampAvailable
import com.flipcash.app.funding.coinbaseOnRampOff
import com.flipcash.app.funding.coinbaseOnRampSettled
import com.flipcash.app.tokens.core.ReservesBalanceProvider
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.services.internal.model.thirdparty.OnRampType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.funding.R
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration.Companion.milliseconds

@Singleton
class InternalPurchaseMethodController @Inject constructor(
    private val userFlags: UserFlagsCoordinator,
    featureFlags: FeatureFlagController,
    reservesBalanceProvider: ReservesBalanceProvider,
    exchange: Exchange,
    private val resources: ResourceHelper,
    private val userManager: UserManager,
    private val analytics: FlipcashAnalytics,
) : PurchaseMethodController {

    private val scope = CoroutineScope(SupervisorJob())

    private val _state = MutableStateFlow(PurchaseMethodState())
    override val state: StateFlow<PurchaseMethodState> = _state.asStateFlow()

    private val _selections = MutableSharedFlow<PurchaseMethodSelection>()
    override val selections: Flow<PurchaseMethodSelection> = _selections.asSharedFlow()

    private val _dismissals = MutableSharedFlow<Unit>()

    init {
        combine(
            userFlags.resolvedFlags
                .map { it.supportedOnRampProviders.effectiveValue }
                .map { it.contains(OnRampProvider.Coinbase(OnRampType.Virtual)) },
            featureFlags.observeForceOnrampOff(),
            userManager.state.map { it.flags != null }.distinctUntilChanged(),
        ) { serverOffers, forceOff, flagsResolved ->
            Triple(
                coinbaseOnRampAvailable(serverOffers, forceOff),
                coinbaseOnRampOff(flagsResolved, serverOffers, forceOff),
                coinbaseOnRampSettled(flagsResolved, forceOff),
            )
        }.onEach { (coinbaseAvailable, coinbaseOff, settled) ->
            _state.update {
                it.copy(
                    coinbaseOnRampAvailable = coinbaseAvailable,
                    coinbaseOnRampOff = coinbaseOff,
                    coinbaseOnRampSettled = settled,
                )
            }
        }.launchIn(scope)

        combine(
            reservesBalanceProvider.observeReservesBalance(),
            exchange.observePreferredRate(),
        ) { balance, rate ->
            LocalFiat(
                usdf = balance,
                nativeAmount = balance.forViewer(rate, exchange.rates()),
            )
        }.onEach { reservesBalance ->
            _state.update { it.copy(reservesBalance = reservesBalance) }
        }.launchIn(scope)

        userFlags.resolvedFlags
            .mapNotNull { it.preferredOnRampProvider.effectiveValue }
            .onEach { provider ->
                _state.update { it.copy(preferredProvider = provider) }
            }.launchIn(scope)
    }

    override fun select(method: PurchaseMethod, metadata: PurchaseMethodMetadata) {
        scope.launch {
            _selections.emit(PurchaseMethodSelection(method, metadata))
        }
    }

    override fun present(metadata: PurchaseMethodMetadata) {
        _state.update { it.copy(canUseOtherWallets = metadata.canUseOtherWallets) }

        var selected = false

        BottomBarManager.showMessage(
            title = resources.getString(R.string.prompt_title_addMoneyWith),
            actions = purchaseOptions(_state.value, metadata, resources) { method ->
                selected = true
                scope.launch {
                    val selection = PurchaseMethodSelection(method, metadata)
                    delay(300.milliseconds)
                    _selections.emit(selection)
                }
            },
            showCancel = false,
            showScrim = true,
            onDismiss = {
                if (!selected) {
                    scope.launch { _dismissals.emit(Unit) }
                }
            },
        )
    }

    override suspend fun presentDepositOptions(popToRoot: Boolean): AppRoute? {
        delay(150.milliseconds)
        present(PurchaseMethodMetadata(
            mint = Mint.usdf,
            purpose = PurchasePurpose.Deposit,
            paymentAction = PaymentAction.Plain,
            showReserves = false,
            canUseOtherWallets = true)
        )

        val result = merge(
            selections.map { it.method },
            _dismissals.map { null },
        ).first()

        when (result) {
            PurchaseMethod.CoinbaseOnRamp ->
                analytics.track(AddMoneyEvents.methodSelected(AddMoneyMethod.COINBASE))
            PurchaseMethod.PhantomWallet ->
                analytics.track(AddMoneyEvents.methodSelected(AddMoneyMethod.PHANTOM))
            PurchaseMethod.OtherWallet ->
                analytics.track(AddMoneyEvents.methodSelected(AddMoneyMethod.OTHER_WALLET))
            is PurchaseMethod.CashReserves ->
                analytics.track(AddMoneyEvents.methodSelected(AddMoneyMethod.RESERVES))
            null -> Unit
        }

        return when (result) {
            PurchaseMethod.CoinbaseOnRamp -> {
                val profile = userManager.profile
                val needsPhone = profile?.verifiedPhoneNumber == null
                val needsEmailVerification = userFlags.resolvedFlags.value
                    .requireCoinbaseEmailVerification.effectiveValue
                // Match CoinbaseOnRampController.resolveEmail(): when verification is required only a
                // server-verified email is usable, otherwise any entered email counts. Diverging here
                // (forcing verification whenever the flag is on) made this gate disagree with the
                // purchase-time check and could send an already-verified user to verification.
                val email = if (needsEmailVerification) {
                    profile?.verifiedEmailAddress
                } else {
                    profile?.email?.value
                }
                val needsEmail = email == null
                trace("needsPhone: $needsPhone, needsEmail: $needsEmail, needsEmailVerification: $needsEmailVerification")
                val swapRoute = AppRoute.Token.Swap(
                    purpose = SwapPurpose.Buy(Mint.usdf, FundingSource.Coinbase),
                    popToRoot = popToRoot,
                )
                if (needsPhone || needsEmail) {
                    AppRoute.Verification(
                        origin = swapRoute,
                        includePhone = needsPhone,
                        includeEmail = needsEmail,
                        target = swapRoute,
                    )
                } else {
                    swapRoute
                }
            }

            PurchaseMethod.PhantomWallet -> AppRoute.Token.Swap(
                purpose = SwapPurpose.Buy(Mint.usdf, FundingSource.Phantom),
                popToRoot = popToRoot,
            )

            PurchaseMethod.OtherWallet -> AppRoute.Transfers.Deposit(showOtherOptions = true)
            is PurchaseMethod.CashReserves -> null
            null -> null
        }
    }
}
