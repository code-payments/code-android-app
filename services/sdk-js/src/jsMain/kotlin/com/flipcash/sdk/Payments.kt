package com.flipcash.sdk

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred

/** One payee of `bot.send` or `bot.sendMany`. [trigger] is whatever the caller passed. */
internal class PaymentRequest(
    val chat: String,
    val to: String,
    val amount: Usd,
    val trigger: Any?,
    val idempotencyKey: String,
) {
    companion object {
        private val KNOWN = setOf("chat", "to", "amount", "trigger", "idempotencyKey")
        private const val MAX_KEY_LENGTH = 128

        /** Reads one `{ chat, to, amount, trigger, idempotencyKey }`. A missing [trigger] is a refusal, not an error. */
        fun from(value: dynamic, where: String): PaymentRequest {
            require(value != null && value != undefined && jsTypeOf(value) == "object") { "$where must be an object" }
            val unknown = objectKeys(value).filterNot { it in KNOWN }
            require(unknown.isEmpty()) { "$where has unknown fields: ${unknown.joinToString()}" }
            val chat = stringField(value.chat, "$where.chat")
            val to = stringField(value.to, "$where.to")
            val key = stringField(value.idempotencyKey, "$where.idempotencyKey")
            require(key.length <= MAX_KEY_LENGTH) { "$where.idempotencyKey is longer than $MAX_KEY_LENGTH characters" }
            val amount = usdField(value.amount, "$where.amount") ?: throw IllegalArgumentException("$where.amount is required")
            require(amount.cents > 0) { "$where.amount must be more than $0.00" }
            return PaymentRequest(chat, to, amount, value.trigger, key)
        }

        private fun stringField(value: dynamic, name: String): String {
            require(jsTypeOf(value) == "string" && value.unsafeCast<String>().isNotBlank()) { "$name must be a non-empty string" }
            return value.unsafeCast<String>()
        }
    }
}

/** What `bot.send` resolves with, one per payee for `bot.sendMany`. */
@JsExport
class SendResult internal constructor(
    /** `"sent"`, `"refused"`, or `"unknown"` when the submit failed after the payment left the bot. */
    val status: String,
    val idempotencyKey: String,
    /** The payment's intent id (base58) once it was submitted; shared by every payee of one `sendMany`. */
    val intentId: String?,
    /** The refusal reason when [status] is `"refused"`. */
    val reason: String?,
    /** True when this key was seen before and this is the earlier result; nothing new was paid. */
    val replayed: Boolean,
) {
}

/** The `refused` event: one per payee, so a refused `sendMany` reports every key in the batch. */
@JsExport
class RefusedEvent internal constructor(
    val idempotencyKey: String,
    /** `dry-run`, `over-payment-cap`, `over-daily-cap`, `payee-not-in-chat` or `no-trigger`. */
    val reason: String,
    val chatId: String,
    val to: String,
    val amount: Usd,
)

/** The user ids in a chat, read fresh before each payment. */
internal fun interface ChatRoster {
    suspend fun members(chatId: String): Set<String>
}

/** Signs and submits one intent paying every request in the batch. Returns the intent id. */
internal fun interface PaymentSubmitter {
    suspend fun submit(payments: List<PaymentRequest>): String
}

/**
 * Thrown by a [PaymentSubmitter] that failed before any signed bytes left the process, so the
 * payment certainly did not happen. Any other failure is treated as possibly submitted.
 */
internal class NotSubmittedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * The payment policy. A batch goes through, in order: argument checks (throw), idempotency, then
 * `no-trigger`, `payee-not-in-chat` (also a chat other than the trigger's), `over-payment-cap`,
 * `over-daily-cap` and last `dry-run`, so a
 * dry run reports a payment that would otherwise have been sent. The whole batch is checked before
 * anything is signed; one failing payee refuses all of them.
 *
 * Idempotency is in memory: a key that was sent, is in flight, or whose submit failed ambiguously
 * replays its earlier result and never pays again. A refusal does not use up the key. The cap check
 * and the reservation run with no suspension between them, so concurrent sends can't both fit
 * under the cap.
 */
internal class Payments(
    private val config: PolicyConfig,
    private val triggers: Triggers,
    private val roster: ChatRoster,
    private val submitter: PaymentSubmitter,
    private val now: () -> Double,
    private val onRefused: (RefusedEvent) -> Unit,
) {
    private val ledger = mutableMapOf<String, Deferred<SendResult>>()
    private val spends = ArrayDeque<Spend>()

    private class Spend(val atMillis: Double, val cents: Long, val keys: Set<String>)

    suspend fun send(batch: List<PaymentRequest>): List<SendResult> {
        require(batch.isNotEmpty()) { "sendMany() takes at least one payment" }
        require(batch.size <= MAX_BATCH) { "sendMany() takes at most $MAX_BATCH payments, got ${batch.size}" }
        val keys = batch.map { it.idempotencyKey }
        require(keys.toSet().size == keys.size) { "each payment in a batch needs its own idempotencyKey" }
        require(batch.map { it.to }.toSet().size == batch.size) { "a batch can pay each user once" }
        // The intent names one chat in its GroupPayment metadata, so a batch stays in one chat.
        require(batch.map { it.chat }.toSet().size == 1) { "a batch pays users in one chat" }

        replayOrNull(batch)?.let { return it }

        if (batch.any { !triggers.isIssued(it.trigger) }) return refuse(batch, RefusalReason.NoTrigger)

        val members = batch.map { it.chat }.distinct().associateWith { roster.members(it) }

        // Nothing below suspends until submit, so the checks and the reservation see one state.
        replayOrNull(batch)?.let { return it }
        val total = batch.fold(0L) { sum, p -> sum + p.amount.cents }
        val reason = when {
            batch.any { it.to !in members.getValue(it.chat) || it.leavesTriggerChat() } -> RefusalReason.PayeeNotInChat
            batch.any { it.amount.cents > config.maxPerPayment.cents } -> RefusalReason.OverPaymentCap
            spentInWindow() + total > config.maxPerDay.cents -> RefusalReason.OverDailyCap
            config.dryRun -> RefusalReason.DryRun
            else -> null
        }
        if (reason != null) return refuse(batch, reason)

        val outcome = CompletableDeferred<SendResult>()
        keys.forEach { ledger[it] = outcome }
        val spend = Spend(now(), total, keys.toSet())
        spends.addLast(spend)

        val intentId = try {
            submitter.submit(batch)
        } catch (e: NotSubmittedException) {
            keys.forEach { ledger.remove(it) }
            spends.remove(spend)
            outcome.completeExceptionally(e)
            throw e
        } catch (e: Throwable) {
            // It may have landed: keep the keys and the spend so neither a repeat nor the cap can pay it twice.
            outcome.complete(SendResult("unknown", keys.first(), null, null, replayed = false))
            throw e
        }
        outcome.complete(SendResult("sent", keys.first(), intentId, null, replayed = false))
        return keys.map { SendResult("sent", it, intentId, null, replayed = false) }
    }

    /** A payment to a chat other than the one its trigger came from. */
    private fun PaymentRequest.leavesTriggerChat(): Boolean =
        trigger.unsafeCast<TriggerRef>().chatId.let { it != null && it != chat }

    /** The earlier results when every key in [batch] is known; throws if only some are. */
    private suspend fun replayOrNull(batch: List<PaymentRequest>): List<SendResult>? {
        val known = batch.filter { it.idempotencyKey in ledger }
        if (known.isEmpty()) return null
        require(known.size == batch.size) {
            "some idempotency keys in this batch were already used (${known.joinToString { it.idempotencyKey }}); " +
                "nothing was paid, send the new payments in a batch of their own"
        }
        return batch.map { request ->
            val earlier = ledger.getValue(request.idempotencyKey).await()
            // Every key of a batch shares one outcome, recorded under the first key; re-key it for this payee.
            SendResult(earlier.status, request.idempotencyKey, earlier.intentId, earlier.reason, replayed = true)
        }
    }

    private fun refuse(batch: List<PaymentRequest>, reason: RefusalReason): List<SendResult> = batch.map {
        onRefused(RefusedEvent(it.idempotencyKey, reason.wire, it.chat, it.to, it.amount))
        SendResult("refused", it.idempotencyKey, null, reason.wire, replayed = false)
    }

    private fun spentInWindow(): Long {
        val cutoff = now() - DAY_MILLIS
        while (spends.isNotEmpty() && spends.first().atMillis <= cutoff) spends.removeFirst()
        return spends.sumOf { it.cents }
    }

    companion object {
        /** `SendPublicMultiPayment` takes 2 to 10 payees in one intent; one payee is a `SendPublicPayment`. */
        const val MAX_BATCH = 10
        const val DAY_MILLIS = 24 * 60 * 60 * 1000.0
    }
}
