package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorizer
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.solana.keys.PublicKey

/**
 * The real [WithdrawGateway]: one owner, one destination, fixed when the review opened. Reads go to
 * [WithdrawalAuthorizer]; the swipe and its follow-ups go to [WithdrawSubmission]. Nothing here sizes,
 * signs or prices anything. A read for the card has only what may be spent now; the authorizer reads every
 * balance again for itself.
 */
internal class WithdrawGatewayImpl(
    private val authorizer: WithdrawalAuthorizer,
    private val submission: WithdrawSubmission,
    private val owner: AccountCluster,
    private val destination: PublicKey,
    private val destinationOwner: PublicKey,
) : WithdrawGateway {
    override suspend fun withdraw(
        reviewed: WithdrawalFundingInputs,
        amountMicros: Long,
        swipedAtMillis: Long,
        onAuthorized: (String) -> Unit,
    ): Result<WithdrawalOutcome> =
        submission.withdraw(owner, Fiat(amountMicros, reviewed.currency), swipedAtMillis, onAuthorized) {
            authorizer.authorize(owner, reviewed, amountMicros, destination, destinationOwner)
        }

    override suspend fun refresh(currency: CurrencyCode): Result<WithdrawalFundingInputs> =
        authorizer.review(owner, currency).map { it.spendable(submission.availability()) }

    override suspend fun checkStatus(authorizationId: String): WithdrawalOutcome =
        submission.checkStatus(owner, authorizationId)

    override suspend fun seen(outcome: WithdrawalOutcome) = submission.seen(owner, outcome)
}
