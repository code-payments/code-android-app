package com.flipcash.app.e2e.withdraw

import com.flipcash.app.e2e.ScriptedCallLog
import com.flipcash.app.e2e.ScriptedRefusal
import com.flipcash.app.e2e.ScriptedReply
import com.flipcash.app.e2e.ScriptedResponder
import com.google.protobuf.ByteString
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One money stream of a withdrawal: a `StatefulSwap` or the `SubmitIntent` that funds it. Both run
 * as an opening message, server parameters, signatures, then `Success`.
 *
 * The step commits when grpc accepts `Success`: that write, the ledger change and the `ok` line
 * share the responder's lock, so no read sees one without the others. Every other path ends in one
 * `violation` line and leaves the step open for a retry. As with a payment, a cancel that lands
 * after the last check cannot be seen, and the step stays committed.
 */
internal class WithdrawConversation(
    private val responder: ScriptedResponder,
    private val log: ScriptedCallLog,
    private val out: StreamObserver<ByteArray>,
    private val aliasOf: (ByteArray) -> String,
    private val admit: WithdrawLedger.(ByteArray, ByteString?) -> MoneyExchange,
    /** Sends the current prices to every open price stream. Runs under the responder's lock. */
    private val publishPrices: () -> Unit,
    private val finish: (String, ScriptedReply) -> Unit,
) : StreamObserver<ByteArray> {
    private val done = AtomicBoolean(false)
    private var alias: String? = null
    private var exchange: MoneyExchange? = null
    private val isCancelled get() = (out as? ServerCallStreamObserver<*>)?.isCancelled == true

    @Synchronized
    override fun onNext(value: ByteArray) {
        if (done.get()) return
        val open = exchange ?: return open(value)
        val refusal = attempt("signatures do not decode") { open.verify(value) }
        if (refusal != null) end(refusal) else settle(open)
    }

    override fun onError(t: Throwable) = cancelled()

    @Synchronized
    fun cancelled() {
        if (exchange != null) end("stream was cancelled")
    }

    @Synchronized
    override fun onCompleted() {
        if (exchange != null) end("stream closed before its signatures")
    }

    private fun open(value: ByteArray) {
        alias = aliasOf(value)
        val refusal = responder.withState {
            val ledger = withdrawal!!
            if (!ledger.claim(this@WithdrawConversation)) return@withState "another money stream is open"
            attempt("request does not decode") { exchange = ledger.admit(value, owner) }
        }
        if (refusal != null) return end(refusal)
        if (!delivered(exchange!!.parameters)) return end("server parameters were not delivered")
        // A cancel handler that ran before `exchange` was set found nothing to end, and runs once.
        if (isCancelled) end("stream was cancelled")
    }

    private fun settle(open: MoneyExchange) {
        if (!done.compareAndSet(false, true)) return
        val refusal = responder.withState {
            withdrawal!!.drop(this@WithdrawConversation)
            when {
                // With a cancel handler set, grpc drops a write to a cancelled call without throwing.
                isCancelled -> "stream was cancelled"
                !delivered(open.success) -> "Success was not delivered"
                else -> {
                    open.commit()
                    log.append(alias!!, "ok")
                    if (open.changesSupply) publishPrices()
                    null
                }
            }
        }
        if (refusal != null) return answer(refusal)
        try {
            out.onCompleted()
        } catch (_: Exception) {
        }
    }

    private fun attempt(undecodable: String, block: () -> Unit): String? = try {
        block()
        null
    } catch (refusal: ScriptedRefusal) {
        refusal.reason
    } catch (_: Exception) {
        undecodable
    }

    private fun delivered(message: ByteArray) = try {
        out.onNext(message)
        true
    } catch (_: Exception) {
        false
    }

    private fun end(reason: String) {
        if (!done.compareAndSet(false, true)) return
        responder.withState { withdrawal!!.drop(this@WithdrawConversation) }
        answer(reason)
    }

    // A closed client stream makes the last answer throw; the log line is already written.
    private fun answer(reason: String) {
        try {
            finish(alias!!, ScriptedReply.Refused(reason))
        } catch (_: Exception) {
        }
    }
}
