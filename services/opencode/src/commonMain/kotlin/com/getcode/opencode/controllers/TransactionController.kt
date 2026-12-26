package com.getcode.opencode.controllers

import com.getcode.ed25519kmp.Ed25519.KeyPair
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.valuedAt
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.internal.network.api.intents.IntentDistribution
import com.getcode.opencode.internal.network.api.intents.IntentRemoteReceive
import com.getcode.opencode.internal.network.api.intents.IntentRemoteSend
import com.getcode.opencode.internal.network.api.intents.IntentMultiTransfer
import com.getcode.opencode.internal.network.api.intents.IntentTransfer
import com.getcode.opencode.internal.extensions.exchangeDataFor
import com.getcode.opencode.internal.solana.extensions.newInstance
import com.getcode.opencode.internal.network.api.intents.IntentWithdraw
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.GiftCardAccount
import com.getcode.opencode.model.core.errors.GetIntentMetadataError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.financial.Distribution
import com.getcode.opencode.model.financial.Fee
import com.getcode.opencode.model.financial.FeeType
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Limits
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.solana.keys.TimelockDerivedAccounts
import com.getcode.opencode.model.transactions.ExchangeData
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapMetadata
import com.getcode.opencode.model.transactions.StatefulSwapRequest
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.transactions.TransactionMetadata
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.opencode.repositories.TransactionRepository
import com.getcode.opencode.solana.intents.IntentType
import com.getcode.opencode.utils.flowInterval
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.getcode.utils.TraceType
import com.getcode.utils.base64
import com.getcode.utils.trace
import com.getcode.vendor.Base58
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.reflect.KClass
import kotlin.reflect.safeCast
import kotlin.time.Clock
import kotlin.time.Duration

@Singleton
class TransactionController @Inject constructor(
    private val repository: TransactionRepository,
    private val swapRepository: SwapRepository,
    private val accountController: AccountController,
) : TransactionOperations {
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private fun refreshAccountState() {
        scope.launch { accountController.refreshAccountState() }
    }

    private val _limits = MutableStateFlow<Limits?>(Limits.Empty)
    override val limits: StateFlow<Limits?>
        get() = _limits.asStateFlow()

    override val areLimitsStale: Boolean
        get() = _limits.value == null || _limits.value?.isStale == true

    override suspend fun updateLimits(owner: AccountCluster, force: Boolean) {
        if (areLimitsStale || force) {
            val since = Clock.System.now()
            trace(
                tag = "Transactions",
                message = "updating limits from $since",
                type = TraceType.Process
            )
            repository.getLimits(
                owner = owner.authority.keyPair,
                consumedSince = since
            ).onSuccess {
                _limits.value = it
            }.onFailure {
                trace(
                    tag = "Transactions",
                    message = "Failed to update limits",
                    error = it
                )
            }
        }
    }

    suspend fun transfer(
        amount: LocalFiat,
        mint: Mint,
        source: AccountCluster,
        destination: PublicKey,
        rendezvous: PublicKey,
        scope: CoroutineScope = this.scope,
        exchangeData: ExchangeData.Verified,
    ): Result<IntentType> {
        val intent = IntentTransfer.create(
            amount = amount,
            mint = mint,
            sourceCluster = source,
            destination = destination,
            rendezvous = rendezvous,
            exchangeData = exchangeData,
        )

        return submitIntent(scope, intent, source.authority.keyPair)
    }

    /**
     * Sends funds directly to another user's vault by resolving their
     * [destinationOwner] into a timelock-derived vault address.
     *
     * [intentId] is the id the server issued for this payment, if any. Submitting twice under the
     * same id lands once, which makes a retry safe. Never log it.
     */
    suspend fun directTransfer(
        amount: VerifiedFiat,
        token: Token,
        source: AccountCluster,
        destinationOwner: PublicKey,
        appMetadata: ByteArray? = null,
        scope: CoroutineScope = this.scope,
        intentId: PublicKey? = null,
        streamTimeout: Duration? = null,
    ): Result<IntentType> {
        val verifiedState = amount.verifiedState
            ?: return Result.failure(IllegalStateException("No verified state"))

        val timelock = TimelockDerivedAccounts.newInstance(owner = destinationOwner, token = token)
        val destinationVault = timelock.vault.publicKey

        val intent = IntentTransfer.create(
            amount = amount.localFiat,
            mint = token.address,
            sourceCluster = source,
            destination = destinationVault,
            destinationOwner = destinationOwner,
            verifiedState = verifiedState,
            appMetadata = appMetadata,
            intentId = intentId,
        )

        return submitIntent(scope, intent, source.authority.keyPair, streamTimeout)
    }

    /**
     * Sends funds to several users' vaults in a single SendPublicMultiPayment intent. Each
     * payment carries its own amount; all must share one verified state (rate and reserve).
     */
    suspend fun directMultiTransfer(
        payments: List<Pair<PublicKey, LocalFiat>>,
        verifiedState: VerifiedState,
        token: Token,
        source: AccountCluster,
        appMetadata: ByteArray? = null,
        scope: CoroutineScope = this.scope,
    ): Result<IntentType> {
        val intent = runCatching {
            IntentMultiTransfer.create(
                shares = payments.map { (destinationOwner, amount) ->
                    val vault = TimelockDerivedAccounts.newInstance(owner = destinationOwner, token = token).vault.publicKey
                    IntentMultiTransfer.Share(
                        destination = vault,
                        destinationOwner = destinationOwner,
                        amount = amount,
                    )
                },
                mint = token.address,
                sourceCluster = source,
                verifiedState = verifiedState,
                appMetadata = appMetadata,
            )
        }.getOrElse { return Result.failure(it) }

        return submitIntent(scope, intent, source.authority.keyPair)
    }

    override suspend fun withdraw(
        amount: VerifiedFiat,
        mint: Mint,
        owner: AccountCluster,
        destination: PublicKey,
        destinationOwner: PublicKey?,
        fee: Fiat?,
        scope: CoroutineScope,
    ): Result<IntentType> {
        trace(
            tag = "TransactionController",
            message = "Starting withdrawal",
            type = TraceType.Process,
            metadata = {
                "amount (native)" to amount.localFiat.nativeAmount.formatted()
                "amount (underlying)" to amount.localFiat.underlyingTokenAmount.formatted()
                "amount currency" to amount.localFiat.nativeAmount.currencyCode.name
                "fee" to (fee?.formatted() ?: "none")
                "mint" to mint.base58()
            }
        )

        val verifiedState = amount.verifiedState
            ?: return Result.failure(SwapError.Other(IllegalStateException("No verified state found")))

        val intent = IntentWithdraw.create(
            amount = amount.localFiat,
            mint = mint,
            fee = fee?.let { Fee(it, FeeType.CreateOnSendWithdrawal) },
            sourceCluster = owner,
            destination = destination,
            destinationOwner = destinationOwner,
            verifiedState = verifiedState,
        )

        return submitIntent(scope, intent, owner.authority.keyPair)
            .onSuccess {
                refreshAccountState()
            }
    }

    override suspend fun withdrawUsdf(
        amount: VerifiedFiat,
        owner: AccountCluster,
        destination: PublicKey,
        destinationOwner: PublicKey,
        fee: LocalFiat,
        swapId: SwapId?,
        source: SwapFundingSource.SubmitIntent?,
        mayFund: () -> Boolean,
    ): Result<SwapId> {
        trace(
            tag = "TransactionController",
            message = "Starting USDF->USDC withdrawal",
            type = TraceType.Process,
            metadata = {
                "amount (native)" to "${amount.localFiat.nativeAmount.formatted()} (${amount.localFiat.nativeAmount.currencyCode})"
                "amount (underlying)" to "${amount.localFiat.underlyingTokenAmount.formatted()} (${amount.localFiat.underlyingTokenAmount.currencyCode})"
                "fee (native)" to "${fee.nativeAmount.formatted()} (${fee.nativeAmount.currencyCode})"
                "fee (underlying)" to "${fee.underlyingTokenAmount.formatted()} (${fee.underlyingTokenAmount.currencyCode})"
            }
        )

        val verifiedState = amount.verifiedState
            ?: return Result.failure(SwapError.Other(IllegalStateException("No verified state found")))

        return repository.withdrawUsdf(
            scope = scope,
            owner = owner,
            amount = amount.localFiat,
            fee = fee,
            destinationOwner = destinationOwner,
            verifiedState = verifiedState,
            swapId = swapId,
            source = source,
            mayFund = mayFund,
        ).onSuccess { refreshAccountState() }.onFailure { error ->
            trace(
                tag = "TransactionController",
                message = error.message.orEmpty(),
                type = TraceType.Error,
                error = error
            )
        }
    }

    suspend fun remoteSend(
        giftCard: GiftCardAccount,
        amount: LocalFiat,
        token: Token,
        owner: AccountCluster,
        source: AccountCluster,
        rendezvous: PublicKey,
        verifiedState: VerifiedState,
        scope: CoroutineScope = this.scope,
    ): Result<IntentType> {

        val intent = IntentRemoteSend.create(
            amount = amount,
            token = token,
            owner = owner,
            source = source,
            giftCard = giftCard,
            rendezvous = rendezvous,
            verifiedState = verifiedState,
        )

        return submitIntent(scope, intent, owner.authority.keyPair)
            .onFailure {
                trace(
                    tag = "Transactions",
                    message = "Failed to fund cash link",
                    error = it,
                    type = TraceType.Process
                )
            }
    }

    override suspend fun cancelRemoteSend(
        owner: AccountCluster,
        vault: PublicKey,
    ): Result<Unit> {
        trace(
            tag = "Transactions",
            message = "Canceling remote send for vault ${vault.bytes.base64}",
            type = TraceType.User
        )
        return repository.voidGiftCard(owner.authority.keyPair, vault)
            .onSuccess { refreshAccountState() }
            .onFailure {
                trace(
                    tag = "Transactions",
                    message = "Failed to cancel cash link",
                    error = it,
                    type = TraceType.Process
                )
            }
    }

    suspend fun receiveRemotely(
        owner: AccountCluster,
        giftCard: GiftCardAccount,
        amount: LocalFiat,
        mint: Mint,
    ): Result<IntentType> {
        val intent = IntentRemoteReceive.create(
            amount = amount,
            giftCard = giftCard,
            owner = owner,
            mint = mint
        )

        return submitIntent(scope, intent, owner.authority.keyPair)
    }

    suspend fun distributeFunds(
        owner: AccountCluster,
        from: AccountCluster,
        distributions: List<Distribution>,
        mint: Mint,
    ): Result<IntentType> {
        val intent = IntentDistribution.create(
            owner = owner,
            source = from,
            distributions = distributions,
            mint = mint
        )

        return submitIntent(scope, intent, owner.authority.keyPair)
    }

    override suspend fun buy(
        owner: AccountCluster,
        amount: VerifiedFiat,
        feeAmount: LocalFiat?,
        swapId: SwapId?,
        of: Token,
        source: SwapFundingSource,
        fund: (suspend (StatefulSwapRequest) -> Result<Unit>)?,
    ): Result<SwapId> {
        trace("Starting ${amount.localFiat.nativeAmount.formatted()} buy of ${of.symbol}")
        val tokenizedOwner = owner.withTimelockForToken(of)

        // A Token whose launchpadMetadata is null and whose address isn't USDF is
        // a freshly-launched stub (see MintMetadata.fromLaunch). For that case the
        // on-chain VM doesn't exist yet; the atomic new-currency swap transaction
        // itself creates the VM (VM::InitializeVm) and the VM deposit ATA
        // (CreateIdempotent), so no pre-flight createUserAccount call is needed —
        // and attempting one would fail against a non-existent VM.
        val isFreshlyLaunchedStub =
            of.launchpadMetadata == null && of.address != Mint.usdf

        // create an account if we don't currently have one for this token
        val accountResult = when {
            isFreshlyLaunchedStub -> Result.success(Unit)
            accountController.hasAccountFor(of.address) -> Result.success(Unit)
            else -> accountController.createUserAccount(
                ownerForMint = tokenizedOwner,
                mint = of.address,
            )
        }

        val verifiedState = amount.verifiedState
            ?: return Result.failure(SwapError.Other(IllegalStateException("No verified state found")))

        return accountResult.fold(
            onSuccess = {
                repository.buy(
                    scope = scope,
                    swapId = swapId,
                    owner = owner,
                    amount = amount.localFiat,
                    feeAmount = feeAmount,
                    of = of,
                    source = source,
                    fund = fund,
                    verifiedState = verifiedState,
                ).onSuccess { refreshAccountState() }
            },
            onFailure = { error ->
                trace(
                    tag = "TransactionController",
                    message = error.message.orEmpty(),
                    type = TraceType.Error,
                    error = error
                )
                Result.failure(error)
            }
        )
    }

    override suspend fun sell(
        owner: AccountCluster,
        amount: VerifiedFiat,
        of: Token,
        swapId: SwapId?,
        source: SwapFundingSource,
        mayFund: () -> Boolean,
    ): Result<SwapId> {
        val verifiedState = amount.verifiedState
            ?: return Result.failure(SwapError.Other(IllegalStateException("No verified state found")))

        return repository.sell(
            scope = scope,
            owner = owner,
            amount = amount.localFiat,
            of = of,
            swapId = swapId,
            source = source,
            verifiedState = verifiedState,
            mayFund = mayFund,
        )
            .onSuccess { refreshAccountState() }
            .onFailure { error ->
                trace(
                    tag = "TransactionController",
                    message = error.message.orEmpty(),
                    type = TraceType.Error,
                    error = error
                )
            }
    }

    override suspend fun swap(
        owner: AccountCluster,
        amount: VerifiedFiat,
        feeAmount: LocalFiat?,
        from: Token,
        to: Token,
        swapId: SwapId?,
        source: SwapFundingSource,
        fund: (suspend (StatefulSwapRequest) -> Result<Unit>)?,
    ): Result<SwapId> = doCrossCurrencySwap(
        owner = owner,
        amount = amount,
        feeAmount = feeAmount,
        from = from,
        to = to,
        fullAmountExchangeData = null,
        swapId = swapId,
        source = source,
        fund = fund,
    )

    override suspend fun fundSwap(
        owner: AccountCluster,
        from: Token,
        amount: VerifiedFiat,
        fundingId: List<Byte>,
        mayFund: () -> Boolean,
    ): Result<Unit> {
        val verifiedState = amount.verifiedState
            ?: return Result.failure(SwapError.Other(IllegalStateException("No verified state found")))

        return repository.fundSwap(
            scope = scope,
            owner = owner,
            from = from,
            amount = amount.localFiat,
            fundingId = fundingId,
            verifiedState = verifiedState,
            mayFund = mayFund,
        )
            .onSuccess { refreshAccountState() }
            .onFailure { error ->
                trace(
                    tag = "TransactionController",
                    message = error.message.orEmpty(),
                    type = TraceType.Error,
                    error = error
                )
            }
    }

    /**
     * Funds a brand-new currency launch of the freshly-launched stub [newToken] using [fundingSource]. USDF
     * triggers a plain [buy] of [newToken] under the hood; any other currency triggers the treasury-funded
     * swap that creates and funds the new currency in a single transaction, deriving the required
     * full-amount exchange data from [amount]'s verified state.
     */
    suspend fun launchToken(
        owner: AccountCluster,
        amount: VerifiedFiat,
        fullAmount: Fiat,
        feeAmount: LocalFiat? = null,
        fundingSource: Token,
        newToken: Token,
        swapId: SwapId? = null,
        source: SwapFundingSource = SwapFundingSource.SubmitIntent(),
        fund: (suspend (StatefulSwapRequest) -> Result<Unit>)? = null,
    ): Result<SwapId> {
        if (fundingSource.address == Mint.usdf) {
            // USDF-backed launch is just a buy of the freshly-launched stub.
            return buy(
                owner = owner,
                amount = amount,
                feeAmount = feeAmount,
                swapId = swapId,
                of = newToken,
                source = source,
                fund = fund,
            )
        }

        // The treasury flow is checked against the exact USD launch cost, but compute() reports a
        // bonding-curve sell estimate as the native amount — pin it to [fullAmount], keeping the
        // funding-token quarks. The pinned amount feeds both the full-amount exchange data and the
        // swap (whose funding intent is validated against the same USD value).
        val funded = amount.valuedAt(fullAmount)
        val fullAmountExchangeData = funded.verifiedState?.exchangeDataFor(
            amount = funded.localFiat,
            mint = fundingSource.address,
        )
        return doCrossCurrencySwap(
            owner = owner,
            amount = funded,
            feeAmount = feeAmount,
            from = fundingSource,
            to = newToken,
            fullAmountExchangeData = fullAmountExchangeData,
            swapId = swapId,
            source = source,
            fund = fund,
        )
    }

    private suspend fun doCrossCurrencySwap(
        owner: AccountCluster,
        amount: VerifiedFiat,
        feeAmount: LocalFiat?,
        from: Token,
        to: Token,
        fullAmountExchangeData: ExchangeData.Verified?,
        swapId: SwapId?,
        source: SwapFundingSource,
        fund: (suspend (StatefulSwapRequest) -> Result<Unit>)?,
    ): Result<SwapId> {
        trace("Starting cross-currency swap of ${from.symbol} -> ${to.symbol}")

        // A freshly-launched stub destination is created by the swap itself, so no destination
        // account needs provisioning; existing destinations need a VM account to receive the buy.
        val initializesDestination = to.launchpadMetadata == null && to.address != Mint.usdf
        val tokenizedOwner = owner.withTimelockForToken(to)
        val accountResult = when {
            initializesDestination -> Result.success(Unit)
            accountController.hasAccountFor(to.address) -> Result.success(Unit)
            else -> accountController.createUserAccount(
                ownerForMint = tokenizedOwner,
                mint = to.address,
            )
        }

        val verifiedState = amount.verifiedState
            ?: return Result.failure(SwapError.Other(IllegalStateException("No verified state found")))

        return accountResult.fold(
            onSuccess = {
                repository.crossCurrencySwap(
                    scope = scope,
                    owner = owner,
                    amount = amount.localFiat,
                    feeAmount = feeAmount,
                    from = from,
                    to = to,
                    verifiedState = verifiedState,
                    fullAmountExchangeData = fullAmountExchangeData,
                    swapId = swapId,
                    source = source,
                    fund = fund,
                ).onSuccess { refreshAccountState() }
            },
            onFailure = { error ->
                trace(
                    tag = "TransactionController",
                    message = error.message.orEmpty(),
                    type = TraceType.Error,
                    error = error
                )
                Result.failure(error)
            }
        )
    }

    override suspend fun pollSwapForState(
        swapId: SwapId,
        owner: AccountCluster,
        targetState: SwapState,
        maxAttempts: Int,
        interval: Duration,
    ): Result<SwapMetadata> {
        return swapRepository.pollForState(
            swapId,
            owner.authority.keyPair,
            targetState,
            maxAttempts,
            interval
        )
    }

    internal suspend fun submitIntent(
        scope: CoroutineScope,
        intent: IntentType,
        authority: KeyPair,
        streamTimeout: Duration? = null,
    ): Result<IntentType> = repository.submitIntent(scope, intent, authority, streamTimeout)
        .onSuccess { refreshAccountState() }

    suspend fun getIntentMetadata(
        intentId: PublicKey,
        owner: KeyPair,
    ): Result<TransactionMetadata> = repository.getIntentMetadata(intentId, owner)

    suspend fun <T : TransactionMetadata> pollIntentMetadata(
        type: KClass<T>,
        intentId: PublicKey,
        owner: KeyPair,
        maxAttempts: Int = 10,
        debugLogs: Boolean = false,
    ): Result<T> {
        val attemptCount = AtomicInteger()

        if (debugLogs) {
            trace(
                tag = "CodeScan",
                message = "pollIntentMetadata: start",
                type = TraceType.Process
            )
        }

        return flowInterval({ 50L * (attemptCount.get() / 10) })
            .takeWhile { attemptCount.get() < maxAttempts }
            .map { attemptCount.incrementAndGet() }
            .onEach {
                if (debugLogs) {
                    trace(
                        tag = "CodeScan",
                        message = "pollIntentMetadata: [$it] fetch data",
                        type = TraceType.Process
                    )
                }
            }
            .map { repository.getIntentMetadata(intentId, owner) }
            .onEach {
                if (debugLogs) {
                    trace(
                        tag = "CodeScan",
                        message = "pollIntentMetadata: [$it] received metadata",
                        type = TraceType.Process
                    )
                }
            }
            .mapNotNull { result ->
                result.fold(
                    onSuccess = { metadata ->
                        if (debugLogs) {
                            trace(
                                tag = "CodeScan",
                                message = "pollIntentMetadata: took ${attemptCount.get()} attempts",
                                type = TraceType.Process
                            )
                        }
                        type.safeCast(metadata)
                            ?: throw GetIntentMetadataError.UnexpectedType(
                                expected = type,
                                actual = metadata::class,
                            )
                    },
                    onFailure = { error ->
                        if (error is GetIntentMetadataError.Denied) throw error
                        null
                    }
                )
            }
            .map { Result.success(it) }
            .catch { emit(Result.failure(it)) }
            .firstOrNull()
            ?: Result.failure(GetIntentMetadataError.Timeout())
    }

    override suspend fun swapUsdc(
        owner: AccountCluster,
        amount: Long,
    ): Result<Unit> {
        if (amount <= 0L) return Result.success(Unit)
        return repository.sweepUsdc(scope, owner, amount)
    }

    override suspend fun checkWithdrawalAvailability(
        address: String,
        mint: Mint,
    ): Result<WithdrawalAvailability> {
        val result: Result<PublicKey> = runCatching {
            val decoded = Base58.decode(address)
            val isValid = decoded.size == 32
            if (isValid) PublicKey(decoded.toList()) else throw IllegalArgumentException("Invalid address")
        }

        result.exceptionOrNull()?.let {
            return Result.failure(it)
        }

        return repository.withdrawalAvailability(
            destination = result.getOrNull()!!,
            mint = mint,
        )
    }
}