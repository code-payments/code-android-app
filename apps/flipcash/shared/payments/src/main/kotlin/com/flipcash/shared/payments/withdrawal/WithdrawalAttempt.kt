package com.flipcash.shared.payments.withdrawal

import com.flipcash.app.tokens.Rational
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58

/**
 * The account a withdrawal belongs to. The attempt is stored under it and only its keys sign, so a
 * sign-out or account switch in the middle can't move the attempt to another account.
 */
val AccountCluster.withdrawalAccount: String get() = authorityPublicKey.base58()

/**
 * One conversion the user reviewed: exactly [quarks] of [from], worth [soldUsdMicros] and delivering
 * [proceedsUsdMicros] after a sell fee of [sellFeeBps]. These stay the figures the review showed, however
 * often the sale is priced again. [sellFeeBps] and [soldUsdMicros] are null only on a record written before
 * they were kept. Nothing can be compared with such a record, so that review can't sell again.
 */
data class AuthorizedSell(
    val from: Mint,
    val quarks: Long,
    val proceedsUsdMicros: Long,
    val sellFeeBps: Int? = null,
    val soldUsdMicros: Long? = null,
) {
    /** The fee the review showed for this sale; null when the record doesn't say, or can't be right. */
    internal val feeUsdMicros: Long? get() = saleFee(soldUsdMicros, proceedsUsdMicros)
}

/** What a sale takes in fees. Null when that isn't recorded, or when no sale could have both figures. */
private fun saleFee(soldUsdMicros: Long?, proceedsUsdMicros: Long): Long? =
    soldUsdMicros?.takeIf { proceedsUsdMicros in 0..it }?.minus(proceedsUsdMicros)

/**
 * The money one review authorises, all of it in the units that are signed. A submit sells exactly
 * [sells] and sends at most [grossUsdMicros]: what the sales left in Dollars when it is less, and then only when the
 * net paid out is within 1% of [netUsdMicros] (see [WithdrawalApproval]), or it stops. Nothing is resized or replanned
 * after the swipe. Built by [WithdrawalAuthorizer].
 *
 * @property id names this review. Its outcome is kept under it, so only this submission reads it back.
 * @property account the [withdrawalAccount] that reviewed it, and the only one that may sign it.
 * @property amountMicros the amount entered, in [currency] micros, at [fx] units per USD.
 * @property dollarsUsdMicros how much of [grossUsdMicros] comes from Dollars held at review. The rest
 *   comes from [sells], in order.
 */
data class WithdrawalAuthorization(
    val id: String,
    val account: String,
    val currency: CurrencyCode,
    val amountMicros: Long,
    val fx: Double,
    val grossUsdMicros: Long,
    val feeUsdMicros: Long,
    val dollarsUsdMicros: Long,
    val sells: List<AuthorizedSell>,
    val destination: PublicKey,
    val destinationOwner: PublicKey,
    /**
     * Whether the balances this was planned over were read while an attempt with sales was still kept. Those
     * balances may not show a sale that was open then, so once that attempt has ended this review sells nothing:
     * it would sell again what the attempt already sold. Held in memory only, since a stored authorization is
     * already running or over.
     */
    val readOverAttempt: Boolean = false,
    /** Which rules [amountMicros] and [grossUsdMicros] were worked under. See [WithdrawalTerms]. */
    val terms: WithdrawalTerms = WithdrawalTerms.AmountIncludesFees,
    /**
     * The amount entered, in USD micros at the rate it was reviewed at. A tagged record keeps it, so that the send
     * is checked against it exactly. Never above [grossUsdMicros] is a record that fails closed.
     */
    val amountUsdMicros: Long = grossUsdMicros,
    /**
     * The Dollars in the balances this was planned from: what the credit-lag hold was evaluated on, and what every
     * sale of this swipe is recorded as made over. Null on a record from before it was kept.
     */
    val plannedDollarsUsdMicros: Long? = null,
) {
    /** The USDC the destination receives, as signed. */
    val netUsdMicros: Long get() = grossUsdMicros - feeUsdMicros

    /** [netUsdMicros] as the card and receipt show it. Q45 compares this figure. */
    val netUsdcCents: Long get() = WithdrawalUsdc.centsOfUsd(netUsdMicros)

    /** The conversion fee the review showed, over every sell. Null when the record's fees can't be added up. */
    internal val reviewedFeesUsdMicros: Long?
        get() = sells.fold(0L) { sum, sell ->
            val fee = sell.feeUsdMicros ?: 0L
            if (fee > Long.MAX_VALUE - sum) return null
            sum + fee
        }

    /** The send, for the amount entered. Null when [rate] isn't the reviewed one, which only a new review can change. */
    internal fun send(rate: Rate): ApprovedSend? =
        if (rate.fx == fx) ApprovedSend(grossUsdMicros, signedNativeMicros(rate.fx), feeUsdMicros, rate) else null

    /** What the send is signed with as its native amount: see [WithdrawalPricing.signedNativeMicros]. */
    private fun signedNativeMicros(fx: Double): Long =
        Rational.fromRate(fx)?.let { WithdrawalPricing.signedNativeMicros(grossUsdMicros, amountMicros, it) } ?: amountMicros

    /** The amount the shipped `Withdrawal` event reports: the send, in USD and in the figure it is signed with. */
    internal fun analyticsAmount(): LocalFiat = LocalFiat(
        underlyingTokenAmount = Fiat(grossUsdMicros, CurrencyCode.USD),
        nativeAmount = Fiat(signedNativeMicros(fx), currency),
        rate = Rate(fx, currency),
        mint = Mint.usdf,
    )
}

/**
 * The rules a kept withdrawal's figures were worked under (B9). A record that reads as neither is unreadable.
 */
enum class WithdrawalTerms(internal val tag: String?) {
    /** The amount entered is the whole of what is taken, conversion fees included. Written by this build. */
    AmountIncludesFees("amount_includes_fees"),

    /** Written by an earlier build, with no tag: settled on its stored figures and never priced again. */
    Untagged(null),
}

/** How far a recorded sell is known to have got. */
enum class WithdrawalSellState {
    /** The record was written before the call, so the server may have it. It is never started again. */
    Dispatched,

    /** Final on chain, but the balances read so far may predate it. */
    Finalized,

    /**
     * Only on records written by earlier builds, which took a balance that moved by about the right amount for
     * the sale's proceeds. A deposit looks the same, so it counts for no more than [Finalized].
     */
    Settled,

    /**
     * GetSwap reported it FINALIZED under exactly the terms that were signed. On a server that credits a sale
     * before it reports it final, a balance read that starts after such an answer includes the proceeds, so each
     * balance read after a sale is preceded by one. A read that is already under way, or one served from a lagging
     * copy, may still not show them: this says nothing about any balance read so far.
     */
    Proven,
}

/**
 * What the record says about paying one swap. Only [WithdrawalStore.allowFunding] and [WithdrawalStore.letGo]
 * change it, so that paying for a swap and giving up on it can never both happen.
 */
data class WithdrawalSwapFunding(
    /**
     * False from before the server is asked to start the swap, and true from before its funding is signed, for
     * good. So false says that nothing was signed. Null on a record that predates it, which says nothing.
     */
    val maySign: Boolean? = null,

    /** The swap was given up on. Nothing pays for it any more, whatever the server later shows. */
    val released: Boolean = false,
) {
    /** Nothing was signed and nothing will be, so the record only has to be cleared. */
    internal val isLetGo: Boolean get() = released && maySign == false

    internal companion object {
        /** A swap nobody has been asked to start yet. */
        val NotSigned = WithdrawalSwapFunding(maySign = false)
    }
}

/** A swap the record names: one of the sales, or the send. */
internal interface WithdrawalSwapRecord {
    val swapId: SwapId
    val fundingIntentId: List<Byte>
    val funding: WithdrawalSwapFunding
}

internal fun WithdrawalSwapRecord.isSameSwap(other: WithdrawalSwapRecord): Boolean =
    swapId == other.swapId && fundingIntentId == other.fundingIntentId

/**
 * A sell of [AuthorizedSell.quarks] under ids chosen before the call. It was priced at [soldUsdMicros],
 * delivering [proceedsUsdMicros]. When it may have been signed at more than one price, these are the ones with
 * the highest fee. [soldUsdMicros] is null on a record written before it was kept. [heldQuarks] of [from] and
 * [dollarsUsdMicros] are the balances just before it. How far a balance has moved since says nothing about this
 * sale, but a balance that still equals [dollarsUsdMicros] shortly after it is final hasn't shown its proceeds yet:
 * [WithdrawalHeldSales] keeps that figure for [WithdrawalAuthorizer] when a result releases the sale.
 */
data class WithdrawalSellRecord(
    val from: Mint,
    override val swapId: SwapId,
    override val fundingIntentId: List<Byte>,
    val quarks: Long,
    val proceedsUsdMicros: Long,
    val heldQuarks: Long,
    val dollarsUsdMicros: Long,
    val state: WithdrawalSellState = WithdrawalSellState.Dispatched,
    val soldUsdMicros: Long? = null,
    override val funding: WithdrawalSwapFunding = WithdrawalSwapFunding(),
) : WithdrawalSwapRecord {
    /** The highest conversion fee it may have been charged; null when the record doesn't say, or can't be right. */
    internal val feeUsdMicros: Long? get() = saleFee(soldUsdMicros, proceedsUsdMicros)
}

/** The Dollars to USDC withdrawal, under ids chosen before the call. What it signs is the authorization. */
data class WithdrawalSendRecord(
    override val swapId: SwapId,
    override val fundingIntentId: List<Byte>,
    /** The Dollars this send was signed for, fee included; null on a record that predates it, which is the approved send. */
    val sendUsdMicros: Long? = null,
    override val funding: WithdrawalSwapFunding = WithdrawalSwapFunding(),
) : WithdrawalSwapRecord

/**
 * A swipe and everything it may have started. [sells] is a prefix of the authorised sells: a sell with
 * a record may have reached the server.
 */
data class WithdrawalAttempt(
    val startedAtMillis: Long,
    val authorization: WithdrawalAuthorization,
    val sells: List<WithdrawalSellRecord> = emptyList(),
    val withdrawal: WithdrawalSendRecord? = null,
) {
    /** Sells known to be final. Any at all makes a failure a partial conversion (4.3d). */
    val completedSells: Int get() = sells.count { it.state != WithdrawalSellState.Dispatched }

    /** Whether the review needs a sale, however many have already run. */
    internal val isMixed: Boolean get() = authorization.sells.isNotEmpty()

    /** The first final sell whose Dollars may not be in the balance yet, or -1. */
    internal val firstUnproven: Int
        get() = sells.indexOfFirst {
            it.state == WithdrawalSellState.Finalized || it.state == WithdrawalSellState.Settled
        }

    internal val legs: List<WithdrawalSwapRecord> get() = sells + listOfNotNull(withdrawal)

    /** The swap that may still be in flight: the send, or else the last sale until it is known to be final. */
    internal val inFlight: WithdrawalSwapRecord?
        get() = withdrawal ?: sells.lastOrNull()?.takeIf { it.state == WithdrawalSellState.Dispatched }

    /** Whether one of its swaps was let go, so nothing more is sold, sent or paid for. */
    internal val isReleased: Boolean get() = legs.any { it.funding.released }

    /** Whether this is the swipe [other] records, however far each has got. */
    internal fun isSameSwipe(other: WithdrawalAttempt): Boolean =
        startedAtMillis == other.startedAtMillis && authorization.id == other.authorization.id

    /** This attempt with [funding] on [swap], which is the last one unless another is named. */
    internal fun withFunding(funding: WithdrawalSwapFunding, swap: WithdrawalSwapRecord = legs.last()): WithdrawalAttempt =
        copy(
            sells = sells.map { if (it.isSameSwap(swap)) it.copy(funding = funding) else it },
            withdrawal = withdrawal?.let { if (it.isSameSwap(swap)) it.copy(funding = funding) else it },
        )

    /** This attempt with what [stored] says about paying each swap the two share, whatever this copy of it says. */
    internal fun caughtUp(stored: WithdrawalAttempt?): WithdrawalAttempt {
        if (stored == null || !isSameSwipe(stored)) return this
        fun WithdrawalSwapRecord.stored() = stored.legs.firstOrNull { it.isSameSwap(this) }?.funding ?: funding
        return copy(
            sells = sells.map { it.copy(funding = it.stored()) },
            withdrawal = withdrawal?.let { it.copy(funding = it.stored()) },
        )
    }
}

/**
 * What a result that let go of final sales remembers, so a new review isn't planned over balances that haven't
 * caught up with them. A sale being final doesn't mean the account list or the vaults show its proceeds yet,
 * and a withdrawal that ends first has no attempt left to remind anyone. [dollarsBeforeUsdMicros] are the Dollars
 * each of those sales was made over, [soldTokens] are the tokens they sold and how much of each was held just
 * before, and [releasedAtMillis] is when the result was written. While the Dollars still equal one of them, or a
 * sold token still shows at least what it was held at, within a minute of that time on either side (the clock can step back), the
 * proceeds are taken as not there yet and a review that would sell again is outdated. A record written before
 * [soldTokens] were kept has none, and is held by the Dollars alone.
 */
data class WithdrawalHeldSales(
    val releasedAtMillis: Long,
    val dollarsBeforeUsdMicros: List<Long>,
    val soldTokens: List<WithdrawalHeldToken> = emptyList(),
)

/** A token a released sale sold, and the [heldQuarks] of it the account held just before that sale. */
data class WithdrawalHeldToken(
    val from: Mint,
    val heldQuarks: Long,
)

/**
 * How the swipe at [startedAtMillis] ended. [failure] is null when it was sent. [reported] is set once its
 * outcome is in analytics, and [seen] once a screen has shown it. Until both are, an outcome lost with
 * the process is delivered again. [heldSales] is set on a failure that let go of final sales.
 */
data class WithdrawalResult(
    val authorization: WithdrawalAuthorization,
    val startedAtMillis: Long,
    val failure: WithdrawalFailure? = null,
    val completedSells: Int = 0,
    val balanceAtOrBelowFee: Boolean = false,
    val reported: Boolean = false,
    val seen: Boolean = false,
    val heldSales: WithdrawalHeldSales? = null,
    /** The Dollars the withdrawal was sent for, fee included; null when none was sent, or on a row from before it was kept. */
    val sentUsdMicros: Long? = null,
) {
    /** The net the receipt shows: what was sent less the flat fee, the approved net when the row kept no figure. */
    val sentNetUsdMicros: Long get() = (sentUsdMicros ?: authorization.grossUsdMicros) - authorization.feeUsdMicros

    /** It moved money, so this authorization never runs again and nothing replaces this result. */
    val isFinal: Boolean get() = failure == null || completedSells > 0
}
