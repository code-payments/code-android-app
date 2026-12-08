package com.flipcash.app.core.backup

/**
 * When the Access Key prompt may present (spec A2), with no platform types so
 * `test-vectors/access_key_funding.json` runs it as is. Nothing here is stored or latched: every
 * answer is read from the inputs of the moment.
 */
object AccessKeyFunding {

    /** One cent of Dollars (USDF, 6 decimals) in quarks: the least that counts as funded (ak-hold-05). */
    val UsdfMinQuarks: ULong = 10_000uL

    /** One token the account holds: its mint (base58) and raw quarks. */
    data class Holding(val mint: String, val quarks: ULong)

    /**
     * Whether [holdings] fund the account: Dollars from [UsdfMinQuarks], any other token above zero.
     * Raw quarks are compared, never a fiat estimate. [usdfMint] is the Dollars mint, base58.
     */
    fun isFunded(holdings: Iterable<Holding>, usdfMint: String): Boolean = holdings.any {
        if (it.mint == usdfMint) it.quarks >= UsdfMinQuarks else it.quarks > 0u
    }

    /** Everything the prompt's decision reads, taken at one moment. */
    data class Presentation(
        /** The account's backup record says it is backed up (a missing record reads as backed up). */
        val backedUp: Boolean,
        /** This session has loaded balances from the server; a cached balance is not used. */
        val firstLoadDone: Boolean,
        /** The Groups root is idle, or the app just foregrounded and nothing blocks it. */
        val atPresentationPoint: Boolean,
        /** A request payment's wallet sheet is open or its result is being applied. */
        val paymentInFlight: Boolean,
        /** A pending top-up record exists, so a payment was cut short by a kill. */
        val pendingTopUpRecord: Boolean,
        /** A payment just ended and the balance refresh that follows its result hasn't arrived. */
        val balanceRefreshOwed: Boolean,
        val holdings: List<Holding>,
    ) {
        /** Whether an input that could still change the answer is outstanding. */
        val isUndetermined: Boolean
            get() = !backedUp && (!firstLoadDone || paymentInFlight || pendingTopUpRecord || balanceRefreshOwed)
    }

    /**
     * Whether the account is owed the prompt wherever the user is: not backed up, the first server
     * balance loaded, no payment settling its balance, and funded now.
     */
    fun isEligible(input: Presentation, usdfMint: String): Boolean =
        !input.backedUp &&
            input.firstLoadDone &&
            !input.paymentInFlight &&
            !input.pendingTopUpRecord &&
            !input.balanceRefreshOwed &&
            isFunded(input.holdings, usdfMint)

    /** Whether the prompt presents now: eligible, at a presentation point. */
    fun shouldPresent(input: Presentation, usdfMint: String): Boolean =
        input.atPresentationPoint && isEligible(input, usdfMint)
}
