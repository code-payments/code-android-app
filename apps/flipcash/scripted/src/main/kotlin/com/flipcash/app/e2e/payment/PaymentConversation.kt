package com.flipcash.app.e2e.payment

import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.flipcash.app.e2e.ScriptedCallLog
import com.flipcash.app.e2e.ScriptedRefusal
import com.flipcash.app.e2e.ScriptedReply
import com.flipcash.app.e2e.ScriptedResponder
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private val scheduler = Executors.newSingleThreadScheduledExecutor { runnable ->
    Thread(runnable, "scripted-payment").apply { isDaemon = true }
}

/** True for a `SubmitActions` that opens a public payment. Never throws. */
internal fun isPublicPayment(request: ByteArray): Boolean = runCatching {
    val parsed = Transaction.SubmitIntentRequest.parseFrom(request)
    parsed.requestCase == Transaction.SubmitIntentRequest.RequestCase.SUBMIT_ACTIONS &&
        parsed.submitActions.metadata.typeCase == Transaction.Metadata.TypeCase.SEND_PUBLIC_PAYMENT
}.getOrDefault(false)

/**
 * One payment's `SubmitIntent` stream: `SubmitActions` (rules 1 to 9, admitted by the responder
 * under [SUBMIT_INTENT_PAYMENT], one open stream at a time), `ServerParameters`, `SubmitSignatures` (rule
 * 10), the Paying hold, then `Success`. [settle] logs `ok`, and [finish] writes every other
 * path's log line and last answer, so every path ends in exactly one of `ok` or `violation`.
 *
 * Nothing here answers `Success` except [settle], and [settle] runs only from the hold's release:
 * [releasePayment] in a UI test, or [PaymentLedger.releaseAfterMs] in a manual launch. A hold
 * nobody releases times out to a refusal.
 *
 * The payment commits when grpc accepts the `Success` message: [settle] writes it, then debits
 * the balance, marks the intent paid and logs `ok`, all under the responder's lock, so no read
 * sees one without the others. A cancel, before or after the client's half-close, ends the stream
 * unpaid with `violation` and frees the claim for a retry; `ScriptedServer.finish` writes no answer
 * to a cancelled call, and [settle] checks for one before its write. A cancel that lands after that
 * check cannot be seen here: that payment stays committed, as it would on a server that committed
 * first.
 */
internal class PaymentConversation(
    private val responder: ScriptedResponder,
    private val log: ScriptedCallLog,
    private val out: StreamObserver<ByteArray>,
    private val finish: (ScriptedReply) -> Unit,
) : StreamObserver<ByteArray> {
    private val done = AtomicBoolean(false)
    private var pending: PendingPayment? = null
    private var signed = false

    @Volatile
    private var timer: ScheduledFuture<*>? = null

    @Synchronized
    override fun onNext(value: ByteArray) {
        if (done.get()) return
        val payment = pending ?: return open(value)
        if (signed) return end(ScriptedReply.Refused("payment sent a message after its signatures"))
        signed = true
        try {
            payment.verifySignatures(value)
        } catch (refusal: ScriptedRefusal) {
            return end(ScriptedReply.Refused(refusal.reason))
        } catch (_: Exception) {
            return end(ScriptedReply.Refused("rule 10: signatures do not decode"))
        }
        hold(payment)
    }

    override fun onError(t: Throwable) = cancelled()

    /** The call's cancel handler: a cancel at any point, before or after the client half-closed. */
    @Synchronized
    fun cancelled() {
        if (pending != null) end(ScriptedReply.Refused("payment stream was cancelled"))
    }

    /** The client may half-close once it sent its signatures, as iOS allows; the hold goes on. */
    @Synchronized
    override fun onCompleted() {
        if (pending != null && !signed) end(ScriptedReply.Refused("payment stream closed before its signatures"))
    }

    private fun open(value: ByteArray) {
        // One lock for the claim, the admission and its record, so another stream cannot take or
        // reset them. Admission does not use up the script: only a settled payment logs `ok`, so a
        // refused or failed stream leaves the request open for a retry.
        val (reply, admitted) = responder.withState {
            if (!ledger().claim(this@PaymentConversation)) {
                ScriptedReply.Refused("another payment stream is open") to null
            } else {
                responder.respond(SUBMIT_INTENT_PAYMENT, value, counted = false) to ledger().takeAdmitted()
            }
        }
        if (reply !is ScriptedReply.Response) return end(reply)
        val payment = admitted ?: return end(ScriptedReply.Refused("payment was admitted without a record"))
        pending = payment
        try {
            out.onNext(reply.bytes)
        } catch (_: Exception) {
            end(ScriptedReply.Refused("server parameters were not delivered"))
        }
    }

    private fun hold(payment: PendingPayment) {
        var releasedEarly = false
        val (dwell, timeout) = responder.withState {
            releasedEarly = ledger().hold(this@PaymentConversation) { settle(payment) }
            ledger().releaseAfterMs to ledger().holdTimeoutMs
        }
        if (releasedEarly) return settle(payment)
        timer = if (dwell != null) {
            scheduler.schedule({ settle(payment) }, dwell.coerceAtMost(timeout), TimeUnit.MILLISECONDS)
        } else {
            scheduler.schedule({ end(ScriptedReply.Refused("Paying hold was not released")) }, timeout, TimeUnit.MILLISECONDS)
        }
    }

    private fun settle(payment: PendingPayment) {
        if (!done.compareAndSet(false, true)) return
        timer?.cancel(false)
        val refusal = responder.withState {
            val ledger = ledger()
            ledger.dropHold(this@PaymentConversation)
            when {
                balance < payment.quarks || !ledger.isSettleable(payment.intentId) -> "rule 3: intent was paid while held"
                // With a cancel handler set, grpc drops a write to a cancelled call without throwing.
                (out as? ServerCallStreamObserver<*>)?.isCancelled == true -> "payment stream was cancelled"
                !delivered(SUCCESS) -> "Success was not delivered"
                else -> {
                    ledger.settle(payment.intentId, user)
                    balance -= payment.quarks
                    log.append(SUBMIT_INTENT_PAYMENT, "ok")
                    null
                }
            }
        }
        if (refusal != null) return answer(ScriptedReply.Refused(refusal))
        try {
            out.onCompleted()
        } catch (_: Exception) {
        }
    }

    private fun delivered(message: ByteArray) = try {
        out.onNext(message)
        true
    } catch (_: Exception) {
        false
    }

    private fun end(reply: ScriptedReply) {
        if (!done.compareAndSet(false, true)) return
        timer?.cancel(false)
        responder.withState { (featureState as? PaymentLedger)?.dropHold(this@PaymentConversation) }
        answer(reply)
    }

    // A closed client stream makes the last answer throw; the log line is already written.
    private fun answer(reply: ScriptedReply) {
        try {
            finish(reply)
        } catch (_: Exception) {
        }
    }

    private fun com.flipcash.app.e2e.ScriptedState.ledger() = featureState as PaymentLedger

    private companion object {
        val SUCCESS: ByteArray = Transaction.SubmitIntentResponse.newBuilder()
            .setSuccess(
                Transaction.SubmitIntentResponse.Success.newBuilder()
                    .setCode(Transaction.SubmitIntentResponse.Success.Code.OK),
            )
            .build().toByteArray()
    }
}
