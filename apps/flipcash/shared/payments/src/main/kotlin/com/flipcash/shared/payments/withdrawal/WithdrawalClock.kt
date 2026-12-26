package com.flipcash.shared.payments.withdrawal

import javax.inject.Inject

/** Wall-clock time for the records a withdrawal keeps. A seam so a test moves time without waiting. */
fun interface WithdrawalClock {
    fun nowMillis(): Long

    data object System : WithdrawalClock {
        override fun nowMillis(): Long = java.lang.System.currentTimeMillis()
    }
}

internal class SystemWithdrawalClock @Inject constructor() : WithdrawalClock {
    override fun nowMillis(): Long = WithdrawalClock.System.nowMillis()
}
