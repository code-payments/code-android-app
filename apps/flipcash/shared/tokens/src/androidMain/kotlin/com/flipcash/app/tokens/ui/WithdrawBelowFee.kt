package com.flipcash.app.tokens.ui

import com.flipcash.core.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper

fun showWithdrawBelowFee(resources: ResourceHelper, fee: String, addMoney: () -> Unit) {
    BottomBarManager.showInfo(
        title = resources.getString(R.string.title_withdrawBelowFee),
        message = resources.getString(R.string.subtitle_withdrawBelowFee, fee),
        actions = listOf(
            BottomBarAction(
                text = resources.getString(R.string.action_addMoney),
                testTag = "withdraw-below-fee-add-money",
                onClick = addMoney,
            ),
            BottomBarAction(
                text = resources.getString(R.string.action_notNow),
                style = BottomBarManager.BottomBarButtonStyle.Text,
                testTag = "withdraw-below-fee-not-now",
            ),
        ),
    )
}
