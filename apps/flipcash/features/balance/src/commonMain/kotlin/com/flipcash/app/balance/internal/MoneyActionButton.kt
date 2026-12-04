package com.flipcash.app.balance.internal

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * One of the Money tab's two action buttons (node 13729:744): Add Money is [primary], Withdraw is
 * not. Android draws the app's `CodeButton`, which is Android-only, so this is a seam like
 * [ReportDrawnWhenSeam].
 */
@Composable
internal expect fun MoneyActionButton(
    text: String,
    primary: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
)

/**
 * The full-width button under the Money tab's last Recent Activity row (iOS `.subtleCompact`): the
 * secondary button's white-10% fill, capsule, at least 44 dp tall and growing with its label at
 * large font sizes. A seam for the same reason as [MoneyActionButton].
 *
 * @param contentDescription What a screen reader reads in place of [text], naming where the button
 *   goes.
 */
@Composable
internal expect fun MoneySeeMoreButton(
    text: String,
    contentDescription: String,
    modifier: Modifier,
    onClick: () -> Unit,
)
