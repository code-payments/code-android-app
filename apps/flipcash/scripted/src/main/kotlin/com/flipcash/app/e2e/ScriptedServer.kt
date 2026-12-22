package com.flipcash.app.e2e

import com.flipcash.app.e2e.payment.PaymentConversation
import com.flipcash.app.e2e.payment.SUBMIT_INTENT_PAYMENT
import com.flipcash.app.e2e.payment.isPublicPayment
import io.grpc.HandlerRegistry
import io.grpc.MethodDescriptor
import io.grpc.Server
import io.grpc.ServerMethodDefinition
import io.grpc.Status
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.ServerCalls
import io.grpc.stub.StreamObserver
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One in-process gRPC server that answers every call of an armed scenario.
 *
 * Every method, listed or not, reaches [ScriptedResponder] through one registry. That is what
 * lets an unlisted method log a `violation` line: a generated `ImplBase` answers a method it
 * does not override with UNIMPLEMENTED and no log. Requests and responses cross as serialized
 * bytes, so the server needs no generated stub per service. [onViolation] runs after the log
 * line is written; the app's implementation exports the log and stops the process.
 */
internal class ScriptedServer(
    private val armed: ScriptedArming.Armed,
    manualLaunch: Boolean = false,
    private val onViolation: (String) -> Unit,
) {
    private val name = "scripted-${UUID.randomUUID()}"
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "scripted-server").apply { isDaemon = true }
    }
    private val loginTimer = if (manualLaunch && armed.scenario.id == "request-pay") {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "scripted-login").apply { isDaemon = true }
        }
    } else null
    private val server: Server = InProcessServerBuilder.forName(name)
        .executor(executor)
        .fallbackHandlerRegistry(Registry())
        .build()
        .start()

    /** A channel to this server. The caller installs the same interceptors the real channels use. */
    fun channelBuilder(): InProcessChannelBuilder = InProcessChannelBuilder.forName(name)

    fun shutdown() {
        server.shutdownNow()
        loginTimer?.shutdownNow()
        executor.shutdownNow()
    }

    private inner class Registry : HandlerRegistry() {
        override fun lookupMethod(methodName: String, authority: String?): ServerMethodDefinition<*, *> {
            val descriptor = MethodDescriptor.newBuilder<ByteArray, ByteArray>()
                .setType(MethodDescriptor.MethodType.UNKNOWN)
                .setFullMethodName(methodName)
                .setRequestMarshaller(BytesMarshaller)
                .setResponseMarshaller(BytesMarshaller)
                .build()
            return ServerMethodDefinition.create(
                descriptor,
                ServerCalls.asyncBidiStreamingCall<ByteArray, ByteArray> { out -> handle(methodName, out) },
            )
        }
    }

    internal fun handle(method: String, out: StreamObserver<ByteArray>): StreamObserver<ByteArray> {
        val entry = armed.scenario.calls[method]
        if (entry == null || method in armed.scenario.hold) {
            // Nothing to wait for: an unlisted, allowlisted or held method is decided from its name.
            finish(method, armed.responder.respond(method, ByteArray(0)), out)
            return Ignore
        }
        // The payment pseudo-method is only reached through SubmitIntent below, never on the wire.
        if (method == SUBMIT_INTENT_PAYMENT) {
            finish(method, ScriptedReply.Violation("$method is not a wire method"), out)
            return Ignore
        }
        // A scenario that scripts a payment holds the payment's whole SubmitIntent conversation.
        val takesPayments = method == SUBMIT_INTENT && SUBMIT_INTENT_PAYMENT in armed.scenario.calls
        return object : StreamObserver<ByteArray> {
            private var answered = false
            private var payment: PaymentConversation? = null

            init {
                // grpc skips onError for a cancel after the half-close, so a payment hears it here.
                if (takesPayments) (out as? ServerCallStreamObserver<ByteArray>)?.setOnCancelHandler { payment?.cancelled() }
            }

            @Synchronized
            override fun onNext(value: ByteArray) {
                payment?.let { return it.onNext(value) }
                if (answered) return
                answered = true
                if (takesPayments && isPublicPayment(value)) {
                    payment = PaymentConversation(armed.responder, armed.log, out) { finish(SUBMIT_INTENT_PAYMENT, it, out) }
                        .also { it.onNext(value) }
                    return
                }
                val reply = armed.responder.respond(method, value)
                if (loginTimer != null && method == "flipcash.account.v1.Account/Login" && reply is ScriptedReply.Response) {
                    // Let Loading leave composition before it can reroute the login to DisplayName.
                    loginTimer.schedule({ finish(method, reply, out) }, 1_500, TimeUnit.MILLISECONDS)
                } else {
                    finish(method, reply, out)
                }
            }

            override fun onError(t: Throwable) {
                payment?.onError(t)
            }

            override fun onCompleted() {
                payment?.onCompleted()
            }
        }
    }

    internal fun finish(method: String, reply: ScriptedReply, out: StreamObserver<ByteArray>) {
        var logged = false
        try {
            armed.log.append(method, reply.outcome)
            logged = true
            // grpc tells the server's listener about a client cancel before it tells the client's.
            // An answer written from the cancel handler can therefore reach the client first and
            // replace its CANCELLED. The log line above is the whole record of a cancelled call.
            if ((out as? ServerCallStreamObserver<*>)?.isCancelled == true) return
            when (reply) {
                is ScriptedReply.Response -> {
                    out.onNext(reply.bytes)
                    out.onCompleted()
                }
                is ScriptedReply.Failure -> out.onError(reply.code.toStatus().asException())
                is ScriptedReply.Hold -> reply.first?.let(out::onNext)
                ScriptedReply.Unimplemented, ScriptedReply.Unscripted ->
                    out.onError(Status.UNIMPLEMENTED.asException())
                is ScriptedReply.Refused ->
                    out.onError(Status.PERMISSION_DENIED.withDescription("scripted: refused").asException())
                is ScriptedReply.Violation ->
                    out.onError(Status.FAILED_PRECONDITION.withDescription("scripted: violation").asException())
            }
        } finally {
            // A failed log write or a failed answer must not let the run go on past a violation.
            if (reply is ScriptedReply.Violation) onViolation("$method: ${reply.reason}")
            // A refused call left no trace in the log, so nothing would show the run was refused.
            if (reply is ScriptedReply.Refused && !logged) onViolation("$method: refused call was not logged")
        }
    }

    private object Ignore : StreamObserver<ByteArray> {
        override fun onNext(value: ByteArray) = Unit
        override fun onError(t: Throwable) = Unit
        override fun onCompleted() = Unit
    }

    private object BytesMarshaller : MethodDescriptor.Marshaller<ByteArray> {
        override fun stream(value: ByteArray): InputStream = ByteArrayInputStream(value)
        override fun parse(stream: InputStream): ByteArray = stream.readBytes()
    }
}
