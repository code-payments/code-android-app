package com.flipcash.app.e2e

import io.grpc.HandlerRegistry
import io.grpc.ManagedChannel
import io.grpc.MethodDescriptor
import io.grpc.Server
import io.grpc.ServerMethodDefinition
import io.grpc.Status
import io.grpc.inprocess.InProcessChannelBuilder
import io.grpc.inprocess.InProcessServerBuilder
import io.grpc.stub.ServerCalls
import io.grpc.stub.StreamObserver
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.Executors

/**
 * One in-process gRPC server that answers every call of an armed scenario.
 *
 * Every method, listed or not, reaches [ScriptedResponder] through one registry. That is what
 * lets an unlisted method log a `violation` line: a generated `ImplBase` answers a method it
 * does not override with UNIMPLEMENTED and no log. Requests and responses cross as serialized
 * bytes, so the server needs no generated stub per service. [onViolation] runs after the log
 * line is written; the app's implementation exports the log and stops the process.
 */
class ScriptedServer(
    private val armed: ScriptedArming.Armed,
    private val onViolation: (String) -> Unit,
) {
    private val name = "scripted-${UUID.randomUUID()}"
    private val executor = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "scripted-server").apply { isDaemon = true }
    }
    private val server: Server = InProcessServerBuilder.forName(name)
        .executor(executor)
        .fallbackHandlerRegistry(Registry())
        .build()
        .start()

    /** A channel to this server. The caller installs the same interceptors the real channels use. */
    fun channelBuilder(): InProcessChannelBuilder = InProcessChannelBuilder.forName(name)

    fun shutdown() {
        server.shutdownNow()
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

    private fun handle(method: String, out: StreamObserver<ByteArray>): StreamObserver<ByteArray> {
        val entry = armed.scenario.calls[method]
        if (entry == null || entry.reply == "hold") {
            // Nothing to wait for: an unlisted, allowlisted or held method is decided from its name.
            finish(method, armed.responder.respond(method, ByteArray(0)), out)
            return Ignore
        }
        return object : StreamObserver<ByteArray> {
            private var answered = false

            @Synchronized
            override fun onNext(value: ByteArray) {
                if (answered) return
                answered = true
                finish(method, armed.responder.respond(method, value), out)
            }

            override fun onError(t: Throwable) = Unit
            override fun onCompleted() = Unit
        }
    }

    internal fun finish(method: String, reply: ScriptedReply, out: StreamObserver<ByteArray>) {
        var logged = false
        try {
            armed.log.append(method, reply.outcome)
            logged = true
            when (reply) {
                is ScriptedReply.Response -> {
                    out.onNext(reply.bytes)
                    out.onCompleted()
                }
                is ScriptedReply.Failure -> out.onError(reply.code.toStatus().asException())
                ScriptedReply.Hold -> Unit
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

/** Builds the channel the app's provider returns for [ScriptedServer]. */
fun ScriptedServer.channel(interceptors: List<io.grpc.ClientInterceptor>): ManagedChannel =
    channelBuilder().intercept(interceptors).build()
