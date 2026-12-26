package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.account.v1.FlipcashAccountService
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.opencode.gen.account.v1.OcpAccountService
import com.codeinc.opencode.gen.account.v1.OcpAccountService.GetTokenAccountInfosRequest as AccountsRequest
import com.codeinc.opencode.gen.common.v1.Model.Signature
import com.codeinc.opencode.gen.common.v1.Model.SolanaAccountId
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.StatefulSwapRequest as SwapMessage
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentRequest
import com.flipcash.app.e2e.withdraw.NOT_WIRE_METHODS
import com.flipcash.app.e2e.withdraw.STATEFUL_SWAP
import com.flipcash.app.e2e.withdraw.Step
import com.flipcash.app.e2e.withdraw.WithdrawLedger
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.internal.network.api.intents.IntentFundSwap
import com.getcode.opencode.internal.network.api.intents.IntentStatefulSwap
import com.getcode.opencode.internal.network.extensions.initiate
import com.getcode.opencode.internal.network.extensions.newInstance
import com.getcode.opencode.internal.network.extensions.requestToSubmitActions
import com.getcode.opencode.internal.network.extensions.requestToSubmitSignatures
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.StatefulSwapRequest
import com.getcode.opencode.model.transactions.StatefulSwapResponseServerParameters
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapProgram
import com.getcode.opencode.model.transactions.SwapRoute
import com.getcode.opencode.model.transactions.VerifiedSwapMetadata
import com.getcode.opencode.solana.intents.ServerParameter
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString
import com.google.protobuf.GeneratedMessageLite
import com.google.protobuf.MessageLite
import io.grpc.Status
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val TX = "ocp.transaction.v1.Transaction"
internal const val USER_FLAGS = "flipcash.account.v1.Account/GetUserFlags"
internal const val CAN_WITHDRAW = "$TX/CanWithdrawToAccount"
internal const val TOKEN_ACCOUNTS = "ocp.account.v1.Account/GetTokenAccountInfos"
internal const val GET_MINTS = "ocp.currency.v1.Currency/GetMints"

internal class Replies : StreamObserver<ByteArray> {
    val messages = CopyOnWriteArrayList<ByteArray>()

    @Volatile
    var status: Status.Code? = null

    override fun onNext(value: ByteArray) {
        messages += value
    }

    override fun onError(t: Throwable) {
        status = Status.fromThrowable(t).code
    }

    override fun onCompleted() {
        status = Status.Code.OK
    }
}

/**
 * A server call the client can cancel, counting the messages written to it. [cancelled] is a call
 * that ended before the server saw it, and [cancelOnWrite] one that ends during its first message.
 */
internal class CancelledCall(
    private var cancelled: Boolean = false,
    private val cancelOnWrite: Boolean = false,
) : ServerCallStreamObserver<ByteArray>() {
    var written = 0
        private set
    private var onCancel: Runnable? = null

    /** As grpc does on a client cancel: mark the call cancelled, then run the cancel handler. */
    fun cancel() {
        cancelled = true
        onCancel?.run()
    }

    override fun onNext(value: ByteArray) {
        written += 1
        if (cancelOnWrite && !cancelled) cancel()
    }

    override fun onError(t: Throwable) = Unit
    override fun onCompleted() = Unit
    override fun isCancelled() = cancelled
    override fun setOnCancelHandler(onCancelHandler: Runnable) {
        onCancel = onCancelHandler
    }

    override fun isReady() = true
    override fun setOnReadyHandler(onReadyHandler: Runnable) = Unit
    override fun disableAutoInboundFlowControl() = Unit
    override fun request(count: Int) = Unit
    override fun setMessageCompression(enable: Boolean) = Unit
    override fun setCompression(compression: String) = Unit
}

/**
 * One process of a withdrawal scenario and the client calling it. The money requests come from the
 * intent classes the app ships, so the server is tested against what the app signs.
 */
@OptIn(InternalOpenCodeApi::class)
internal class WithdrawRun(
    val id: String,
    log: File,
    ticket: RestartTicket? = null,
    val signer: Ed25519.KeyPair = Ed25519.createKeyPair(),
    /** An hour, so only a test that asks for repeated pings sees more than the opening one. */
    pingMillis: Long = 3_600_000,
) {
    init {
        // The app loads the curve tables when it starts. Sales are priced on them.
        CurveTestInitializer.initialize()
    }

    val armed = ScriptedArming({ File("src/main/assets", it).readText() }, log).arm(id, ticket)
    val responder = armed.resolve(setOf(WithdrawFeature(id)))
    val violations = CopyOnWriteArrayList<String>()
    val server = ScriptedServer(armed, pingMillis = pingMillis) { violations += it }
    val ledger: WithdrawLedger = responder.withState { withdrawal!! }
    val steps get() = ledger.steps
    val owner: ByteString = ByteString.copyFrom(signer.publicKeyBytes)
    val lines get() = armed.log.lines()

    /** The held price stream, open from the start as the app's is. */
    val prices = Replies().also { server.handle(LIVE_MINT_DATA, it) }

    fun count(method: String) = lines.count { it.substringBefore(' ') == method }

    fun call(method: String, request: MessageLite): ByteArray {
        val out = attempt(method, request)
        assertEquals(Status.Code.OK, out.status, method)
        return out.messages.single()
    }

    fun attempt(method: String, request: MessageLite) =
        Replies().also { server.handle(method, it).onNext(request.toByteArray()) }

    // Reads

    fun login() = call("flipcash.account.v1.Account/Login", loginRequest())

    fun loginRequest(): FlipcashAccountService.LoginRequest = FlipcashAccountService.LoginRequest.newBuilder()
        .setAuth(
            Common.Auth.newBuilder().setKeyPair(
                Common.Auth.KeyPair.newBuilder().setPubKey(Common.PublicKey.newBuilder().setValue(owner)),
            ),
        )
        .build()

    fun userFlags(): FlipcashAccountService.GetUserFlagsResponse = FlipcashAccountService.GetUserFlagsResponse.parseFrom(
        call(USER_FLAGS, FlipcashAccountService.GetUserFlagsRequest.getDefaultInstance()),
    )

    fun mints(): Map<String, Currency.Mint> = Currency.GetMintsResponse.parseFrom(
        call(GET_MINTS, Currency.GetMintsRequest.getDefaultInstance()),
    ).metadataByAddressMap

    /** The balance the app reads for each mint. */
    fun balances(): Map<ByteString, Long> =
        accounts().tokenAccountInfosMap.values.associate { it.mint.value to it.balance }

    fun accounts(filter: AccountsRequest.Builder.() -> Unit = {}): OcpAccountService.GetTokenAccountInfosResponse =
        OcpAccountService.GetTokenAccountInfosResponse.parseFrom(call(TOKEN_ACCOUNTS, accountsRequest(filter = filter)))

    /** The request `AccountApi` sends: both owners sign it before either signature is set. */
    fun accountsRequest(
        by: Ed25519.KeyPair = signer,
        requestedBy: Ed25519.KeyPair = signer,
        filter: AccountsRequest.Builder.() -> Unit = {},
    ): AccountsRequest {
        val unsigned = AccountsRequest.newBuilder()
            .setOwner(accountId(ByteString.copyFrom(by.publicKeyBytes)))
            .setRequestingOwner(accountId(ByteString.copyFrom(requestedBy.publicKeyBytes)))
            .apply(filter)
            .build()
        return unsigned.edit {
            signature = sign(unsigned, by)
            requestingOwnerSignature = sign(unsigned, requestedBy)
        }
    }

    /** Asks as Withdraw v2 does: both apps name the mint they pay out, which is USDF. */
    fun canWithdrawTo(account: ByteString): Transaction.CanWithdrawToAccountResponse =
        Transaction.CanWithdrawToAccountResponse.parseFrom(
            call(CAN_WITHDRAW, canWithdrawRequest(account).setMint(accountId(Mint.usdf.key())).build()),
        )

    fun canWithdrawRequest(account: ByteString): Transaction.CanWithdrawToAccountRequest.Builder =
        Transaction.CanWithdrawToAccountRequest.newBuilder().setAccount(accountId(account))

    fun getSwap(id: ByteString): Transaction.GetSwapResponse {
        val unsigned = Transaction.GetSwapRequest.newBuilder()
            .setId(com.codeinc.opencode.gen.common.v1.Model.SwapId.newBuilder().setValue(id))
            .setOwner(accountId(owner))
        return Transaction.GetSwapResponse.parseFrom(
            call("$TX/GetSwap", unsigned.setSignature(sign(unsigned.build())).build()),
        )
    }

    fun pendingSwaps(): Transaction.GetPendingSwapsResponse {
        val unsigned = Transaction.GetPendingSwapsRequest.newBuilder().setOwner(accountId(owner))
        return Transaction.GetPendingSwapsResponse.parseFrom(
            call("$TX/GetPendingSwaps", unsigned.setSignature(sign(unsigned.build())).build()),
        )
    }

    /** Makes every read the scenario scripts, so its log covers the methods a full run must call. */
    fun readEverything() {
        server.handle("flipcash.event.v1.EventStreaming/StreamEvents", Replies())
        userFlags()
        mints()
        balances()
        pendingSwaps()
        canWithdrawTo(destination())
        val made = lines.map { it.substringBefore(' ') }.toSet()
        val skipped = NOT_WIRE_METHODS + SUBMIT_INTENT + "$TX/GetSwap" + "flipcash.account.v1.Account/Login"
        (armed.scenario.calls.keys - made - skipped).forEach {
            call(it, Transaction.GetSwapRequest.getDefaultInstance())
        }
    }

    // Prices

    fun rate(currency: String = ledger.seed.currency): Currency.VerifiedCoreMintFiatExchangeRate = prices.messages
        .map { Currency.StreamLiveMintDataResponse.parseFrom(it).data }
        .last { it.hasCoreMintFiatExchangeRates() }
        .coreMintFiatExchangeRates.exchangeRatesList
        .single { it.exchangeRate.currencyCode.equals(currency, ignoreCase = true) }

    fun reserve(mint: Mint): Currency.VerifiedLaunchpadCurrencyReserveState = prices.messages
        .map { Currency.StreamLiveMintDataResponse.parseFrom(it).data }
        .last { it.hasLaunchpadCurrencyReserveStates() }
        .launchpadCurrencyReserveStates.reserveStatesList
        .single { it.reserveState.mint.value == mint.key() }

    // Money

    /** What the app builds for [step]: the same request `TransactionService` sells or withdraws with. */
    fun swap(step: Step): IntentStatefulSwap {
        val rate = rate()
        val fx = Rate(rate.exchangeRate.exchangeRate, CurrencyCode.tryValueOf(ledger.seed.currency)!!)
        val source = SwapFundingSource.SubmitIntent()
        val swapId = SwapId.generate()
        val cluster = AccountCluster.newInstance(DerivedKey(DerivePath.primary, signer), step.token)
        val request = if (step.isSale) {
            // A sale is priced on the curve before the pool fee, as `TransactionService` prices it.
            val reserve = reserve(step.token.address)
            val value = LocalFiat.fromUsd(
                Fiat.tokenBalance(step.swapQuarks, step.token, reserve.reserveState.supplyFromBonding), fx,
            )
            StatefulSwapRequest(
                owner = cluster,
                swapAuthority = Ed25519.createKeyPair(),
                program = SwapProgram.Reserve(step.token.address, Mint.usdf, source),
                route = SwapRoute.Sell(step.token),
                swapAmount = value.copy(underlyingTokenAmount = Fiat(quarks = step.swapQuarks), mint = step.token.address),
                feeAmount = null,
                swapId = swapId,
                verifiedState = VerifiedState(rate, reserve),
            )
        } else {
            StatefulSwapRequest(
                owner = cluster,
                swapAuthority = Ed25519.createKeyPair(),
                program = SwapProgram.Stablecoin(Mint.usdf, Mint.usdc, PublicKey(ledger.seed.destination.address), source),
                route = SwapRoute.WithdrawUsdc,
                swapAmount = LocalFiat.fromUsd(Fiat(quarks = step.swapQuarks), fx),
                feeAmount = LocalFiat.fromUsd(Fiat(quarks = step.feeQuarks), fx),
                swapId = swapId,
                verifiedState = VerifiedState(rate, null),
            )
        }
        val route = request.route
        val metadata = if (step.isSale) {
            VerifiedSwapMetadata.Reserve(
                id = swapId,
                fromMint = route.sourceMint.address,
                toMint = route.destinationMint.address,
                swapAmount = request.swapAmount.underlyingTokenAmount,
                feeAmount = null,
                fundingSource = source,
            )
        } else {
            VerifiedSwapMetadata.StableCoin(
                id = swapId,
                fromMint = route.sourceMint.address,
                toMint = route.destinationMint.address,
                swapAmount = request.swapAmount.underlyingTokenAmount,
                feeAmount = request.feeAmount!!.underlyingTokenAmount,
                fundingSource = source,
                destinationOwner = PublicKey(ledger.seed.destination.address),
            )
        }
        return IntentStatefulSwap(request, metadata)
    }

    fun funding(swap: IntentStatefulSwap): IntentFundSwap = IntentFundSwap.create(
        intentId = PublicKey(swap.request.fundingIntentId),
        sourceCluster = swap.request.owner,
        amount = swap.request.totalTransferAmount,
        fromMint = swap.request.route.sourceMint,
        verifiedState = swap.request.verifiedState,
    )

    /** Opens [swap] over the wire. [edit] changes the signatures message before it is sent. */
    fun sendSwap(swap: IntentStatefulSwap, edit: (SwapMessage) -> SwapMessage = { it }): Replies {
        val out = Replies()
        val stream = server.handle(STATEFUL_SWAP, out)
        stream.onNext(swap.initiate().toByteArray())
        if (out.status != null) return out
        swap.parameters = parameters(out.messages.single())
        stream.onNext(edit(swap.requestToSubmitSignatures()).toByteArray())
        return out
    }

    fun sendFunding(intent: IntentFundSwap): Replies {
        val out = Replies()
        val stream = server.handle(SUBMIT_INTENT, out)
        stream.onNext(intent.requestToSubmitActions(signer).toByteArray())
        if (out.status != null) return out
        val parameters = Transaction.SubmitIntentResponse.parseFrom(out.messages.single()).serverParameters
        intent.apply(parameters.serverParametersList.map { ServerParameter.newInstance(it) })
        stream.onNext(intent.requestToSubmitSignatures().toByteArray())
        return out
    }

    /** Runs one money step through both streams and returns its swap id. */
    fun complete(step: Step): ByteString {
        val swap = swap(step)
        assertEquals(Status.Code.OK, sendSwap(swap).status, "swap")
        assertEquals(Status.Code.OK, sendFunding(funding(swap)).status, "funding")
        return swap.swapId()
    }

    /** Why the server refuses this request. The wire and the log show only that it did. */
    fun refusal(ask: WithdrawLedger.(ByteString?) -> Unit): String =
        assertFailsWith<ScriptedRefusal> { responder.withState { withdrawal!!.ask(owner) } }.reason

    /** [swap]'s opening message with [edit] applied and signed again, so only the edit is wrong. */
    fun edited(swap: IntentStatefulSwap, edit: SwapMessage.Initiate.Builder.() -> Unit): ByteArray {
        val initiate = swap.initiate().initiate.toBuilder().apply(edit).clearSignature()
        return SwapMessage.newBuilder().setInitiate(initiate.setSignature(sign(initiate.build()))).build().toByteArray()
    }

    fun edited(intent: IntentFundSwap, edit: SubmitIntentRequest.SubmitActions.Builder.() -> Unit): ByteArray {
        val actions = intent.requestToSubmitActions(signer).submitActions.toBuilder().apply(edit).clearSignature()
        return SubmitIntentRequest.newBuilder().setSubmitActions(actions.setSignature(sign(actions.build())))
            .build().toByteArray()
    }

    fun destination(): ByteString = PublicKey(ledger.seed.destination.address).key()

    fun close() = server.shutdown()

    fun sign(message: MessageLite, by: Ed25519.KeyPair = signer): Signature = Signature.newBuilder()
        .setValue(ByteString.copyFrom(Ed25519.sign(message.toByteArray(), by)))
        .build()

    /** The client model of the parameters the server sent. The app's own mapping is internal to its module. */
    private fun parameters(message: ByteArray): StatefulSwapResponseServerParameters {
        val sent = Transaction.StatefulSwapResponse.parseFrom(message).serverParameters
        if (sent.hasReserveExistingCurrency()) {
            val it = sent.reserveExistingCurrency
            return StatefulSwapResponseServerParameters.ExistingCurrency(
                payer = it.payer.value.publicKey(),
                nonce = it.nonce.value.publicKey(),
                blockhash = it.blockhash.value.publicKey(),
                alts = emptyList(),
                computeUnitLimit = it.computeUnitLimit,
                computeUnitPrice = it.computeUnitPrice,
                memoValue = it.memoValue,
                memoryAccount = it.memoryAccount.value.publicKey(),
                memoryIndex = it.memoryIndex,
            )
        }
        val it = sent.stablecoin
        return StatefulSwapResponseServerParameters.Stablecoin(
            payer = it.payer.value.publicKey(),
            nonce = it.nonce.value.publicKey(),
            blockhash = it.blockhash.value.publicKey(),
            alts = emptyList(),
            computeUnitLimit = it.computeUnitLimit,
            computeUnitPrice = it.computeUnitPrice,
            memoValue = it.memoValue,
            feeDestination = it.feeDestination.value.publicKey(),
            poolFeeRecipient = it.poolFeeRecipient.value.publicKey(),
        )
    }
}

/** A copy of this message with [change] made. The generated classes have no nested builders. */
internal fun <M : GeneratedMessageLite<M, B>, B : GeneratedMessageLite.Builder<M, B>> M.edit(change: B.() -> Unit): M =
    toBuilder().apply(change).build()

internal fun PublicKey.key(): ByteString = ByteString.copyFrom(bytes.toByteArray())

internal fun accountId(key: ByteString): SolanaAccountId = SolanaAccountId.newBuilder().setValue(key).build()

@OptIn(InternalOpenCodeApi::class)
internal fun IntentStatefulSwap.swapId(): ByteString = initiate().initiate.let {
    if (it.hasReserve()) it.reserve.id.value else it.stablecoin.id.value
}

private fun ByteString.publicKey() = PublicKey(toByteArray().toList())
