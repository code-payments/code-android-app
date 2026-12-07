package com.flipcash.app.session.internal.delegates

import com.flipcash.app.session.internal.SessionStateHolder
import com.flipcash.app.tokens.DepositWait
import com.flipcash.app.tokens.UsdcDepositSweep
import com.flipcash.libs.coroutines.TestDispatcherProvider
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test

/**
 * The armed deposit wait and the bill it leaves belong to the account that copied the address. A
 * logout or account switch ends them; a pause for the background only stops the sweep.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DepositDelegateTest {

    private val sweep = mockk<UsdcDepositSweep>(relaxed = true)
    private val wait = mockk<DepositWait>(relaxed = true)

    private val delegate = DepositDelegate(
        stateHolder = SessionStateHolder(),
        purchaseMethodController = mockk(relaxed = true),
        usdcSweep = sweep,
        depositWait = wait,
        userManager = mockk(relaxed = true),
        resources = mockk(relaxed = true),
        analytics = mockk(relaxed = true),
        dispatchers = TestDispatcherProvider(UnconfinedTestDispatcher()),
    )

    @Test
    fun `ending the session stops the sweep and clears the wait and its bill`() {
        delegate.endSession()

        verify(exactly = 1) { sweep.cancel() }
        verify(exactly = 1) { wait.reset() }
    }

    @Test
    fun `pausing for the background keeps the credit watch and leaves the wait armed`() {
        delegate.pauseSweep()

        verify(exactly = 1) { sweep.pause() }
        verify(exactly = 0) { sweep.cancel() }
        verify(exactly = 0) { wait.reset() }
    }
}
