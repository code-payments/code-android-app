package com.flipcash.app.transactions.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.Divider
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.transactions.internal.components.FeedItem
import com.flipcash.features.transactions.R
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.core.verticalScrollStateGradient

@Composable
internal fun TransactionHistoryScreen(viewModel: TransactionHistoryViewModel) {
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()
    val transactions = viewModel.transactions.collectAsLazyPagingItems()

    TransactionHistoryScreenContent(
        state = state,
        transactions = transactions,
        withdrawalOf = viewModel::withdrawalRowOf,
        dispatch = viewModel::dispatchEvent,
    )
}

@Composable
private fun TransactionHistoryScreenContent(
    state: TransactionHistoryViewModel.State,
    transactions: LazyPagingItems<ActivityFeedMessageWithToken>,
    withdrawalOf: (ActivityFeedMessageWithToken) -> TransactionListItem?,
    dispatch: (TransactionHistoryViewModel.Event) -> Unit,
) {
    FeedList(
        modifier = Modifier.fillMaxSize(),
        state = state,
        feed = transactions,
        withdrawalOf = withdrawalOf,
        dispatchEvent = dispatch
    )
}

@Composable
private fun FeedList(
    modifier: Modifier = Modifier,
    state: TransactionHistoryViewModel.State,
    feed: LazyPagingItems<ActivityFeedMessageWithToken>,
    withdrawalOf: (ActivityFeedMessageWithToken) -> TransactionListItem?,
    dispatchEvent: (TransactionHistoryViewModel.Event) -> Unit
) {
    val navigator = LocalCodeNavigator.current
    val listState = rememberLazyListState()
    LazyColumn(
        modifier = modifier
            .verticalScrollStateGradient(
                scrollState = listState,
                color = CodeTheme.colors.backgroundMain,
                showAtEnd = true
            ),
        state = listState
    ) {
        if (feed.itemCount == 0 && feed.loadState.append is LoadState.NotLoading) {
            item {
                Box(
                    modifier = Modifier.fillParentMaxSize().padding(bottom = CodeTheme.dimens.inset),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        modifier = Modifier.fillParentMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x4),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            text = stringResource(R.string.title_noTransactionHistory),
                            style = CodeTheme.typography.textLarge,
                            color = CodeTheme.colors.textMain,
                        )
                        Text(
                            modifier = Modifier.fillMaxWidth(0.8f),
                            text = stringResource(R.string.description_noTransactionHistory),
                            style = CodeTheme.typography.textSmall,
                            color = CodeTheme.colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            items(feed.itemCount, key = feed.itemKey { item -> item.message.id }) { index ->
                val item = feed[index] ?: return@items
                // A withdrawal reads as it does in Money and opens its own Details.
                val withdrawal = remember(item) { withdrawalOf(item) }
                FeedItem(
                    modifier = Modifier
                        .fillParentMaxWidth(),
                    item = item,
                    canViewDetails = state.canViewDetails,
                    isExpanded = state.expandedItem == item.message.id,
                    onCancel = { dispatchEvent(TransactionHistoryViewModel.Event.OnCancelRequested(item.message)) },
                    onViewDetails = { dispatchEvent(TransactionHistoryViewModel.Event.ViewDetails(item.message.id)) },
                    withdrawal = withdrawal,
                    onOpenWithdrawal = {
                        withdrawal?.let { navigator.push(AppRoute.Sheets.TransactionDetails(it.messageId)) }
                    },
                )

                if (index < feed.itemCount - 1) {
                    Divider(color = CodeTheme.colors.dividerVariant)
                }
            }

            item {
                Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars))
            }
        }
    }
}