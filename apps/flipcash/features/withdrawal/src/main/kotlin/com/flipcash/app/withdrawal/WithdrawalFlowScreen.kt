package com.flipcash.app.withdrawal

import androidx.compose.runtime.Composable
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.withdrawal.WithdrawalResult
import com.flipcash.app.core.withdrawal.WithdrawalStep
import com.flipcash.app.withdrawal.internal.screens.WithdrawalConfirmationScreen
import com.flipcash.app.withdrawal.internal.screens.WithdrawalDestinationScreen
import com.flipcash.app.withdrawal.internal.screens.WithdrawalEntryScreen
import com.flipcash.app.withdrawal.v2.WithdrawFlowHost
import com.getcode.navigation.annotatedEntry
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.flow.FlowExitReason
import com.getcode.navigation.flow.FlowHost
import com.getcode.navigation.flow.deliverFlowResult
import com.getcode.navigation.flow.rememberInitialStack
import com.getcode.navigation.results.NavResultOrCanceled
import com.getcode.navigation.results.NavResultStateRegistry

@Composable
fun WithdrawalFlowScreen(
    route: AppRoute.Transfers.Withdrawal,
    resultStateRegistry: NavResultStateRegistry,
) {
    val initialStack = route.rememberInitialStack<WithdrawalStep>()
    if (initialStack.first() == WithdrawalStep.Dollars) {
        WithdrawFlowHost()
        return
    }

    val outerNavigator = LocalCodeNavigator.current

    FlowHost(
        initialStack = initialStack,
        resultStateRegistry = resultStateRegistry,
        onExit = { reason, _ ->
            val result: WithdrawalResult = when (reason) {
                is FlowExitReason.Completed -> reason.result
                FlowExitReason.Canceled,
                FlowExitReason.BackedOutOfRoot -> WithdrawalResult.Canceled
            }
            outerNavigator.deliverFlowResult(
                route = route,
                value = NavResultOrCanceled.ReturnValue(result),
            )
            when (result) {
                WithdrawalResult.Success -> {
                    outerNavigator.popUntil { it == AppRoute.Tabs.Menu || it == AppRoute.Menu.OwnProfile }
                }
                WithdrawalResult.Canceled -> {
                    outerNavigator.pop()
                }
            }
        },
        entryProvider = withdrawalEntryProvider(),
    )
}

private fun withdrawalEntryProvider(): (NavKey) -> NavEntry<NavKey> = entryProvider {
    // Explicit tags: step names (Amount/Destination/Confirmation) are generic and collide
    // with other flows' steps, so give the E2E-targeted steps stable, unambiguous ids.
    annotatedEntry<WithdrawalStep.Amount>(testTag = "withdraw_entry_screen") { step ->
        WithdrawalEntryScreen(step.mint)
    }
    annotatedEntry<WithdrawalStep.Destination>(testTag = "withdraw_destination_screen") {
        WithdrawalDestinationScreen()
    }
    annotatedEntry<WithdrawalStep.Confirmation>(testTag = "withdraw_confirmation_screen") {
        WithdrawalConfirmationScreen()
    }
}
