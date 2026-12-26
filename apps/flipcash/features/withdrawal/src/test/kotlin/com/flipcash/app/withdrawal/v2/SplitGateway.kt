package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorization
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalOutcome
import io.mockk.coEvery
import io.mockk.mockk

/** The two halves of a swipe as separate calls, so a test can script and hold each one. */
internal interface SplitGateway : WithdrawGateway {
    suspend fun authorize(reviewed: WithdrawalFundingInputs, amountMicros: Long): Result<WithdrawalAuthorization>

    suspend fun submit(authorization: WithdrawalAuthorization, swipedAtMillis: Long): WithdrawalOutcome
}

internal fun splitGateway(): SplitGateway = mockk<SplitGateway>(relaxed = true).also { gateway ->
    coEvery { gateway.withdraw(any(), any(), any(), any()) } coAnswers {
        val onAuthorized = arg<(String) -> Unit>(3)
        val swipedAt = arg<Long>(2)
        gateway.authorize(firstArg(), secondArg()).map {
            onAuthorized(it.id)
            gateway.submit(it, swipedAt)
        }
    }
}
