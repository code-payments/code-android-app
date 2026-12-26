package com.flipcash.shared.payments.withdrawal

import kotlinx.coroutines.delay
import javax.inject.Inject
import kotlin.time.Duration

/**
 * The wait between two reads of a balance that is short after a sale. It is a seam so a test steps through the
 * reads without sleeping, and can change the world (sign out, deposit, restart) while the executor waits.
 */
fun interface WithdrawalPause {
    suspend fun pause(interval: Duration)

    /** Really waits, and stops when the swipe is cancelled. */
    data object Delay : WithdrawalPause {
        override suspend fun pause(interval: Duration) = delay(interval)
    }
}

internal class DelayingWithdrawalPause @Inject constructor() : WithdrawalPause {
    override suspend fun pause(interval: Duration) = WithdrawalPause.Delay.pause(interval)
}
