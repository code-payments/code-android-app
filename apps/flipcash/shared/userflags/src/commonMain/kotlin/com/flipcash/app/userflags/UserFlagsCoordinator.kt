package com.flipcash.app.userflags

import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.flipcash.services.internal.model.thirdparty.OnRampType
import com.flipcash.services.internal.model.thirdparty.UsdcLiquidtyPool
import com.flipcash.services.models.TipPresets
import com.flipcash.services.models.UserFlags
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

@Singleton
class UserFlagsCoordinator @Inject constructor(
    private val files: UserFlagsFiles,
    private val userManager: UserManager,
    dispatchers: DispatcherProvider,
) {
    data class Overrides(
        val preferredOnRampProvider: FieldOverride<OnRampProvider.Defined?>,
        val supportedOnRampProviders: FieldOverride<List<OnRampProvider.Defined>>,
        val coinbaseOnRamp: FieldOverride<Boolean>,
        val minimumVersion: FieldOverride<Int?>,
        val billExchangeDataTimeout: FieldOverride<Duration?>,
        val newCurrencyPurchaseAmount: FieldOverride<Fiat>,
        val newCurrencyFeeAmount: FieldOverride<Fiat>,
        val withdrawalFeeAmount: FieldOverride<Fiat>,
        val preferredUsdcOnRampLiquidityPool: FieldOverride<UsdcLiquidtyPool>,
        val minimumHolderAmountForLeaderboard: FieldOverride<Fiat>,
        val requireCoinbaseEmailVerification: FieldOverride<Boolean>,
        val messageEditWindow: FieldOverride<Duration?>,
        val messageDeleteWindow: FieldOverride<Duration?>,
    ) {
        companion object {
            val None = Overrides(
                preferredOnRampProvider = FieldOverride.None,
                supportedOnRampProviders = FieldOverride.None,
                coinbaseOnRamp = FieldOverride.None,
                minimumVersion = FieldOverride.None,
                billExchangeDataTimeout = FieldOverride.None,
                newCurrencyPurchaseAmount = FieldOverride.None,
                newCurrencyFeeAmount = FieldOverride.None,
                withdrawalFeeAmount = FieldOverride.None,
                preferredUsdcOnRampLiquidityPool = FieldOverride.None,
                minimumHolderAmountForLeaderboard = FieldOverride.None,
                requireCoinbaseEmailVerification = FieldOverride.None,
                messageEditWindow = FieldOverride.None,
                messageDeleteWindow = FieldOverride.None,
            )
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    init {
        // Delete the backing file before DataStore reads it to avoid a race
        // where stale overrides restored from backup are briefly visible.
        val marker = File(files.noBackupDir, "user-flag-overrides-initialized")
        if (!marker.exists()) {
            files.dataStoreFile("user-flag-overrides").delete()
            marker.createNewFile()
        }

        scope.launch {
            userManager.state
                .map { it.flags }
                .filterNotNull()
                .distinctUntilChanged()
                .collect { flags -> persistFlags(flags) }
        }
    }

    private val dataStore = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = { files.dataStoreFile("user-flag-overrides") }
    )

    // Parse DataStore prefs → Overrides
    private val storedOverrides: Flow<Overrides> = dataStore.data.map { prefs ->
        Overrides(
            preferredOnRampProvider = prefs.readOverride(Field.PreferredProvider),
            supportedOnRampProviders = prefs.readOverride(Field.SupportedProviders),
            coinbaseOnRamp = prefs.readOverride(Field.CoinbaseOnRamp),
            minimumVersion = prefs.readOverride(Field.MinimumVersion),
            billExchangeDataTimeout = prefs.readOverride(Field.BillExchangeDataTimeout),
            newCurrencyPurchaseAmount = prefs.readOverride(Field.NewCurrencyPurchaseAmount),
            newCurrencyFeeAmount = prefs.readOverride(Field.NewCurrencyFeeAmount),
            withdrawalFeeAmount = prefs.readOverride(Field.WithdrawalFeeAmount),
            preferredUsdcOnRampLiquidityPool = prefs.readOverride(Field.PreferredUsdcOnRampLiquidityPool),
            minimumHolderAmountForLeaderboard = prefs.readOverride(Field.MinimumHolderAmountForLeaderboard),
            requireCoinbaseEmailVerification = prefs.readOverride(Field.RequireCoinbaseEmailVerification),
            messageEditWindow = prefs.readOverride(Field.MessageEditWindow),
            messageDeleteWindow = prefs.readOverride(Field.MessageDeleteWindow),
        )
    }

    private val overrides: StateFlow<Overrides> =
        storedOverrides.stateIn(scope, SharingStarted.Eagerly, Overrides.None)

    val resolvedFlags: StateFlow<ResolvedUserFlags> = combine(
        userManager.state.map { it.flags }.distinctUntilChanged(),
        overrides
    ) { server, overrides ->
        server?.resolve(overrides) ?: UserFlags.Default.resolve(overrides)
    }.stateIn(scope, SharingStarted.Eagerly, UserFlags.Default.resolve(Overrides.None))

    /**
     * The withdrawal fee to charge, or null while the server hasn't said and nothing overrides it.
     * [resolvedFlags] reads that as [UserFlags.Default]'s zero, which can't be told from a free
     * withdrawal the server did send.
     */
    val withdrawalFee: StateFlow<Fiat?> = combine(
        userManager.state.map { it.flags }.distinctUntilChanged(),
        overrides,
        ::resolveWithdrawalFee,
    ).stateIn(scope, SharingStarted.Eagerly, null)

    /**
     * The withdrawal fee [server] sets, for flags fetched just now rather than the ones [withdrawalFee]
     * has cached. A staff override still wins, read from disk so one isn't missed before it has loaded.
     */
    suspend fun withdrawalFeeFor(server: UserFlags): Fiat? = resolveWithdrawalFee(server, storedOverrides.first())

    /**
     * [resolvedFlags] worked out from the server flags as they are at the call. [resolvedFlags] is
     * fed by a collector, so its value trails a change by a dispatch; a caller that acts on a flag
     * at once reads this.
     */
    fun currentFlags(): ResolvedUserFlags =
        (userManager.userFlags ?: UserFlags.Default).resolve(overrides.value)

    fun <Stored, Domain> set(field: Field<Stored, Domain>, value: Domain) {
        scope.launch {
            dataStore.edit { it[field.preferenceKey] = field.encode(value) }
        }
    }

    fun clear(field: Field<*, *>) {
        scope.launch { dataStore.edit { it.remove(field.preferenceKey) } }
    }

    fun clearAll() {
        scope.launch { dataStore.edit { it.clear() } }
    }

    // --- Server flags cache ---

    private val cacheDataStore = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        scope = scope,
        produceFile = { files.dataStoreFile("cached-user-flags") }
    )

    suspend fun restoreFlags() {
        val prefs = cacheDataStore.data.first()
        val raw = prefs[KEY_CACHED_FLAGS] ?: return
        val cached = runCatching { json.decodeFromString<CachedFlags>(raw) }.getOrNull() ?: return
        userManager.set(cached.toDomain())
    }

    suspend fun resetCache() {
        cacheDataStore.edit { it.remove(KEY_CACHED_FLAGS) }
    }

    private suspend fun persistFlags(flags: UserFlags) {
        val cached = CachedFlags.fromDomain(flags)
        val raw = json.encodeToString(cached)
        cacheDataStore.edit { it[KEY_CACHED_FLAGS] = raw }
    }

    companion object {
        private val KEY_CACHED_FLAGS = stringPreferencesKey("cached_flags_json")
    }
}

@Serializable
private data class CachedFlags(
    val isStaff: Boolean,
    val isRegistered: Boolean,
    val requiresIapForRegistration: Boolean,
    val preferredOnRampProvider: CachedOnRampProvider? = null,
    val supportedOnRampProviders: List<CachedOnRampProvider> = emptyList(),
    val minimumVersion: Int? = null,
    val billExchangeDataTimeoutMillis: Long? = null,
    val newCurrencyPurchaseAmount: CachedFiat,
    val newCurrencyFeeAmount: CachedFiat,
    // Absent from flags cached before these fields existed; decode to UserFlags.Default's value.
    val newCurrencyV2PurchaseAmount: CachedFiat = CachedFiat.fromDomain(UserFlags.Default.newCurrencyV2PurchaseAmount),
    val newCurrencyV2FeeAmount: CachedFiat = CachedFiat.fromDomain(UserFlags.Default.newCurrencyV2FeeAmount),
    val withdrawalFeeAmount: CachedFiat,
    val preferredUsdcOnRampLiquidityPool: String,
    val enablePhoneNumberSend: Boolean,
    val minimumHolderValue: CachedFiat,
    val requireCoinbaseEmailVerification: Boolean,
    val tipPresets: List<CachedTipPresets> = emptyList(),
    val usernameMinBalance: CachedFiat = CachedFiat(quarks = 0),
    val messageEditWindowMillis: Long? = null,
    val messageDeleteWindowMillis: Long? = null,
) {
    fun toDomain(): UserFlags = UserFlags(
        isStaff = isStaff,
        isRegistered = isRegistered,
        requiresIapForRegistration = requiresIapForRegistration,
        preferredOnRampProvider = preferredOnRampProvider?.toDomain(),
        supportedOnRampProviders = supportedOnRampProviders.mapNotNull { it.toDomain() },
        minimumVersion = minimumVersion,
        billExchangeDataTimeout = billExchangeDataTimeoutMillis?.milliseconds,
        newCurrencyPurchaseAmount = newCurrencyPurchaseAmount.toDomain(),
        newCurrencyFeeAmount = newCurrencyFeeAmount.toDomain(),
        newCurrencyV2PurchaseAmount = newCurrencyV2PurchaseAmount.toDomain(),
        newCurrencyV2FeeAmount = newCurrencyV2FeeAmount.toDomain(),
        withdrawalFeeAmount = withdrawalFeeAmount.toDomain(),
        preferredUsdcOnRampLiquidityPool = runCatching {
            UsdcLiquidtyPool.valueOf(preferredUsdcOnRampLiquidityPool)
        }.getOrDefault(UsdcLiquidtyPool.Unknown),
        enablePhoneNumberSend = enablePhoneNumberSend,
        minimumHolderValue = minimumHolderValue.toDomain(),
        requireCoinbaseEmailVerification = requireCoinbaseEmailVerification,
        tipPresets = tipPresets.map { it.toDomain() },
        usernameMinBalance = usernameMinBalance.toDomain(),
        messageEditWindow = messageEditWindowMillis?.milliseconds,
        messageDeleteWindow = messageDeleteWindowMillis?.milliseconds,
    )

    companion object {
        fun fromDomain(flags: UserFlags): CachedFlags = CachedFlags(
            isStaff = flags.isStaff,
            isRegistered = flags.isRegistered,
            requiresIapForRegistration = flags.requiresIapForRegistration,
            preferredOnRampProvider = flags.preferredOnRampProvider?.let {
                CachedOnRampProvider.fromDomain(it)
            },
            supportedOnRampProviders = flags.supportedOnRampProviders.map {
                CachedOnRampProvider.fromDomain(it)
            },
            minimumVersion = flags.minimumVersion,
            billExchangeDataTimeoutMillis = flags.billExchangeDataTimeout?.inWholeMilliseconds,
            newCurrencyPurchaseAmount = CachedFiat.fromDomain(flags.newCurrencyPurchaseAmount),
            newCurrencyFeeAmount = CachedFiat.fromDomain(flags.newCurrencyFeeAmount),
            newCurrencyV2PurchaseAmount = CachedFiat.fromDomain(flags.newCurrencyV2PurchaseAmount),
            newCurrencyV2FeeAmount = CachedFiat.fromDomain(flags.newCurrencyV2FeeAmount),
            withdrawalFeeAmount = CachedFiat.fromDomain(flags.withdrawalFeeAmount),
            preferredUsdcOnRampLiquidityPool = flags.preferredUsdcOnRampLiquidityPool.name,
            enablePhoneNumberSend = flags.enablePhoneNumberSend,
            minimumHolderValue = CachedFiat.fromDomain(flags.minimumHolderValue),
            requireCoinbaseEmailVerification = flags.requireCoinbaseEmailVerification,
            tipPresets = flags.tipPresets.map { CachedTipPresets.fromDomain(it) },
            usernameMinBalance = CachedFiat.fromDomain(flags.usernameMinBalance),
            messageEditWindowMillis = flags.messageEditWindow?.inWholeMilliseconds,
            messageDeleteWindowMillis = flags.messageDeleteWindow?.inWholeMilliseconds,
        )
    }
}

@Serializable
private data class CachedTipPresets(
    val region: String,
    val minimum: Double,
    val low: Double,
    val medium: Double,
    val high: Double,
) {
    fun toDomain(): TipPresets = TipPresets(
        region = region,
        minimum = minimum,
        low = low,
        medium = medium,
        high = high,
    )

    companion object {
        fun fromDomain(presets: TipPresets): CachedTipPresets = CachedTipPresets(
            region = presets.region,
            minimum = presets.minimum,
            low = presets.low,
            medium = presets.medium,
            high = presets.high,
        )
    }
}

@Serializable
private data class CachedOnRampProvider(
    val tag: String,
    val coinbaseType: String? = null,
) {
    fun toDomain(): OnRampProvider? = when (tag) {
        "manual_deposit" -> OnRampProvider.ManualDeposit
        "phantom" -> OnRampProvider.Phantom
        "coinbase" -> {
            val type = coinbaseType?.let {
                runCatching { OnRampType.valueOf(it) }.getOrNull()
            } ?: OnRampType.Virtual
            OnRampProvider.Coinbase(type)
        }
        else -> null
    }

    companion object {
        fun fromDomain(provider: OnRampProvider): CachedOnRampProvider = when (provider) {
            is OnRampProvider.ManualDeposit -> CachedOnRampProvider(tag = "manual_deposit")
            is OnRampProvider.Phantom -> CachedOnRampProvider(tag = "phantom")
            is OnRampProvider.Coinbase -> CachedOnRampProvider(
                tag = "coinbase",
                coinbaseType = provider.type.name,
            )
            is OnRampProvider.Unknown -> CachedOnRampProvider(tag = "unknown")
        }
    }
}

@Serializable
private data class CachedFiat(
    val quarks: Long,
    val currencyCode: String = "USD",
) {
    fun toDomain(): Fiat = Fiat(
        quarks = quarks,
        currencyCode = runCatching { CurrencyCode.valueOf(currencyCode) }
            .getOrDefault(CurrencyCode.USD),
    )

    companion object {
        fun fromDomain(fiat: Fiat): CachedFiat = CachedFiat(
            quarks = fiat.quarks,
            currencyCode = fiat.currencyCode.name,
        )
    }
}