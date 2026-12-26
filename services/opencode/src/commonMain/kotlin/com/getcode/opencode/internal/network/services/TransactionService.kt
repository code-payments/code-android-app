package com.getcode.opencode.internal.network.services

import com.getcode.opencode.internal.network.extensions.newInstance
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.codeinc.opencode.gen.transaction.v1.feeAmountOrNull
import com.getcode.ed25519kmp.Ed25519
import com.getcode.ed25519kmp.Ed25519.KeyPair
import com.getcode.opencode.internal.domain.mapping.TransactionMetadataMapper
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.internal.network.executors.IntentExecutor
import com.getcode.opencode.internal.network.executors.StatelessSwapExecutor
import com.getcode.opencode.internal.network.executors.SwapExecutor
import com.getcode.opencode.internal.network.extensions.foldWithSuppression
import com.getcode.opencode.internal.network.extensions.toModel
import com.getcode.opencode.internal.network.funding.SwapFunding
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.core.errors.GetIntentMetadataError
import com.getcode.opencode.model.core.errors.GetLimitsError
import com.getcode.opencode.model.core.errors.VoidGiftCardError
import com.getcode.opencode.model.core.errors.WithdrawalAvailabilityError
import com.getcode.opencode.model.financial.Limits
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.minus
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.ExchangeData
import com.getcode.opencode.model.transactions.StatefulSwapRequest
import com.getcode.opencode.model.transactions.StatelessSwapRequest
import com.getcode.opencode.model.transactions.SwapRoute
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapProgram
import com.getcode.opencode.model.transactions.TransactionMetadata
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.opencode.solana.intents.IntentType
import com.getcode.opencode.utils.toValidationOrElse
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import javax.inject.Inject
import kotlin.time.Duration
import kotlin.time.Instant


internal class TransactionService @Inject constructor(
    private val api: TransactionApi,
    private val transactionMetadataMapper: TransactionMetadataMapper,
    private val swapFunding: SwapFunding,
) {
    suspend fun submitIntent(
        scope: CoroutineScope,
        intent: IntentType,
        owner: KeyPair,
        streamTimeout: Duration? = null,
    ): Result<IntentType> {
        val executor = IntentExecutor(api)
        return executor.execute(scope, intent, owner, streamTimeout)
    }

    suspend fun getIntentMetadata(
        intentId: PublicKey,
        owner: KeyPair
    ): Result<TransactionMetadata> {
        return runCatching {
            api.getIntentMetadata(intentId, owner)
        }.foldWithSuppression(
            onSuccess = { response ->
                when (response.result) {
                    OcpTransactionService.GetIntentMetadataResponse.Result.OK -> {
                        Result.success(transactionMetadataMapper.map(response.metadata))
                    }

                    OcpTransactionService.GetIntentMetadataResponse.Result.NOT_FOUND -> Result.failure(
                        GetIntentMetadataError.NotFound()
                    )

                    OcpTransactionService.GetIntentMetadataResponse.Result.UNRECOGNIZED -> Result.failure(
                        GetIntentMetadataError.Unrecognized()
                    )

                    OcpTransactionService.GetIntentMetadataResponse.Result.DENIED -> Result.failure(
                        GetIntentMetadataError.Denied()
                    )

                    else -> Result.failure(GetIntentMetadataError.Other())
                }
            },
            onFailure = { error ->
                Result.failure(error.toValidationOrElse { GetIntentMetadataError.Other(cause = it) })
            }
        )
    }

    suspend fun getLimits(
        owner: KeyPair,
        consumedSince: Instant,
    ): Result<Limits> {
        return runCatching {
            api.getLimits(owner, consumedSince.toEpochMilliseconds())
        }.foldWithSuppression(
            onSuccess = { response ->
                when (response.result) {
                    OcpTransactionService.GetLimitsResponse.Result.OK -> {
                        val limits = Limits.newInstance(
                            sinceDate = consumedSince.toEpochMilliseconds(),
                            fetchDate = System.currentTimeMillis(),
                            sendLimits = response.sendLimitsByCurrencyMap,
                            usdTransactedSinceConsumption = response.usdTransacted
                        )
                        Result.success(limits)
                    }

                    OcpTransactionService.GetLimitsResponse.Result.UNRECOGNIZED -> Result.failure(
                        GetLimitsError.Unrecognized()
                    )

                    else -> Result.failure(GetLimitsError.Other())
                }
            },
            onFailure = { error ->
                Result.failure(error.toValidationOrElse { GetLimitsError.Other(cause = it) })
            }
        )
    }

    suspend fun withdrawalAvailability(
        destination: PublicKey,
        mint: Mint,
    ): Result<WithdrawalAvailability> {
        return runCatching {
            api.canWithdrawToAccount(destination, mint)
        }.foldWithSuppression(
            onSuccess = { response ->
                val availability = WithdrawalAvailability.newInstance(
                    destination = destination,
                    isValid = response.isValidPaymentDestination,
                    kind = WithdrawalAvailability.Kind.tryValueOf(response.accountType.name)
                        ?: WithdrawalAvailability.Kind.Unknown,
                    requiresInitialization = response.requiresInitialization,
                    feeAmount = response.feeAmountOrNull?.toModel(),
                    mint = mint,
                )

                Result.success(availability)
            },
            onFailure = { error ->
                Result.failure(error.toValidationOrElse { WithdrawalAvailabilityError.Other(cause = it) })
            }
        )
    }

    suspend fun voidGiftCard(
        owner: KeyPair,
        giftCardVault: PublicKey,
    ): Result<Unit> {
        return runCatching {
            api.voidGiftCard(owner, giftCardVault)
        }.foldWithSuppression(
            onSuccess = { response ->
                when (response.result) {
                    OcpTransactionService.VoidGiftCardResponse.Result.OK -> Result.success(Unit)
                    OcpTransactionService.VoidGiftCardResponse.Result.DENIED -> Result.failure(VoidGiftCardError.Denied())
                    OcpTransactionService.VoidGiftCardResponse.Result.CLAIMED_BY_OTHER_USER -> Result.failure(VoidGiftCardError.AlreadyClaimed())
                    OcpTransactionService.VoidGiftCardResponse.Result.NOT_FOUND -> Result.failure(VoidGiftCardError.NotFound())
                    OcpTransactionService.VoidGiftCardResponse.Result.UNRECOGNIZED -> Result.failure(VoidGiftCardError.Unrecognized())
                    else -> Result.failure(VoidGiftCardError.Other())
                }
            },
            onFailure = { error ->
                Result.failure(error.toValidationOrElse { VoidGiftCardError.Other(cause = it) })
            }
        )
    }

    suspend fun buy(
        scope: CoroutineScope,
        swapId: SwapId?,
        amount: LocalFiat,
        feeAmount: LocalFiat?,
        of: Token,
        owner: AccountCluster,
        verifiedState: VerifiedState,
        source: SwapFundingSource = SwapFundingSource.SubmitIntent(),
        fund: (suspend (StatefulSwapRequest) -> Result<Unit>)?,
    ): Result<SwapId> {
        val request = buySwapRequest(owner, of, amount, feeAmount, swapId, verifiedState, source)

        val fundedWith = fund ?: { swapFunding.fund(scope, owner, it).map { Unit } }
        return statefulSwap(scope, request, owner, fundedWith)
    }

    suspend fun sell(
        scope: CoroutineScope,
        amount: LocalFiat,
        of: Token,
        owner: AccountCluster,
        swapId: SwapId? = null,
        source: SwapFundingSource = SwapFundingSource.SubmitIntent(),
        verifiedState: VerifiedState,
        mayFund: () -> Boolean = { true },
    ): Result<SwapId> {
        val tokenCluster = owner.withTimelockForToken(of)

        val request = StatefulSwapRequest(
            owner = tokenCluster,
            swapId = swapId ?: SwapId.generate(),
            swapAuthority = Ed25519.createKeyPair(),
            program = SwapProgram.Reserve(
                fromMint = of.address,
                toMint = Mint.usdf,
                fundingSource = source,
            ),
            route = SwapRoute.Sell(of),
            swapAmount = amount,
            feeAmount = null,
            verifiedState = verifiedState,
        )

        return statefulSwap(scope, request, tokenCluster) {
            swapFunding.fund(scope, tokenCluster, it, mayFund).map { Unit }
        }
    }

    /**
     * Swaps one launchpad currency directly for another (neither side the core mint).
     *
     * When [to] is an existing currency the server returns RESERVE_EXISTING_CURRENCY parameters and
     * the swap runs through a one-time [swapAuthority]. When [to] is a freshly-launched stub
     * (launchpadMetadata == null && address != USDF), the server creates the currency during the
     * swap and returns RESERVE_NEW_CURRENCY parameters funded by a server-controlled treasury; that
     * path requires owner == swapAuthority and a [fullAmountExchangeData] valuation over the full
     * swap + fee amount, keyed to [from] and denominated in USD.
     */
    suspend fun crossCurrencySwap(
        scope: CoroutineScope,
        amount: LocalFiat,
        feeAmount: LocalFiat?,
        from: Token,
        to: Token,
        owner: AccountCluster,
        verifiedState: VerifiedState,
        fullAmountExchangeData: ExchangeData.Verified? = null,
        swapId: SwapId? = null,
        source: SwapFundingSource = SwapFundingSource.SubmitIntent(),
        fund: (suspend (StatefulSwapRequest) -> Result<Unit>)? = null,
    ): Result<SwapId> {
        val initializesDestination = to.launchpadMetadata == null && to.address != Mint.usdf
        // New currency requires owner == swapAuthority; existing swaps use a one-time authority.
        val swapAuthority =
            if (initializesDestination) owner.authority.keyPair else Ed25519.createKeyPair()

        val netAmount = amount - (feeAmount ?: LocalFiat.Zero)
        val tokenCluster = owner.withTimelockForToken(from)
        val request = StatefulSwapRequest(
            owner = tokenCluster,
            swapAuthority = swapAuthority,
            swapId = swapId ?: SwapId.generate(),
            program = SwapProgram.Reserve(
                fromMint = from.address,
                toMint = to.address,
                fundingSource = source,
            ),
            route = SwapRoute.CrossCurrency(from = from, to = to),
            swapAmount = netAmount,
            feeAmount = feeAmount,
            verifiedState = verifiedState,
            fullAmountExchangeData = fullAmountExchangeData,
        )

        val fundedWith = fund ?: { swapFunding.fund(scope, tokenCluster, it).map { Unit } }
        return statefulSwap(scope, request, tokenCluster, fundedWith)
    }

    /**
     * Funds a swap the server already has in CREATED, under the funding intent id it recorded:
     * moves [amount] (the swap's amount plus fee) of [from] out of [owner]'s [from] vault, the
     * same intent [statefulSwap] submits once the swap starts.
     */
    suspend fun fundSwap(
        scope: CoroutineScope,
        owner: AccountCluster,
        from: Token,
        amount: LocalFiat,
        fundingId: List<Byte>,
        verifiedState: VerifiedState,
        mayFund: () -> Boolean = { true },
    ): Result<Unit> = swapFunding.fund(
        scope = scope,
        owner = owner,
        intentId = PublicKey(fundingId),
        sourceCluster = owner.withTimelockForToken(from),
        amount = amount,
        from = from,
        verifiedState = verifiedState,
        mayFund = mayFund,
    ).map { Unit }

    suspend fun withdrawUsdf(
        scope: CoroutineScope,
        amount: LocalFiat,
        fee: LocalFiat?,
        owner: AccountCluster,
        destinationOwner: PublicKey,
        verifiedState: VerifiedState,
        swapId: SwapId? = null,
        source: SwapFundingSource.SubmitIntent? = null,
        mayFund: () -> Boolean = { true },
    ): Result<SwapId> {

        val netAmount = amount - (fee ?: LocalFiat.Zero)
        val request = StatefulSwapRequest(
            owner = owner,
            swapId = swapId ?: SwapId.generate(),
            swapAuthority = Ed25519.createKeyPair(),
            program = SwapProgram.Stablecoin(
                fromMint = Mint.usdf,
                toMint = Mint.usdc,
                fundingSource = source ?: SwapFundingSource.SubmitIntent(),
                destinationOwner = destinationOwner
            ),
            route = SwapRoute.WithdrawUsdc,
            swapAmount = netAmount,
            feeAmount = fee,
            verifiedState = verifiedState,
        )

        return statefulSwap(scope, request, owner) { swapFunding.fund(scope, owner, it, mayFund).map { Unit } }
    }

    suspend fun sweepUsdc(
        scope: CoroutineScope,
        owner: AccountCluster,
        amount: Long,
    ): Result<Unit> {
        val request = StatelessSwapRequest(
            owner = owner,
            fromMint = Mint.usdc,
            toMint = Mint.usdf,
            amount = amount,
        )

        return statelessSwap(scope, request)
    }

    private suspend fun statelessSwap(
        scope: CoroutineScope,
       request: StatelessSwapRequest,
    ): Result<Unit> {
        val executor = StatelessSwapExecutor(api)

        return executor.execute(scope, request)
            .fold(
                onSuccess = {
                    trace("Sweep submitted")
                    Result.success(Unit)
                },
                onFailure = {
                    Result.failure(it)
                }
            )
    }

    private suspend fun statefulSwap(
        scope: CoroutineScope,
        request: StatefulSwapRequest,
        owner: AccountCluster,
        fund: suspend (StatefulSwapRequest) -> Result<Unit> = { swapFunding.fund(scope, owner, it).map { Unit } },
    ): Result<SwapId> {
        val executor = SwapExecutor(api)
        return executor.execute(scope, request)
            .fold(
                onSuccess = {
                    trace("Swap submitted, Swap ID: ${request.swapId.publicKey.base58()}")
                    fund(request)
                },
                onFailure = {
                    Result.failure(it)
                }
            ).map { request.swapId }
    }
}

/**
 * The swap request for a buy of [of] with USDF, funded from [owner]'s USDF vault.
 *
 * The request carries [owner]'s USDF cluster whichever token's cluster the caller holds, because
 * [SwapFunding] moves the funds out of the request owner's vault. A collection paid in another
 * token hands its pay cluster to every leg, and the server rejects a buy funded from that vault.
 */
internal fun buySwapRequest(
    owner: AccountCluster,
    of: Token,
    amount: LocalFiat,
    feeAmount: LocalFiat?,
    swapId: SwapId?,
    verifiedState: VerifiedState,
    source: SwapFundingSource,
): StatefulSwapRequest {
    // For a freshly-launched stub Token (launchpadMetadata == null && address != USDF), the
    // Solana program requires authority == buyer == swapAuthority for the atomic 11-instruction
    // swap that initializes the currency + pool + VM. The server infers new-vs-existing from
    // owner == swapAuthority in the Initiate request, so we must use the owner's keypair here.
    // Otherwise the server returns RESERVE_EXISTING_CURRENCY params, and the client crashes at
    // ExistingCurrencyBuyInstructions ("Target mint has no launchpad metadata").
    val isFreshlyLaunchedStub =
        of.launchpadMetadata == null && of.address != Mint.usdf
    val swapAuthority =
        if (isFreshlyLaunchedStub) owner.authority.keyPair else Ed25519.createKeyPair()

    val netAmount = amount - (feeAmount ?: LocalFiat.Zero)
    return StatefulSwapRequest(
        owner = owner.withTimelockForToken(Token.usdf),
        swapAuthority = swapAuthority,
        program = SwapProgram.Reserve(
            fromMint = Mint.usdf,
            toMint = of.address,
            fundingSource = source,
        ),
        route = SwapRoute.Buy(of),
        swapAmount = netAmount,
        feeAmount = feeAmount,
        swapId = swapId ?: SwapId.generate(),
        verifiedState = verifiedState,
    )
}
