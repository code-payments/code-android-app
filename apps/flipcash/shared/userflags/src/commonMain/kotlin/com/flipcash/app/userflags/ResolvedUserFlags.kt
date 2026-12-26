package com.flipcash.app.userflags

import com.flipcash.app.userflags.UserFlagsCoordinator.Overrides
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.services.internal.model.thirdparty.OnRampType
import com.flipcash.services.internal.model.thirdparty.UsdcLiquidtyPool
import com.flipcash.services.models.TipPresets
import com.flipcash.services.models.UserFlags
import com.getcode.opencode.model.financial.Fiat
import kotlin.time.Duration

data class ResolvedFlag<T>(
    val serverValue: T,
    val override: FieldOverride<T>,
) {
    val effectiveValue: T get() = when (override) {
        is FieldOverride.None -> serverValue
        is FieldOverride.Value -> override.value
    }

    val isOverridden: Boolean get() = override !is FieldOverride.None
}

/** The explicit override of a Boolean flag, or null while it follows the server (unset). */
val ResolvedFlag<Boolean>.overrideOrNull: Boolean?
    get() = (override as? FieldOverride.Value)?.value

data class ResolvedUserFlags(
    val isStaff: ResolvedFlag<Boolean>,
    val isRegistered: ResolvedFlag<Boolean>,
    val requiresIapForRegistration: ResolvedFlag<Boolean>,
    val preferredOnRampProvider: ResolvedFlag<OnRampProvider.Defined?>,
    val supportedOnRampProviders: ResolvedFlag<List<OnRampProvider.Defined>>,
    /**
     * Whether Coinbase is offered. [ResolvedFlag.serverValue] is whether the supported providers (the
     * server's, or the User Flags screen's override of them) include Coinbase; an explicit
     * [ResolvedFlag.override] wins over that.
     */
    val coinbaseOnRamp: ResolvedFlag<Boolean>,
    val minimumVersion: ResolvedFlag<Int?>,
    val billExchangeDataTimeout: ResolvedFlag<Duration?>,
    val newCurrencyPurchaseAmount: ResolvedFlag<Fiat>,
    val newCurrencyFeeAmount: ResolvedFlag<Fiat>,
    val withdrawalFeeAmount: ResolvedFlag<Fiat>,
    val usdcOnRampLiquidityPool: ResolvedFlag<UsdcLiquidtyPool>,
    val enablePhoneNumberSend: ResolvedFlag<Boolean>,
    val minimumHolderAmountForLeaderboard: ResolvedFlag<Fiat>,
    val requireCoinbaseEmailVerification: ResolvedFlag<Boolean>,
    val tipPresets: ResolvedFlag<List<TipPresets>>,
    val usernameMinBalance: ResolvedFlag<Fiat>,
    val messageEditWindow: ResolvedFlag<Duration?>,
    val messageDeleteWindow: ResolvedFlag<Duration?>,
)

/** The fee [overrides] set, else the one [server] sent, which may be an explicit zero. Null with neither. */
internal fun resolveWithdrawalFee(server: UserFlags?, overrides: Overrides): Fiat? =
    when (val override = overrides.withdrawalFeeAmount) {
        is FieldOverride.None -> server?.withdrawalFeeAmount
        is FieldOverride.Value -> override.value
    }

internal fun UserFlags.resolve(overrides: Overrides): ResolvedUserFlags {
    val supportedProviders = ResolvedFlag(
        supportedOnRampProviders.filterIsInstance<OnRampProvider.Defined>(),
        overrides.supportedOnRampProviders,
    )
    return ResolvedUserFlags(
        isStaff = ResolvedFlag(isStaff, FieldOverride.None),
        isRegistered = ResolvedFlag(isRegistered, FieldOverride.None),
        requiresIapForRegistration = ResolvedFlag(requiresIapForRegistration, FieldOverride.None),
        preferredOnRampProvider = ResolvedFlag(preferredOnRampProvider as? OnRampProvider.Defined, overrides.preferredOnRampProvider),
        supportedOnRampProviders = supportedProviders,
        coinbaseOnRamp = ResolvedFlag(
            serverValue = supportedProviders.effectiveValue.contains(OnRampProvider.Coinbase(OnRampType.Virtual)),
            override = overrides.coinbaseOnRamp,
        ),
        minimumVersion = ResolvedFlag(minimumVersion, overrides.minimumVersion),
        billExchangeDataTimeout = ResolvedFlag(billExchangeDataTimeout, overrides.billExchangeDataTimeout),
        newCurrencyPurchaseAmount = ResolvedFlag(newCurrencyPurchaseAmount, overrides.newCurrencyPurchaseAmount),
        newCurrencyFeeAmount = ResolvedFlag(newCurrencyFeeAmount, overrides.newCurrencyFeeAmount),
        withdrawalFeeAmount = ResolvedFlag(withdrawalFeeAmount, overrides.withdrawalFeeAmount),
        usdcOnRampLiquidityPool = ResolvedFlag(preferredUsdcOnRampLiquidityPool, overrides.preferredUsdcOnRampLiquidityPool),
        enablePhoneNumberSend = ResolvedFlag(enablePhoneNumberSend, FieldOverride.None),
        minimumHolderAmountForLeaderboard = ResolvedFlag(minimumHolderValue, overrides.minimumHolderAmountForLeaderboard),
        requireCoinbaseEmailVerification = ResolvedFlag(requireCoinbaseEmailVerification, overrides.requireCoinbaseEmailVerification),
        tipPresets = ResolvedFlag(tipPresets, FieldOverride.None),
        usernameMinBalance = ResolvedFlag(usernameMinBalance, FieldOverride.None),
        messageEditWindow = ResolvedFlag(messageEditWindow, overrides.messageEditWindow),
        messageDeleteWindow = ResolvedFlag(messageDeleteWindow, overrides.messageDeleteWindow),
    )
}
