package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorizer
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.PublicKey

/**
 * The real [WithdrawGateway]: one owner, one destination, fixed when the review opened. Reads go to
 * [WithdrawalAuthorizer]; the swipe and its follow-ups go to [WithdrawSubmission]. Nothing here sizes,
 * signs or prices anything.
 */
internal class WithdrawGatewayImpl(
    private val authorizer: WithdrawalAuthorizer,
    private val submission: WithdrawSubmission,
    private val owner: AccountCluster,
    private val destination: PublicKey,
    private val destinationOwner: PublicKey,
) : WithdrawGateway {
    override suspend fun authorize(
        reviewed: WithdrawalFundingInputs,
        amountMicros: Long,
    ): Result<WithdrawalAuthorization> =
        authorizer.authorize(owner, reviewed, amountMicros, destination, destinationOwner)

    override suspend fun refresh(currency: CurrencyCode): Result<WithdrawalFundingInputs> =
        authorizer.review(owner, currency)

    override suspend fun submit(authorization: WithdrawalAuthorization, swipedAtMillis: Long): WithdrawalOutcome =
        submission.submit(authorization, owner, swipedAtMillis)

    override suspend fun checkStatus(authorizationId: String): WithdrawalOutcome =
        submission.checkStatus(owner, authorizationId)

    override suspend fun seen(outcome: WithdrawalOutcome) = submission.seen(owner, outcome)
}
