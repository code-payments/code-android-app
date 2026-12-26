package com.flipcash.app.withdrawal.v2

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.getcode.navigation.core.LocalCodeNavigator
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Withdraw v2 as a destination of the app's own navigation, opened by the Money actions
 * ([AppRoute.Transfers.Withdrawal] with no preselected currency). MainActivity already provides the theme,
 * the system settings and the tray host, so this adds nothing around [WithdrawFlowScreen].
 *
 * Leaving pops this one entry, so Done, back, close and a blocked entry all land on whatever opened it.
 */
@Composable
fun WithdrawFlowHost() {
    val navigator = LocalCodeNavigator.current
    val exit = remember(navigator) {
        WithdrawExit(top = { navigator.lastItem }, pop = navigator::pop)
    }
    WithdrawFlowScreen(onExit = exit::leave)
}

/**
 * The flow asks to leave from several places (Done, back, a refused first read, an earlier withdrawal). Each
 * ask after the first, or after Withdraw is no longer the top entry, changes nothing: a second pop would
 * take Money with it.
 */
internal class WithdrawExit(
    private val top: () -> NavKey?,
    private val pop: () -> Unit,
) {
    private val left = AtomicBoolean(false)

    fun leave() {
        if (top() !is AppRoute.Transfers.Withdrawal) return
        if (left.compareAndSet(false, true)) pop()
    }
}
