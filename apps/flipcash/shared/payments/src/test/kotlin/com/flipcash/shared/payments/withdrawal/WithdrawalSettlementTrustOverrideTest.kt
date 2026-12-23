package com.flipcash.shared.payments.withdrawal

import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What the app gets from [WithdrawalSettlementTrustModule] with and without a debug hook bound. */
class WithdrawalSettlementTrustOverrideTest {
    @Test
    fun `no hook leaves the shipped trust unattested`() {
        val trust = WithdrawalSettlementTrustModule.provideWithdrawalSettlementTrust(Optional.empty())
        assertSame(WithdrawalSettlementTrust.Unattested, trust)
        assertFalse(trust.attested())
    }

    @Test
    fun `the default argument is the shipped trust`() {
        assertFalse(WithdrawalSettlementTrustModule.provideWithdrawalSettlementTrust().attested())
    }

    @Test
    fun `a hook that says no keeps conversions paused`() {
        val trust = WithdrawalSettlementTrustModule.provideWithdrawalSettlementTrust(
            Optional.of(WithdrawalSettlementTrustOverride { false }),
        )
        assertFalse(trust.attested())
    }

    @Test
    fun `a hook that says yes is attested, and is asked again every time`() {
        var serving = true
        val trust = WithdrawalSettlementTrustModule.provideWithdrawalSettlementTrust(
            Optional.of(WithdrawalSettlementTrustOverride { serving }),
        )
        assertTrue(trust.attested())
        serving = false
        assertFalse(trust.attested(), "trust ends with the condition that granted it")
        serving = true
        assertTrue(trust.attested())
    }
}
