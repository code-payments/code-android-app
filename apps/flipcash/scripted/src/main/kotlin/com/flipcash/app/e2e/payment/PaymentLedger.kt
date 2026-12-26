package com.flipcash.app.e2e.payment

import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.flipcash.app.e2e.ScriptedResponder
import com.getcode.solana.keys.Hash
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString
import java.security.SecureRandom

/** The pseudo-method a public payment's `SubmitIntent` stream is scripted and logged under. */
internal const val SUBMIT_INTENT_PAYMENT = "ocp.transaction.v1.Transaction/SubmitIntentPayment"

/**
 * The request-pay session's payment state. It lives in `ScriptedState.featureState` and is read
 * and written only under the responder's lock. It holds public values only: ids, served rate
 * messages, accounts and the server's nonce.
 */
internal class PaymentLedger(
    val chatId: ByteString,
    val requestId: ByteString,
    val creatorOwner: PublicKey,
    val vmAuthority: PublicKey,
    val quarks: Long,
    val nativeAmount: Double,
    val payingDwellMs: Long,
) {
    private val random = SecureRandom()
    private val issued = mutableSetOf<ByteString>()
    private val paid = mutableSetOf<ByteString>()
    private val servedRates = mutableSetOf<ByteString>()
    private var holder: Any? = null
    private var release: (() -> Unit)? = null
    private var releasedEarly = false

    /** A payment that passed rules 1 to 9. [takeAdmitted] reads it under the same lock as the admission. */
    internal var admitted: PendingPayment? = null

    fun takeAdmitted(): PendingPayment? = admitted.also { admitted = null }

    /**
     * When set, the Paying hold releases itself after this many milliseconds: manual launches
     * only. A UI test leaves it null and calls [releasePayment] once it sees Paying.
     */
    var releaseAfterMs: Long? = null

    /** Under Android's 15-second idle limit on the submission stream. Tests shorten it. */
    var holdTimeoutMs = 12_000L

    /** The payer once the payment has settled; paid reads answer from this. */
    var paidBy: Common.UserId? = null
        private set
    val paidIntentId: ByteString? get() = paid.singleOrNull()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun issue(): ByteString = ByteString.copyFrom(randomBytes(32)).also { issued += it }

    /** Call with every rate message a `StreamLiveMintData` response serves, before it is sent. */
    fun recordServedRate(rate: Currency.VerifiedCoreMintFiatExchangeRate) {
        servedRates += rate.toByteString()
    }

    fun isServed(rate: Currency.VerifiedCoreMintFiatExchangeRate) = rate.toByteString() in servedRates

    fun isPayable(intentId: ByteString) = intentId in issued && intentId !in paid

    fun isSettleable(intentId: ByteString) = isPayable(intentId) && paidBy == null

    fun settle(intentId: ByteString, payer: Common.UserId): Boolean {
        if (!isSettleable(intentId)) return false
        paid += intentId
        paidBy = payer
        return true
    }

    /**
     * Makes [owner] the one open payment stream, from admission until it settles or ends. False
     * while another stream holds it, so overlapping streams are refused instead of racing.
     */
    fun claim(owner: Any): Boolean {
        if (holder != null && holder !== owner) return false
        holder = owner
        return true
    }

    /**
     * Holds [owner]'s verified payment until [releasePayment]. Returns true when a release came
     * first.
     */
    fun hold(owner: Any, onRelease: () -> Unit): Boolean {
        if (releasedEarly) return true.also { releasedEarly = false }
        holder = owner
        release = onRelease
        return false
    }

    /** Drops [owner]'s claim and hold. Another stream's stay, so a rejected stream cannot clear them. */
    fun dropHold(owner: Any) {
        if (holder === owner) holder = null.also { release = null }
    }

    /**
     * A release with no payment held yet applies to the next payment that passes rule 10. The
     * claim stays until the released stream settles.
     */
    fun releaseOrLatch(): (() -> Unit)? =
        release?.also { release = null } ?: null.also { releasedEarly = true }
}

/** One admitted payment: the accounts rules 5 and 6 checked and the nonce the server handed out. */
internal class PendingPayment(
    val intentId: ByteString,
    val owner: ByteString,
    val source: PublicKey,
    val destination: PublicKey,
    val quarks: Long,
    val nonce: PublicKey,
    val blockhash: Hash,
    val mint: Mint = Mint.usdf,
)

/**
 * Releases the Paying hold. A UI test calls it once it sees Paying, which can be before the
 * signatures arrive; that release then applies as soon as rule 10 passes.
 */
internal fun ScriptedResponder.releasePayment() {
    withState { (featureState as? PaymentLedger)?.releaseOrLatch() }?.invoke()
}
