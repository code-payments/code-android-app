package com.getcode.opencode.internal.network.executors

import com.getcode.opencode.internal.network.extensions.requestToSubmitSignatures
import com.getcode.opencode.internal.network.extensions.requestToSubmitActions
import com.getcode.opencode.internal.network.extensions.newInstance
import com.getcode.opencode.internal.network.extensions.toSignature
import com.getcode.utils.BuildFlags
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentRequest
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentResponse
import com.getcode.ed25519kmp.Ed25519.KeyPair
import com.getcode.opencode.internal.bidi.BidirectionalStreamReference
import com.getcode.opencode.internal.bidi.openBidirectionalStreamForResult
import com.getcode.opencode.internal.extensions.toHash
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.solana.intents.IntentType
import com.getcode.opencode.solana.intents.ServerParameter
import com.getcode.solana.keys.base58
import com.getcode.solana.keys.redact
import com.getcode.utils.LiveSecrets
import com.getcode.utils.TraceType
import com.getcode.utils.maskedSuffix
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeoutException
import kotlin.time.Duration
import kotlin.collections.forEach
import kotlin.coroutines.resume

typealias OcpIntentStreamReference = BidirectionalStreamReference<SubmitIntentRequest, SubmitIntentResponse>

class IntentExecutor(
    private val api: TransactionApi,
) {
    private val streamReferenceMutex = Mutex()

    /**
     * Submits [intent] on a stream that fails with a [TimeoutException] cause when the server sends
     * nothing for [streamTimeout], or for the stream's default when it is null.
     *
     * [maySubmit] is asked as the stream opens and again as the signatures, which are what move money, are
     * about to go. Once it says no nothing more is sent, and this fails with [SubmitIntentError.Withheld].
     */
    suspend fun execute(
        scope: CoroutineScope,
        intent: IntentType,
        owner: KeyPair,
        streamTimeout: Duration? = null,
        maySubmit: () -> Boolean = { true },
    ): Result<IntentType> = suspendCancellableCoroutine { cont ->
        trace(
            tag = "SubmitIntent",
            message = "Opening stream."
        )
        val streamReference = OcpIntentStreamReference(
            scope = scope,
            instanceLabel = "submitIntent",
            timeoutMillis = streamTimeout?.inWholeMilliseconds
                ?: BidirectionalStreamReference.DEFAULT_TIMEOUT_MILLIS,
        )

        streamReference.timeoutHandler = {
            trace(
                tag = "SubmitIntent",
                message = "Stream timed out, cleaning up.",
                type = TraceType.Error
            )
            streamReference.cancel()
            if (!cont.isCompleted) {
                cont.resume(Result.failure(SubmitIntentError.Other(
                    cause = TimeoutException("Intent stream timed out")
                )))
            }
        }

        streamReference.retain()

        scope.launch {
            try {
                val result = openIntentStream(streamReference, intent, owner, maySubmit)
                cont.resume(result)
            } catch (e: Exception) {
                trace(
                    tag = "SubmitIntent",
                    message = "Failed to open intent stream.",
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
                        tag = "SubmitIntent",
                        message = "Cancellation cleanup failed: ${throwable.message}",
                        type = TraceType.Silent
                    )
                }
            }
        }
    }

    private suspend fun openIntentStream(
        streamRef: OcpIntentStreamReference,
        intent: IntentType,
        owner: KeyPair,
        maySubmit: () -> Boolean,
    ): Result<IntentType> = openBidirectionalStreamForResult(
        streamRef = streamRef,
        apiCall = { request ->
            val id = intent.id.base58()
            trace(
                tag = "SubmitIntent",
                message = "submitting intent ${if (LiveSecrets.isLive(id)) id.maskedSuffix() else id.redact()}"
            )
            api.submitIntent(request).onStart { if (!maySubmit()) throw SubmitIntentError.Withheld() }
        },
        initialRequest = { intent.requestToSubmitActions(owner) },
        responseHandler = { response, onResult, requestChannel ->
            when (val result = response.responseCase) {
                SubmitIntentResponse.ResponseCase.SERVER_PARAMETERS -> {
                    handleServerParameters(
                        intent = intent,
                        onResult = onResult,
                        requestChannel = { signatures ->
                            if (maySubmit()) {
                                requestChannel(signatures)
                            } else {
                                onResult(Result.failure(SubmitIntentError.Withheld()))
                                streamRef.cancel()
                            }
                        },
                        serverParameters = response.serverParameters.serverParametersList
                    )
                }

                SubmitIntentResponse.ResponseCase.SUCCESS -> {
                    streamRef.complete()
                    onResult(Result.success(intent))
                }

                SubmitIntentResponse.ResponseCase.ERROR -> {
                    // Deliver before logging: a slow log line must not use up the stream's timeout.
                    streamRef.complete()
                    onResult(Result.failure(SubmitIntentError.typed(response.error)))

                    val errors = handleErrors(response.error.errorDetailsList)
                    trace(
                        tag = "SubmitIntent",
                        message = "Error: ($intent) ${errors.joinToString("\n")}",
                        type = TraceType.Error
                    )
                }

                SubmitIntentResponse.ResponseCase.RESPONSE_NOT_SET -> Unit
            }
        }
    )

    private fun handleServerParameters(
        intent: IntentType,
        serverParameters: List<OcpTransactionService.ServerParameter>,
        requestChannel: (SubmitIntentRequest) -> Unit,
        onResult: (Result<IntentType>) -> Unit,
    ) {
        try {
            intent.apply(serverParameters.map { p -> ServerParameter.newInstance(p) })

            trace(
                tag = "SubmitIntent",
                message = "Received ${serverParameters.size} parameters. Submitting signatures...",
                type = TraceType.Silent
            )

            val submitSignatures = intent.requestToSubmitSignatures()
            requestChannel(submitSignatures)
        } catch (e: Exception) {
            if (BuildFlags.isDebug) {
                e.printStackTrace()
            }
            trace(
                tag = "SubmitIntent",
                message = "Received ${serverParameters.size} parameters but failed to apply them: ${e.javaClass.simpleName} ${e.message})",
                type = TraceType.Silent
            )
            onResult(Result.failure(SubmitIntentError.Other(cause = e)))
        }
    }

    private fun handleErrors(
        errorDetails: List<OcpTransactionService.ErrorDetails>
    ): List<String> {
        val errors = mutableListOf<String>()

        errorDetails.forEach { error ->
            when (error.typeCase) {
                OcpTransactionService.ErrorDetails.TypeCase.REASON_STRING -> {
                    errors.add("Reason: ${error.reasonString.reason}")
                }

                OcpTransactionService.ErrorDetails.TypeCase.INVALID_SIGNATURE -> {
                    // Nothing here may throw: the caller has its result, but nothing catches a throw,
                    // so it would take the app down.
                    val details = error.invalidSignature
                    errors.add("Action index: ${details.actionId}")
                    errors.add("Invalid signature: ${details.providedSignature.toSignature().base58()}")
                    if (details.hasExpectedVixnHash()) {
                        val expected = details.expectedVixnHash.value.toByteArray().toHash()
                        errors.add("Expected hash: ${expected.base58()}")
                    }
                }

                OcpTransactionService.ErrorDetails.TypeCase.DENIED -> {
                    errors.add("Denied: ${error.denied.reason}")
                }

                else -> Unit
            }
        }

        return errors
    }
}