package com.flipcash.app.withdrawal.v2

import com.flipcash.shared.payments.withdrawal.WithdrawSubmission
import com.flipcash.shared.payments.withdrawal.WithdrawalAvailability
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalAuthorizer
import com.getcode.opencode.model.financial.CurrencyCode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class WithdrawGatewayTest {
    private val authorizer = mockk<WithdrawalAuthorizer>()
    private val submission = mockk<WithdrawSubmission>()

    private fun gateway() = WithdrawGatewayImpl(
        authorizer, submission, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
    )

    @Test
    fun `a read for the card has Dollars only while mixed withdrawals are off`() = runTest {
        val held = WithdrawalFundingInputs(
            CurrencyCode.USD, 2, 250_000, listOf(dollars(4_000_000), token("jeffy", 6_000_000)), AT_PAR,
        )
        coEvery { authorizer.review(any(), any()) } returns Result.success(held)
        every { submission.availability() } returns WithdrawalAvailability.DollarsOnly
        assertEquals(listOf(dollars(4_000_000)), gateway().refresh(CurrencyCode.USD).getOrThrow().balances)

        every { submission.availability() } returns WithdrawalAvailability.All
        assertEquals(held, gateway().refresh(CurrencyCode.USD).getOrThrow())
    }
}
