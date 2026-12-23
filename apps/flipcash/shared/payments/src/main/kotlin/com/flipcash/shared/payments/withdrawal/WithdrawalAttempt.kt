package com.flipcash.shared.payments.withdrawal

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
 * One conversion the user reviewed: exactly [quarks] of [from], which delivered [proceedsUsdMicros]
 * after its sell fee when it was priced.
 */
data class AuthorizedSell(
    val from: Mint,
    val quarks: Long,
    val proceedsUsdMicros: Long,
)

/**
 * The money one review authorises, all of it in the units that are signed. A submit sells exactly
 * [sells], debits exactly [grossUsdMicros] and pays out exactly [netUsdMicros], or it stops: nothing is
 * resized or replanned after the swipe. Built by [WithdrawalAuthorizer].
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
) {
    /** The USDC the destination receives, as signed. */
    val netUsdMicros: Long get() = grossUsdMicros - feeUsdMicros

    /** [netUsdMicros] as the card and receipt show it. Q45 compares this figure. */
    val netUsdcCents: Long get() = WithdrawalUsdc.centsOfUsd(netUsdMicros)

    /** The amount the shipped `Withdrawal` event reports. */
    internal fun analyticsAmount(): LocalFiat = LocalFiat(
        underlyingTokenAmount = Fiat(grossUsdMicros, CurrencyCode.USD),
        nativeAmount = Fiat(amountMicros, currency),
        rate = Rate(fx, currency),
        mint = Mint.usdf,
    )
}

/** How far a recorded sell is known to have got. */
enum class WithdrawalSellState {
    /** The record was written before the call, so the server may have it. It is never started again. */
    Dispatched,

    /** Final on chain, but the balances read so far may predate it. */
    Finalized,

    /** A later balance read shows its proceeds, so Dollars can be trusted again. */
    Settled,
}

/**
 * A sell of [AuthorizedSell.quarks] under ids chosen before the call. [heldQuarks] of [from] and
 * [dollarsUsdMicros] are the balances just before it, which is what proves the sale settled.
 */
data class WithdrawalSellRecord(
    val from: Mint,
    val swapId: SwapId,
    val fundingIntentId: List<Byte>,
    val quarks: Long,
    val proceedsUsdMicros: Long,
    val heldQuarks: Long,
    val dollarsUsdMicros: Long,
    val state: WithdrawalSellState = WithdrawalSellState.Dispatched,
) {
    /**
     * Whether balances read after the sale include it. The Dollars rising by the priced proceeds is
     * proof on its own, because a refresh keeps the cached quarks of an account the server leaves out.
     * Otherwise (the pool moved, or Dollars were spent since) both balances must have moved.
     */
    fun settledBy(heldQuarksNow: Long, dollarsUsdMicrosNow: Long): Boolean =
        dollarsUsdMicrosNow >= dollarsUsdMicros + proceedsUsdMicros ||
            (dollarsUsdMicrosNow != dollarsUsdMicros && heldQuarksNow <= heldQuarks - quarks)
}

/** The Dollars to USDC withdrawal, under ids chosen before the call. What it signs is the authorization. */
data class WithdrawalSendRecord(
    val swapId: SwapId,
    val fundingIntentId: List<Byte>,
)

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
}

/**
 * How an attempt ended. [failure] is null when it was sent. [reported] is set once its outcome has
 * been handed to a caller to report, so analytics hear about it once.
 */
data class WithdrawalResult(
    val authorization: WithdrawalAuthorization,
    val startedAtMillis: Long,
    val failure: WithdrawalFailure? = null,
    val completedSells: Int = 0,
    val balanceAtOrBelowFee: Boolean = false,
    val reported: Boolean = false,
)
