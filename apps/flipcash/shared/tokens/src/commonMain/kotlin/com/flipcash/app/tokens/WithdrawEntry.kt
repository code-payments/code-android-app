package com.flipcash.app.tokens

import com.flipcash.app.core.AppRoute

/**
 * What Withdraw does on Money and Dollars, from the money that can be withdrawn now (not what is held in currencies a
 * new withdrawal may not draw on while mixed withdrawals are paused).
 */
sealed interface WithdrawEntry {
    /** There is money past the fee, or it cannot be read: Withdraw opens the flow, which says what is wrong. */
    data object Open : WithdrawEntry

    /** An earlier withdrawal has no known outcome. */
    data object Processing : WithdrawEntry

    val enabled: Boolean get() = this == Open || this is BelowFee

    /** Nothing can be withdrawn in any currency (1.1a): Withdraw is a disabled secondary and Add Money stays primary. */
    data object NothingToWithdraw : WithdrawEntry

    /** Something, but no more than [fee], the flat fee as the review writes it: Withdraw opens a tray instead (1.1b). */
    data class BelowFee(val fee: String) : WithdrawEntry

    /** Both openers use the same unselected route and the same fee tray. */
    fun <T> onTap(open: (AppRoute.Transfers.Withdrawal) -> T, belowFee: (String) -> T): T? = when (this) {
        Open -> open(AppRoute.Transfers.Withdrawal(preselectedMint = null))
        is BelowFee -> belowFee(fee)
        Processing, NothingToWithdraw -> null
    }
}
