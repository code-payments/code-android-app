package com.getcode.opencode.internal.network.executors

import com.codeinc.opencode.gen.common.v1.Model
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.ErrorDetails
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.InvalidSignatureErrorDetails
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentRequest
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentResponse
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.core.errors.isUnansweredSubmission
import com.getcode.opencode.model.transactions.TransactionMetadata
import com.getcode.opencode.solana.intents.ActionGroup
import com.getcode.opencode.solana.intents.IntentType
import com.getcode.solana.keys.PublicKey
import com.getcode.utils.BreadcrumbSink
import com.getcode.utils.TraceManager
import com.getcode.utils.TraceType
import com.google.protobuf.ByteString
import io.grpc.Status
import io.grpc.StatusException
import io.grpc.StatusRuntimeException
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.util.concurrent.TimeoutException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class IntentExecutorTest {

    private val api = mockk<TransactionApi>()
    private val executor = IntentExecutor(api)
    private val owner = Ed25519.createKeyPair(ByteArray(32) { 1 })

    private class TestIntent : IntentType() {
        override val id = PublicKey(List(32) { 7.toByte() })
        override val metadata: TransactionMetadata = TransactionMetadata.Unknown
        override val actionGroup = ActionGroup()
    }

    private fun serverAnswers(responses: Flow<SubmitIntentResponse>) {
        every { api.submitIntent(any()) } returns responses
    }

    private fun TestScope.submit(streamTimeout: Duration?) =
        async { executor.execute(backgroundScope, TestIntent(), owner, streamTimeout) }

    @Test
    fun `a silent server ends a stream given 60 seconds at 60 seconds`() = runTest {
        serverAnswers(flow { awaitCancellation() })

        val submitting = submit(60.seconds)
        advanceTimeBy(59_999)
        runCurrent()
        assertFalse(submitting.isCompleted, "still waiting at 59.999 s")

        advanceTimeBy(1)
        runCurrent()
        assertTrue(submitting.isCompleted, "ended at 60 s")
        val error = submitting.await().exceptionOrNull()
        assertIs<SubmitIntentError.Other>(error)
        assertIs<TimeoutException>(error.cause)
        assertTrue(error.isUnansweredSubmission())
    }

    @Test
    fun `a stream given no timeout keeps the 15 second default`() = runTest {
        serverAnswers(flow { awaitCancellation() })

        val submitting = submit(streamTimeout = null)
        advanceTimeBy(14_999)
        runCurrent()
        assertFalse(submitting.isCompleted, "still waiting at 14.999 s")

        advanceTimeBy(1)
        runCurrent()
        assertTrue(submitting.isCompleted, "ended at 15 s")
        assertTrue(submitting.await().exceptionOrNull()!!.isUnansweredSubmission())
    }

    @Test
    fun `a dropped connection ends the submission when it drops, not at the timeout`() = runTest {
        val dropped = StatusException(Status.UNAVAILABLE)
        serverAnswers(flow { delay(1_000); throw dropped })

        val submitting = submit(60.seconds)
        advanceTimeBy(999)
        runCurrent()
        assertFalse(submitting.isCompleted, "still waiting at 0.999 s")

        advanceTimeBy(1)
        runCurrent()
        assertTrue(submitting.isCompleted, "ended at 1 s")
        val error = submitting.await().exceptionOrNull()
        assertSame(dropped, error)
        assertTrue(error!!.isUnansweredSubmission())
    }

    @Test
    fun `an invalid signature ends the submission right away with the server's error`() = runTest {
        serverAnswers(
            flowOf(
                signatureError(
                    InvalidSignatureErrorDetails.newBuilder()
                        .setActionId(3)
                        .setExpectedVixnHash(Model.Hash.newBuilder().setValue(bytes(32)))
                        .setProvidedSignature(Model.Signature.newBuilder().setValue(bytes(64)))
                )
            )
        )

        assertEndsWithSignatureError(actionId = 3)
    }

    @Test
    fun `malformed signature details don't hide the server's error`() = runTest {
        serverAnswers(
            flowOf(
                signatureError(
                    InvalidSignatureErrorDetails.newBuilder()
                        .setActionId(2)
                        .setExpectedTransaction(Model.Transaction.newBuilder().setValue(bytes(5)))
                        .setProvidedSignature(Model.Signature.newBuilder().setValue(bytes(7))),
                    InvalidSignatureErrorDetails.newBuilder()
                        .setActionId(4)
                        .setExpectedVixnHash(Model.Hash.newBuilder().setValue(bytes(3))),
                )
            )
        )

        assertEndsWithSignatureError(actionId = 2)
    }

    @Test
    fun `a log line slower than the timeout doesn't replace the server's error`() = runTest {
        serverAnswers(
            flowOf(signatureError(InvalidSignatureErrorDetails.newBuilder().setActionId(3)))
        )
        var logged = false
        val slowSink = object : BreadcrumbSink {
            override fun record(message: String, metadata: Map<String, Any>, type: TraceType) {
                if ("Action index: 3" !in message) return
                logged = true
                advanceTimeBy(60_000)
                runCurrent()
            }
        }

        TraceManager.initialize()
        TraceManager.addSink(slowSink)
        try {
            assertEndsWithSignatureError(actionId = 3)
        } finally {
            TraceManager.removeSink(slowSink)
        }
        assertTrue(logged, "the server's error was logged")
    }

    /** Answers the opened stream with its parameters after [beforeParameters], then accepts the signatures. */
    private fun serverTakes(received: MutableList<SubmitIntentRequest>, beforeParameters: () -> Unit = {}) {
        every { api.submitIntent(any()) } answers {
            val requests = firstArg<Flow<SubmitIntentRequest>>()
            flow {
                requests.collect { request ->
                    received += request
                    if (request.hasSubmitActions()) {
                        beforeParameters()
                        emit(
                            SubmitIntentResponse.newBuilder()
                                .setServerParameters(SubmitIntentResponse.ServerParameters.getDefaultInstance())
                                .build(),
                        )
                    } else {
                        emit(
                            SubmitIntentResponse.newBuilder()
                                .setSuccess(SubmitIntentResponse.Success.getDefaultInstance())
                                .build(),
                        )
                    }
                }
            }
        }
    }

    private fun TestScope.submitWhile(maySubmit: () -> Boolean) =
        async { executor.execute(backgroundScope, TestIntent(), owner, maySubmit = maySubmit) }

    @Test
    fun `an intent that may be submitted sends its actions and then its signatures`() = runTest {
        val received = mutableListOf<SubmitIntentRequest>()
        serverTakes(received)

        val submitting = submitWhile { true }
        runCurrent()
        assertTrue(submitting.await().isSuccess)
        assertEquals(listOf(true, false), received.map { it.hasSubmitActions() })
        assertTrue(received.last().hasSubmitSignatures())
    }

    @Test
    fun `an intent withheld before its stream opens sends nothing`() = runTest {
        val received = mutableListOf<SubmitIntentRequest>()
        serverTakes(received)

        val submitting = submitWhile { false }
        runCurrent()
        assertTrue(submitting.isCompleted, "ended without waiting")
        val error = submitting.await().exceptionOrNull()
        assertIs<SubmitIntentError.Withheld>(error)
        assertFalse(error.isUnansweredSubmission())
        assertEquals(emptyList(), received)
    }

    @Test
    fun `an intent withheld before its signatures never sends them`() = runTest {
        val received = mutableListOf<SubmitIntentRequest>()
        var allowed = true
        serverTakes(received, beforeParameters = { allowed = false })

        val submitting = submitWhile { allowed }
        runCurrent()
        assertTrue(submitting.isCompleted, "ended without waiting")
        assertIs<SubmitIntentError.Withheld>(submitting.await().exceptionOrNull())

        advanceTimeBy(60_000)
        runCurrent()
        assertTrue(received.single().hasSubmitActions())
    }

    private fun bytes(size: Int) = ByteString.copyFrom(ByteArray(size) { 0xFF.toByte() })

    private fun signatureError(vararg details: InvalidSignatureErrorDetails.Builder) =
        SubmitIntentResponse.newBuilder()
            .setError(
                SubmitIntentResponse.Error.newBuilder()
                    .setCode(SubmitIntentResponse.Error.Code.SIGNATURE_ERROR)
                    .addAllErrorDetails(
                        details.map { ErrorDetails.newBuilder().setInvalidSignature(it).build() }
                    )
            )
            .build()

    private suspend fun TestScope.assertEndsWithSignatureError(actionId: Int) {
        val submitting = submit(60.seconds)
        runCurrent()
        assertTrue(submitting.isCompleted, "ended without waiting")

        val error = submitting.await().exceptionOrNull()
        assertIs<SubmitIntentError.Signature>(error)
        assertContains(error.message.orEmpty(), "action=$actionId")
        assertFalse(error.isUnansweredSubmission())
    }

    @Test
    fun `only a submission the server never answered counts as unanswered`() {
        assertTrue(SubmitIntentError.Other(TimeoutException("timed out")).isUnansweredSubmission())
        assertTrue(StatusRuntimeException(Status.DEADLINE_EXCEEDED).isUnansweredSubmission())
        assertTrue(SubmitIntentError.Other(StatusException(Status.UNAVAILABLE)).isUnansweredSubmission())

        assertFalse(SubmitIntentError.Denied(listOf("denied")).isUnansweredSubmission())
        assertFalse(SubmitIntentError.Other().isUnansweredSubmission())
        assertFalse(SubmitIntentError.Other(IllegalStateException("boom")).isUnansweredSubmission())
        assertFalse(IllegalStateException("boom").isUnansweredSubmission())
    }
}
