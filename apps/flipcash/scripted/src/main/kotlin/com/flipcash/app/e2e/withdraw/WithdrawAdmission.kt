package com.flipcash.app.e2e.withdraw

import com.codeinc.opencode.gen.common.v1.Model as OcpCommon
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapRequest
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapRequest.Initiate
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapResponse
import com.flipcash.app.e2e.ScriptedRefusal
import com.flipcash.app.e2e.payment.PendingPayment
import com.flipcash.app.e2e.payment.serverParameters
import com.flipcash.app.e2e.payment.verifySignatures
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.extensions.toHash
import com.getcode.opencode.internal.solana.extensions.timelockSwapAccounts
import com.getcode.opencode.internal.solana.programs.CoinbaseStableSwapperProgram
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.transactions.StatefulSwapResponseServerParameters
import com.getcode.opencode.model.transactions.SwapRoute
import com.getcode.opencode.solana.SolanaTransaction
import com.getcode.opencode.solana.TransactionBuilder
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.google.protobuf.ByteString
import java.security.SecureRandom
import kotlin.math.abs

private const val COMPUTE_UNIT_LIMIT = 200_000
private const val COMPUTE_UNIT_PRICE = 1_000L
private const val MEMO = "scripted"

/** The app truncates the swap and the fee to millionths before adding them, so the sum can be two millionths short. */
private const val NATIVE_TOLERANCE = 0.0000025

/** The rest of an admitted money stream: what to answer, what to check, and what then changes. */
internal class MoneyExchange(
    val parameters: ByteArray,
    val success: ByteArray,
    val verify: (ByteArray) -> Unit,
    val commit: () -> Unit,
    /** True when [commit] changes a currency's supply, which every open price stream then hears. */
    val changesSupply: Boolean = false,
)

private fun refuseUnless(condition: Boolean, reason: String) {
    if (!condition) throw ScriptedRefusal(reason)
}

private fun ByteString.key() = PublicKey(toByteArray().toList())

private val random = SecureRandom()

private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

private fun newKey() = PublicKey(randomBytes(32).toList())

private fun verifies(signature: ByteString, message: ByteArray, signer: ByteString) =
    signature.size() == 64 && signer.size() == 32 &&
        Ed25519.verify(signature.toByteArray(), message, signer.toByteArray())

/** The log name for a `StatefulSwap` stream: only a sale goes through a currency's reserve. */
internal fun swapAlias(request: ByteArray): String = runCatching {
    if (StatefulSwapRequest.parseFrom(request).initiate.hasReserve()) SALE_SWAP else SEND_SWAP
}.getOrDefault(SEND_SWAP)

/** The log name for a funding `SubmitIntent`: only the send pays out of USDF. */
internal fun fundingAlias(request: ByteArray): String = runCatching {
    val mint = Transaction.SubmitIntentRequest.parseFrom(request).submitActions.metadata.sendPublicPayment.mint.value
    if (mint == Mint.usdf.value()) SEND_FUNDING else SALE_FUNDING
}.getOrDefault(SEND_FUNDING)

/** Checks the `Initiate` that opens a swap against the one money step the scenario allows next. */
internal fun WithdrawLedger.openSwap(request: ByteArray, loginOwner: ByteString?): MoneyExchange {
    refuseIfReadOnly()
    val parsed = StatefulSwapRequest.parseFrom(request)
    refuseUnless(parsed.requestCase == StatefulSwapRequest.RequestCase.INITIATE, "swap opens without Initiate")
    val initiate = parsed.initiate
    val owner = loginOwner ?: throw ScriptedRefusal("no login owner")
    refuseUnless(initiate.owner.value == owner, "swap owner is not the login owner")
    refuseUnless(
        verifies(initiate.signature.value, initiate.toBuilder().clearSignature().build().toByteArray(), owner),
        "Initiate signature does not verify",
    )
    val swapAuthority = initiate.swapAuthority.value
    refuseUnless(swapAuthority.size() == 32 && swapAuthority != owner, "swap authority is not its own key")
    refuseUnless(initiate.transactionVersion == 0, "unexpected transaction version")

    val (index, step) = nextStep()
    val terms = if (step.isSale) saleTerms(initiate, step) else sendTerms(initiate, step)
    val metadata = terms.metadata.toByteString()
    refuseUnless(verifies(initiate.proofSignature.value, metadata.toByteArray(), owner), "swap proof signature does not verify")
    refuseUnless(terms.id.size() == 32 && swap(terms.id) == null, "swap id is missing or already used")
    refuseUnless(
        runCatching { PublicKey(terms.fundingId).bytes.size == 32 }.getOrDefault(false) && swapFundedBy(terms.fundingId) == null,
        "funding id is missing or already used",
    )
    refuseUnless(balance(step.token.address) >= step.fundedQuarks, "balance does not cover the swap")

    val swap = RecordedSwap(terms.id, index, metadata, initiate.proofSignature.value, terms.fundingId)
    val built = if (step.isSale) saleTransaction(owner.key(), swapAuthority.key(), step) else sendTransaction(owner.key(), swapAuthority.key(), step)
    return MoneyExchange(
        parameters = built.parameters,
        success = SWAP_SUCCESS,
        verify = { verifySwapSignatures(it, built.transaction, listOf(owner, swapAuthority)) },
        commit = { record(swap) },
    )
}

private class SwapTerms(val id: ByteString, val fundingId: String, val metadata: Transaction.VerifiedSwapMetadata)

private fun saleTerms(initiate: Initiate, step: Step): SwapTerms {
    refuseUnless(initiate.kindCase == Initiate.KindCase.RESERVE, "a sale is due, not a send")
    val reserve = initiate.reserve
    refuseUnless(reserve.fromMint.value == step.token.address.value(), "sale is of the wrong token")
    refuseUnless(reserve.toMint.value == Mint.usdf.value(), "sale does not pay out USDF")
    refuseUnless(reserve.swapAmount == step.swapQuarks, "sale amount is not the scenario's")
    refuseUnless(reserve.feeAmount == 0L, "a sale carries no fee")
    refuseUnless(!reserve.hasFullAmountExchangeData(), "a sale carries no full-amount exchange data")
    refuseUnless(reserve.fundingSource == Transaction.FundingSource.FUNDING_SOURCE_SUBMIT_INTENT, "sale is not funded by SubmitIntent")
    return SwapTerms(
        id = reserve.id.value,
        fundingId = reserve.fundingId,
        metadata = Transaction.VerifiedSwapMetadata.newBuilder()
            .setReserve(Transaction.VerifiedReserveSwapMetadata.newBuilder().setClientParameters(reserve))
            .build(),
    )
}

@OptIn(InternalOpenCodeApi::class)
private fun WithdrawLedger.sendTerms(initiate: Initiate, step: Step): SwapTerms {
    refuseUnless(initiate.kindCase == Initiate.KindCase.STABLECOIN, "the send is due, not a sale")
    val stablecoin = initiate.stablecoin
    refuseUnless(stablecoin.fromMint.value == Mint.usdf.value(), "send does not spend USDF")
    refuseUnless(stablecoin.toMint.value == Mint.usdc.value(), "send does not pay out USDC")
    refuseUnless(stablecoin.destinationOwner.value == PublicKey(seed.destination.address).value(), "send goes to the wrong destination")
    refuseUnless(stablecoin.swapAmount == step.swapQuarks, "send amount is not the scenario's")
    refuseUnless(stablecoin.feeAmount == step.feeQuarks, "send fee is not the scenario's")
    refuseUnless(stablecoin.fundingSource == Transaction.FundingSource.FUNDING_SOURCE_SUBMIT_INTENT, "send is not funded by SubmitIntent")
    refuseUnless(stablecoin.swapVersion == CoinbaseStableSwapperProgram.SERVER_SWAP_VERSION, "unexpected swap version")
    return SwapTerms(
        id = stablecoin.id.value,
        fundingId = stablecoin.fundingId,
        metadata = Transaction.VerifiedSwapMetadata.newBuilder()
            .setStablecoin(Transaction.VerifiedCoinbaseStableSwapperSwapMetadata.newBuilder().setClientParameters(stablecoin))
            .build(),
    )
}

/** The parameters sent to the client, and the transaction the shipping builder makes from them. */
private class BuiltSwap(val parameters: ByteArray, val transaction: SolanaTransaction)

private fun saleTransaction(owner: PublicKey, swapAuthority: PublicKey, step: Step): BuiltSwap {
    val payer = newKey()
    val nonce = newKey()
    val blockhash = newKey()
    val memory = newKey()
    val transaction = TransactionBuilder.swap(
        response = StatefulSwapResponseServerParameters.ExistingCurrency(
            payer = payer,
            nonce = nonce,
            blockhash = blockhash,
            alts = emptyList(),
            computeUnitLimit = COMPUTE_UNIT_LIMIT,
            computeUnitPrice = COMPUTE_UNIT_PRICE,
            memoValue = MEMO,
            memoryAccount = memory,
            memoryIndex = 0,
        ),
        authority = owner,
        swapAuthority = swapAuthority,
        route = SwapRoute.Sell(step.token),
        amount = step.swapQuarks,
        feeAmount = 0,
    )
    val parameters = StatefulSwapResponse.ServerParameters.newBuilder().setReserveExistingCurrency(
        StatefulSwapResponse.ServerParameters.ReserveExistingCurrencyServerParameters.newBuilder()
            .setPayer(payer.accountId())
            .setNonce(nonce.accountId())
            .setBlockhash(OcpCommon.Blockhash.newBuilder().setValue(blockhash.value()))
            .setComputeUnitLimit(COMPUTE_UNIT_LIMIT)
            .setComputeUnitPrice(COMPUTE_UNIT_PRICE)
            .setMemoValue(MEMO)
            .setMemoryAccount(memory.accountId())
            .setMemoryIndex(0),
    )
    return BuiltSwap(StatefulSwapResponse.newBuilder().setServerParameters(parameters).build().toByteArray(), transaction)
}

private fun WithdrawLedger.sendTransaction(owner: PublicKey, swapAuthority: PublicKey, step: Step): BuiltSwap {
    val payer = newKey()
    val nonce = newKey()
    val blockhash = newKey()
    val feeDestination = newKey()
    val poolFeeRecipient = newKey()
    val transaction = TransactionBuilder.stablecoinSwap(
        response = StatefulSwapResponseServerParameters.Stablecoin(
            payer = payer,
            nonce = nonce,
            blockhash = blockhash,
            alts = emptyList(),
            computeUnitLimit = COMPUTE_UNIT_LIMIT,
            computeUnitPrice = COMPUTE_UNIT_PRICE,
            memoValue = MEMO,
            feeDestination = feeDestination,
            poolFeeRecipient = poolFeeRecipient,
        ),
        authority = owner,
        swapAuthority = swapAuthority,
        destinationOwner = PublicKey(seed.destination.address),
        route = SwapRoute.WithdrawUsdc,
        amount = step.swapQuarks,
        feeAmount = step.feeQuarks,
        minOutput = step.swapQuarks,
    )
    val parameters = StatefulSwapResponse.ServerParameters.newBuilder().setStablecoin(
        StatefulSwapResponse.ServerParameters.CoinbaseStableSwapperServerParameter.newBuilder()
            .setPayer(payer.accountId())
            .setNonce(nonce.accountId())
            .setBlockhash(OcpCommon.Blockhash.newBuilder().setValue(blockhash.value()))
            .setComputeUnitLimit(COMPUTE_UNIT_LIMIT)
            .setComputeUnitPrice(COMPUTE_UNIT_PRICE)
            .setMemoValue(MEMO)
            .setFeeDestination(feeDestination.accountId())
            .setPoolFeeRecipient(poolFeeRecipient.accountId()),
    )
    return BuiltSwap(StatefulSwapResponse.newBuilder().setServerParameters(parameters).build().toByteArray(), transaction)
}

/** The app signs the swap twice, as the owner and then as the swap authority. */
private fun verifySwapSignatures(request: ByteArray, transaction: SolanaTransaction, signers: List<ByteString>) {
    val parsed = StatefulSwapRequest.parseFrom(request)
    refuseUnless(parsed.requestCase == StatefulSwapRequest.RequestCase.SUBMIT_SIGNATURES, "expected SubmitSignatures")
    val signatures = parsed.submitSignatures.transactionSignaturesList
    refuseUnless(signatures.size == signers.size, "not exactly ${signers.size} swap signatures")
    val message = transaction.message.encode().toByteArray()
    signatures.zip(signers).forEach { (signature, signer) ->
        refuseUnless(verifies(signature.value, message, signer), "swap signature does not verify")
    }
}

/** Checks the `SubmitActions` that funds a swap this server accepted. */
@OptIn(InternalOpenCodeApi::class)
internal fun WithdrawLedger.openFunding(request: ByteArray, loginOwner: ByteString?): MoneyExchange {
    refuseIfReadOnly()
    val parsed = Transaction.SubmitIntentRequest.parseFrom(request)
    refuseUnless(parsed.requestCase == Transaction.SubmitIntentRequest.RequestCase.SUBMIT_ACTIONS, "funding opens without SubmitActions")
    val actions = parsed.submitActions
    refuseUnless(actions.metadata.typeCase == Transaction.Metadata.TypeCase.SEND_PUBLIC_PAYMENT, "funding is not a public payment")
    val payment = actions.metadata.sendPublicPayment
    refuseUnless(payment.isWithdrawal && !payment.isIndirectSend, "funding is not a withdrawal")
    refuseUnless(!actions.metadata.hasAppMetadata(), "funding carries app metadata")

    val owner = loginOwner ?: throw ScriptedRefusal("no login owner")
    refuseUnless(actions.owner.value == owner, "funding owner is not the login owner")
    refuseUnless(
        verifies(actions.signature.value, actions.toBuilder().clearSignature().build().toByteArray(), owner),
        "SubmitActions signature does not verify",
    )
    val intentId = actions.id.value
    refuseUnless(intentId.size() == 32, "funding has no intent id")
    val swap = swapFundedBy(intentId.key().base58()) ?: throw ScriptedRefusal("funding names no accepted swap")
    refuseUnless(!swap.isFunded, "the swap is already funded")
    val step = steps[swap.step]

    refuseUnless(actions.actionsCount == 1, "not exactly one funding action")
    val action = actions.getActions(0)
    refuseUnless(
        action.id == 0 && action.typeCase == Transaction.Action.TypeCase.NO_PRIVACY_TRANSFER,
        "funding is not action 0 no_privacy_transfer",
    )
    val transfer = action.noPrivacyTransfer
    refuseUnless(transfer.authority.value == owner, "funding authority is not the owner")
    val source = vault(owner, step.token)
    val swapAccounts = step.token.timelockSwapAccounts(owner.key())
    val destination = swapAccounts.ata.publicKey
    refuseUnless(
        payment.source.value == source.value() && transfer.source.value == source.value(),
        "funding source is not the owner's vault",
    )
    refuseUnless(
        payment.destination.value == destination.value() && transfer.destination.value == destination.value(),
        "funding destination is not the swap account",
    )
    refuseUnless(payment.destinationOwner.value == swapAccounts.pda.publicKey.value(), "funding destination owner is not the swap account's")

    val mint = step.token.address
    refuseUnless(payment.mint.value == mint.value() && transfer.mint.value == mint.value(), "funding is in the wrong mint")
    refuseUnless(
        payment.exchangeDataCase == Transaction.SendPublicPaymentMetadata.ExchangeDataCase.CLIENT_EXCHANGE_DATA,
        "funding has no client exchange data",
    )
    val exchange = payment.clientExchangeData
    refuseUnless(exchange.mint.value == mint.value(), "exchange data is for the wrong mint")
    refuseUnless(
        transfer.amount == step.fundedQuarks && exchange.quarks == step.fundedQuarks,
        "funding amount is not the swap plus its fee",
    )
    refuseUnless(balance(mint) >= step.fundedQuarks, "balance does not cover the funding")
    checkTerms(exchange, step)

    val pending = PendingPayment(
        intentId = intentId,
        owner = owner,
        source = source,
        destination = destination,
        quarks = step.fundedQuarks,
        nonce = newKey(),
        blockhash = randomBytes(32).toHash(),
        mint = mint,
    )
    return MoneyExchange(
        parameters = serverParameters(pending),
        success = INTENT_SUCCESS,
        verify = { pending.verifySignatures(it) },
        commit = { fund(swap) },
        changesSupply = step.isSale,
    )
}

/**
 * Checks what a funding says it is worth. The rate must be the scenario's currency at its current
 * value, with a proof this server sent. The send is worth the scenario's amount. A sale is worth
 * its own tokens on the curve, before the pool fee, at the supply the server last published.
 */
private fun WithdrawLedger.checkTerms(exchange: Transaction.VerifiedExchangeData, step: Step) {
    refuseUnless(!awaitsNewRate, "funding is priced before the terms changed")
    val proof = exchange.coreMintFiatExchangeRate
    val rate = currentRate
    refuseUnless(
        proof.exchangeRate.currencyCode.equals(rate.currency.name, ignoreCase = true),
        "funding is not priced in ${rate.currency.name}",
    )
    refuseUnless(isServed(proof), "funding rate is not one this server serves")
    refuseUnless(proof.exchangeRate.exchangeRate == rate.fx, "funding rate is not the current one")

    val worth = if (step.isSale) {
        val mint = step.token.address
        val reserve = exchange.launchpadCurrencyReserveState
        refuseUnless(
            exchange.hasLaunchpadCurrencyReserveState() && isServed(reserve) && reserve.reserveState.mint.value == mint.value(),
            "funding reserve state is not one this server served",
        )
        refuseUnless(reserve.reserveState.supplyFromBonding == supply(mint), "funding reserve state is not the current one")
        Fiat.tokenBalance(step.swapQuarks, step.token, supply(mint)).convertingTo(rate).decimalValue
    } else {
        refuseUnless(!exchange.hasLaunchpadCurrencyReserveState(), "a send of USDF has no reserve state")
        seed.amount.toDouble()
    }
    // Written so that NaN is refused too.
    refuseUnless(abs(exchange.nativeAmount - worth) <= NATIVE_TOLERANCE, "native amount is not what the funding is worth")
}

private val SWAP_SUCCESS: ByteArray = StatefulSwapResponse.newBuilder()
    .setSuccess(StatefulSwapResponse.Success.newBuilder().setCode(StatefulSwapResponse.Success.Code.OK))
    .build().toByteArray()

private val INTENT_SUCCESS: ByteArray = Transaction.SubmitIntentResponse.newBuilder()
    .setSuccess(
        Transaction.SubmitIntentResponse.Success.newBuilder().setCode(Transaction.SubmitIntentResponse.Success.Code.OK),
    )
    .build().toByteArray()
