package com.flipcash.app.e2e

import com.codeinc.opencode.gen.common.v1.Model as OcpCommonModel
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.flipcash.app.e2e.payment.PaymentConversation
import com.flipcash.app.e2e.payment.SUBMIT_INTENT_PAYMENT
import com.flipcash.app.e2e.payment.isPublicPayment
import com.flipcash.app.e2e.withdraw.NOT_WIRE_METHODS
import com.flipcash.app.e2e.withdraw.SEND_FUNDING
import com.flipcash.app.e2e.withdraw.SEND_SWAP
import com.flipcash.app.e2e.withdraw.SESSION_RELEASE
import com.flipcash.app.e2e.withdraw.STATEFUL_SWAP
import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.app.e2e.withdraw.WithdrawConversation
import com.flipcash.app.e2e.withdraw.fundingAlias
import com.flipcash.app.e2e.withdraw.openFunding
import com.flipcash.app.e2e.withdraw.openSwap
import com.flipcash.app.e2e.withdraw.swapAlias
import com.google.protobuf.Duration
import com.google.protobuf.Timestamp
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
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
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
    private val pingMillis: Long = 5_000,
    private val onShutdown: () -> Unit = {},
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

    /** Keeps a withdrawal's price streams alive: the app reopens one that goes too long without a ping. */
    private val pings = if (armed.scenario.id in WITHDRAW_SCENARIOS) {
        ScheduledThreadPoolExecutor(1) { runnable ->
            Thread(runnable, "scripted-pings").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    } else null

    /** A withdrawal's open price streams and their pings. Read and changed under the responder's lock. */
    private val liveStreams = mutableMapOf<StreamObserver<ByteArray>, ScheduledFuture<*>>()
    private val server: Server = InProcessServerBuilder.forName(name)
        .executor(executor)
        .fallbackHandlerRegistry(Registry())
        .build()
        .start()

    /** A channel to this server. The caller installs the same interceptors the real channels use. */
    fun channelBuilder(): InProcessChannelBuilder = InProcessChannelBuilder.forName(name)

    val isRunning: Boolean get() = !server.isShutdown

    /** How many price streams are open, and how many pings are waiting to be sent on them. */
    internal val openLiveStreams: Pair<Int, Int>
        get() = armed.responder.withState { liveStreams.size to (pings?.queue?.size ?: 0) }

    fun shutdown() {
        server.shutdownNow()
        pings?.shutdownNow()
        loginTimer?.shutdownNow()
        executor.shutdownNow()
        onShutdown()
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
        if (method == STATEFUL_SWAP && SEND_SWAP in armed.scenario.calls) return swap(out)
        if (method == LIVE_MINT_DATA && armed.responder.withState { withdrawal } != null) return live(out)
        val entry = armed.scenario.calls[method]
        if (entry == null || method in armed.scenario.hold) {
            // Nothing to wait for: an unlisted, allowlisted or held method is decided from its name.
            finish(method, armed.responder.respond(method, ByteArray(0)), out)
            return Ignore
        }
        // These names only label log lines. The calls they stand for arrive under other methods.
        if (method == SUBMIT_INTENT_PAYMENT || method in NOT_WIRE_METHODS) {
            finish(method, ScriptedReply.Violation("$method is not a wire method"), out)
            return Ignore
        }
        // A scenario that scripts a payment holds the payment's whole SubmitIntent conversation.
        val takesPayments = method == SUBMIT_INTENT && SUBMIT_INTENT_PAYMENT in armed.scenario.calls
        val takesFunding = method == SUBMIT_INTENT && SEND_FUNDING in armed.scenario.calls
        return object : StreamObserver<ByteArray> {
            private var answered = false
            private var payment: PaymentConversation? = null

            @Volatile
            private var funding: WithdrawConversation? = null

            init {
                // grpc skips onError for a cancel after the half-close, so a payment hears it here.
                if (takesPayments) (out as? ServerCallStreamObserver<ByteArray>)?.setOnCancelHandler { payment?.cancelled() }
                if (takesFunding) (out as? ServerCallStreamObserver<ByteArray>)?.setOnCancelHandler { funding?.cancelled() }
            }

            @Synchronized
            override fun onNext(value: ByteArray) {
                payment?.let { return it.onNext(value) }
                funding?.let { return it.onNext(value) }
                if (answered) return
                answered = true
                if (takesPayments && isPublicPayment(value)) {
                    payment = PaymentConversation(armed.responder, armed.log, out) { finish(SUBMIT_INTENT_PAYMENT, it, out) }
                        .also { it.onNext(value) }
                    return
                }
                if (takesFunding && isPublicPayment(value)) {
                    funding = WithdrawConversation(
                        armed.responder, armed.log, out, ::fundingAlias, { request, owner -> openFunding(request, owner) }, ::publishPrices,
                    ) { alias, reply -> finish(alias, reply, out) }
                    // Set before the opening message is read, so a cancel during it finds the conversation.
                    funding?.onNext(value)
                    return
                }
                if (armed.responder.withState { withdrawal } != null) {
                    // A read answered before a release must not be logged after it.
                    armed.responder.withState { finish(method, armed.responder.respond(method, value), out) }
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
                funding?.onError(t)
            }

            override fun onCompleted() {
                payment?.onCompleted()
                funding?.onCompleted()
            }
        }
    }

    private fun swap(out: StreamObserver<ByteArray>): StreamObserver<ByteArray> {
        val conversation = WithdrawConversation(
            armed.responder, armed.log, out, ::swapAlias, { request, owner -> openSwap(request, owner) }, ::publishPrices,
        ) { alias, reply -> finish(alias, reply, out) }
        (out as? ServerCallStreamObserver<ByteArray>)?.setOnCancelHandler(conversation::cancelled)
        return conversation
    }

    /**
     * Opens a withdrawal's held price stream and keeps it, so a sale or a release can send new
     * prices on it. As the service does, it pings the stream now and then every [pingMillis], and
     * reads the client's pongs without answering them. Pings are not calls, so none is logged.
     */
    private fun live(out: StreamObserver<ByteArray>): StreamObserver<ByteArray> {
        (out as? ServerCallStreamObserver<ByteArray>)?.setOnCancelHandler {
            armed.responder.withState { liveStreams.remove(out)?.cancel(false) }
        }
        armed.responder.withState {
            finish(LIVE_MINT_DATA, armed.responder.respond(LIVE_MINT_DATA, ByteArray(0)), out)
            if (!isCancelled(out)) ping(out)
            // The cancel handler of a call that is already cancelled may have run, and runs once.
            if (!isCancelled(out)) {
                liveStreams[out] = pings!!.scheduleWithFixedDelay(
                    { armed.responder.withState { if (out in liveStreams) ping(out) } },
                    pingMillis, pingMillis, TimeUnit.MILLISECONDS,
                )
            }
        }
        return Ignore
    }

    private fun ping(out: StreamObserver<ByteArray>) {
        val now = Instant.now()
        val ping = Currency.StreamLiveMintDataResponse.newBuilder().setPing(
            OcpCommonModel.ServerPing.newBuilder()
                .setTimestamp(Timestamp.newBuilder().setSeconds(now.epochSecond).setNanos(now.nano))
                .setPingDelay(Duration.newBuilder().setSeconds(pingMillis / 1_000).setNanos((pingMillis % 1_000).toInt() * 1_000_000)),
        ).build()
        runCatching { out.onNext(ping.toByteArray()) }
    }

    private fun isCancelled(out: StreamObserver<ByteArray>) = (out as? ServerCallStreamObserver<*>)?.isCancelled == true

    /**
     * Moves a withdrawal scenario to its `release` answers and sends the new prices to every open
     * price stream. Only the scenarios that script [SESSION_RELEASE] log it.
     */
    fun releaseWithdrawal() = armed.responder.withState {
        val ledger = withdrawal ?: throw ScriptedViolation("${armed.scenario.id} is not a withdrawal")
        ledger.release()
        if (SESSION_RELEASE in armed.scenario.calls) armed.log.append(SESSION_RELEASE, "ok")
        publishPrices()
    }

    private fun publishPrices() = armed.responder.withState {
        val messages = armed.responder.heldMessages(LIVE_MINT_DATA)
        liveStreams.keys.forEach { stream -> messages.forEach { runCatching { stream.onNext(it) } } }
    }

    internal fun finish(method: String, reply: ScriptedReply, out: StreamObserver<ByteArray>) {
        var logged = false
        try {
            armed.log.append(method, reply.outcome)
            logged = true
            // grpc tells the server's listener about a client cancel before it tells the client's.
            // An answer written from the cancel handler can therefore reach the client first and
            // replace its CANCELLED. The log line above is the whole record of a cancelled call.
            if (isCancelled(out)) return
            when (reply) {
                is ScriptedReply.Response -> {
                    out.onNext(reply.bytes)
                    out.onCompleted()
                }
                is ScriptedReply.Failure -> out.onError(reply.code.toStatus().asException())
                is ScriptedReply.Hold -> reply.first.forEach(out::onNext)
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
