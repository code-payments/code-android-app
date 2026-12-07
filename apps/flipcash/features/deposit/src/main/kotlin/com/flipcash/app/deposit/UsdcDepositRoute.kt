package com.flipcash.app.deposit

import androidx.compose.runtime.Composable
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.deposit.internal.UsdcDepositScreen

/** The Deposit USDC route's screen, for the app's route table. */
@Composable
fun UsdcDepositRoute(purpose: DepositUsdcPurpose) {
    UsdcDepositScreen(purpose)
}
