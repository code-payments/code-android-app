package com.getcode.opencode.internal.network.executors

import com.getcode.opencode.internal.network.extensions.initiate
import com.getcode.opencode.internal.network.extensions.requestToSubmitSignatures

import com.getcode.utils.BuildFlags
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.getcode.opencode.internal.bidi.BidirectionalStreamReference
import com.getcode.opencode.internal.bidi.openBidirectionalStreamForResult
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.internal.network.api.intents.IntentStatefulSwap
import com.getcode.opencode.internal.network.extensions.toCode
import com.getcode.opencode.internal.network.extensions.toProps
import com.getcode.opencode.internal.network.extensions.toSignature
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.SwapError
import com.getcode.opencode.model.transactions.StatefulSwapRequest
import com.getcode.opencode.model.transactions.SwapResult
import com.getcode.opencode.model.transactions.SwapProgram
import com.getcode.opencode.model.transactions.VerifiedSwapMetadata
import com.getcode.opencode.solana.SolanaTransaction
import com.getcode.opencode.solana.fromBytes
import com.getcode.opencode.solana.diff
import com.getcode.solana.keys.base58
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

typealias OcpSwapStreamReference = BidirectionalStreamReference<StatefulSwapRequest, OcpTransactionService.StatefulSwapResponse>


/**
 * [SwapExecutor] is responsible for orchestrating the execution of token swaps through a
 * bidirectional gRPC stream.
 *
 * It manages the lifecycle of the swap process, including:
 * 1. Establishing a stateful connection via [TransactionApi.swap].
 * 2. Handling server-provided parameters and signing required transactions.
 * 3. Managing stream state and cleanup through [OcpSwapStreamReference].
 * 4. Mapping server-side responses and errors into [SwapResult].
 *
 * @property api The [TransactionApi] used to communicate with the swap service.
 */
internal class SwapExecutor(
    private val api: TransactionApi,
) {
    private val streamReferenceMutex = Mutex()

    suspend fun execute(
        scope: CoroutineScope,
        request: StatefulSwapRequest,
    ): SwapResult = suspendCancellableCoroutine { cont ->
        trace(
            tag = "Swap",
            message = "Opening stream"
        )

        val streamReference = OcpSwapStreamReference(scope, "swap")

        streamReference.retain()

        val metadata = when (val program = request.program) {
            is SwapProgram.Reserve -> VerifiedSwapMetadata.Reserve(
                id = request.swapId,
                fromMint = request.route.sourceMint.address,
                toMint = request.route.destinationMint.address,
                swapAmount = request.swapAmount.underlyingTokenAmount,
                feeAmount = request.feeAmount?.underlyingTokenAmount,
                fundingSource = program.fundingSource
            )

            is SwapProgram.Stablecoin -> VerifiedSwapMetadata.StableCoin(
                id = request.swapId,
                fromMint = request.route.sourceMint.address,
                toMint = request.route.destinationMint.address,
                swapAmount = request.swapAmount.underlyingTokenAmount,
                feeAmount = request.feeAmount?.underlyingTokenAmount,
                fundingSource = program.fundingSource,
                destinationOwner = program.destinationOwner
            )
        }

        val intent = IntentStatefulSwap(request = request, metadata = metadata)

        scope.launch {
            try {
                val result = openSwapStream(streamReference, intent)
                cont.resume(result)
            } catch (e: Exception) {
                trace(
                    tag = "Swap",
                    message = "Failed to open swap stream.",
                    error = e
                )

                if (!cont.isCompleted) {
                    cont.resume(Result.failure(SubmitIntentError.Other(cause = e)))
                }
            }
        }

        cont.invokeOnCancellation {
            scope.launch {
                // Clean up streamReference on coroutine cancellation
                runCatching {
                    streamReferenceMutex.withLock {
                        streamReference.destroy()
                    }
                }.onFailure { throwable ->
                    trace(
                        tag = "Swap",
                        message = "Cancellation cleanup failed: ${throwable.message}",
                        type = TraceType.Silent
                    )
                }
            }
        }
    }

    private suspend fun openSwapStream(
        streamRef: OcpSwapStreamReference,
        intent: IntentStatefulSwap,
    ): SwapResult = openBidirectionalStreamForResult(
        streamRef = streamRef,
        apiCall = api::swap,
        initialRequest = { intent.initiate() },
        responseHandler = { response, onResult, requestChannel ->
            when (val result = response.responseCase) {
                OcpTransactionService.StatefulSwapResponse.ResponseCase.SERVER_PARAMETERS -> {
                    handleServerParameters(
                        intent = intent,
                        onResult = onResult,
                        requestChannel = requestChannel,
                        serverParameters = response.serverParameters
                    )
                }

                OcpTransactionService.StatefulSwapResponse.ResponseCase.SUCCESS -> {
                    streamRef.complete()
                    val result = response.success.toCode()
                    if (result == null) {
                        trace(
                            tag = "Swap",
                            message = "Success but failed to parse success code",
                        )
                        onResult(Result.failure(SwapError.Other(cause = IllegalArgumentException("Invalid success state"))))
                    } else {
                        trace(
                            tag = "Swap",
                            message = "Success: ($intent) (${response.success.code})",
                        )
                        onResult(Result.success(result))
                    }
                }

                OcpTransactionService.StatefulSwapResponse.ResponseCase.ERROR -> {
                    // Deliver before logging: this stream has no timeout, so an error that logging
                    // held up or lost would leave the swap waiting.
                    streamRef.complete()
                    onResult(Result.failure(SwapError.typed(response.error)))
                    val errors = handleErrors(intent, response.error.errorDetailsList)
                    trace(
                        tag = "Swap",
                        message = "Error: ($intent) (${response.error.code}) ${errors.joinToString("\n")}",
                        type = TraceType.Error
                    )
                }

                OcpTransactionService.StatefulSwapResponse.ResponseCase.RESPONSE_NOT_SET -> Unit
            }
        }
    )
}

private fun handleServerParameters(
    intent: IntentStatefulSwap,
    serverParameters: OcpTransactionService.StatefulSwapResponse.ServerParameters?,
    requestChannel: (OcpTransactionService.StatefulSwapRequest) -> Unit,
    onResult: (SwapResult) -> Unit,
) {
    try {
        val params = when (serverParameters?.kindCase) {
            null -> null
            OcpTransactionService.StatefulSwapResponse.ServerParameters.KindCase.RESERVE_EXISTING_CURRENCY -> {
                serverParameters.reserveExistingCurrency.toProps()
            }

            OcpTransactionService.StatefulSwapResponse.ServerParameters.KindCase.RESERVE_NEW_CURRENCY -> {
                serverParameters.reserveNewCurrency.toProps()
            }

            OcpTransactionService.StatefulSwapResponse.ServerParameters.KindCase.STABLECOIN -> {
                serverParameters.stablecoin.toProps()
            }

            OcpTransactionService.StatefulSwapResponse.ServerParameters.KindCase.KIND_NOT_SET -> null
        }

        if (params != null) {
            trace(
                tag = "Swap",
                message = "Received ${params.javaClass.simpleName} parameters. Submitting signatures...",
                type = TraceType.Silent
            )

            intent.parameters = params

            requestChannel(intent.requestToSubmitSignatures())
        } else {
            onResult(Result.failure(SwapError.Other(cause = IllegalArgumentException("Invalid server parameters"))))
        }
    } catch (e: Exception) {
        if (BuildFlags.isDebug) {
            e.printStackTrace()
        }
        onResult(Result.failure(SwapError.Other(cause = e)))
    }
}

private fun handleErrors(
    intent: IntentStatefulSwap,
    errorDetails: List<OcpTransactionService.ErrorDetails>
): List<String> {
    val errors = mutableListOf<String>()

    errorDetails.forEach { error ->
        when (error.typeCase) {
            OcpTransactionService.ErrorDetails.TypeCase.REASON_STRING -> {
                errors.add("Reason: ${error.reasonString.reason}")
            }

            OcpTransactionService.ErrorDetails.TypeCase.INVALID_SIGNATURE -> {
                val expected = SolanaTransaction.fromBytes(
                    error.invalidSignature.expectedTransaction.value
                )
                // Nothing here may throw: the caller has its result, but nothing catches a throw, so
                // it would take the app down. The error can arrive before any parameters, and the
                // builder refuses parameters that don't fit the route.
                val comparison = runCatching {
                    val produced = intent.parameters?.let(intent::transaction)
                    if (produced != null) expected?.diff(produced)
                    "Android produced: $produced"
                }.getOrElse { "Comparison failed: ${it::class.simpleName}" }

                errors.addAll(
                    listOf(
                        "Action index: ${error.invalidSignature.actionId}",
                        "Invalid signature: ${
                            error.invalidSignature.providedSignature.toSignature().base58()
                        }",
                        "Transaction bytes: ${error.invalidSignature.expectedTransaction.value}",
                        "Transaction expected: $expected",
                        comparison
                    )
                )
            }

            OcpTransactionService.ErrorDetails.TypeCase.DENIED -> {
                errors.add("Denied: ${error.denied.reason}")
            }

            else -> Unit
        }
    }

    return errors
}