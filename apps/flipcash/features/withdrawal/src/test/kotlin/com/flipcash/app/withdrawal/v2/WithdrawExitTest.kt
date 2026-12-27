package com.flipcash.app.withdrawal.v2

import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.getcode.solana.keys.Mint
import org.junit.Test
import kotlin.test.assertEquals

/**
 * The flow asks to leave from several places (Done, a closed receipt, a blocked entry, the amount step's back),
 * and two of them can fire for one exit. A second pop would take the person past Money.
 */
class WithdrawExitTest {
    private var top: NavKey? = AppRoute.Transfers.Withdrawal(preselectedMint = null)
    private var pops = 0

    private val exit = WithdrawExit(top = { top }, pop = { pops++ })

    @Test
    fun `leaving pops the Withdraw entry once`() {
        exit.leave()
        assertEquals(1, pops)
    }

    @Test
    fun `a second ask to leave does nothing`() {
        exit.leave()
        exit.leave()
        assertEquals(1, pops)
    }

    @Test
    fun `an ask that arrives after Money is already showing does not pop it`() {
        top = AppRoute.Tabs.Wallet
        exit.leave()
        assertEquals(0, pops)
    }

    @Test
    fun `leaving a restored Dollars withdrawal keeps its opener`() {
        val opener = AppRoute.Token.Info(Mint.usdf)
        val stack = mutableListOf<NavKey>(AppRoute.Tabs.Wallet, opener, AppRoute.Transfers.Withdrawal(Mint.usdf))
        val exit = WithdrawExit(top = { stack.last() }, pop = { stack.removeAt(stack.lastIndex) })
        exit.leave()
        exit.leave()
        assertEquals(opener, stack.last())
    }
}
