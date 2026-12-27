package com.flipcash.app.balance.internal

import org.jetbrains.compose.resources.stringResource
import org.jetbrains.compose.resources.painterResource
import com.flipcash.app.core.ui.CurrencyShortcutTiles
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_addDollars
import com.flipcash.core.resources.action_addMoney
import com.flipcash.core.resources.action_moneySeeMore
import com.flipcash.core.resources.action_moneySeeMoreDescription
import com.flipcash.core.resources.action_withdraw
import com.flipcash.core.resources.label_currencyCount
import com.flipcash.core.resources.title_tabMoney
import com.flipcash.core.resources.title_tabWallet
import com.getcode.util.resources.ic_chevron_right
import com.getcode.util.resources.Res as UiRes
import org.jetbrains.compose.resources.pluralStringResource
import com.flipcash.core.resources.action_withdrawDollars
import com.flipcash.core.resources.ic_menu_deposit
import com.flipcash.core.resources.ic_menu_withdraw
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.layout.Layout
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.cardexpand.CardExpansionController
import com.flipcash.app.cardexpand.LocalCardExpansion
import com.flipcash.app.tokens.WithdrawEntry
import com.flipcash.app.core.AppRoute
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import com.flipcash.app.core.ui.AppreciationStyle
import com.flipcash.app.core.ui.TokenCardArrival
import com.flipcash.app.core.ui.TokenCardExpansion
import com.flipcash.app.core.ui.TokenCardStack
import com.flipcash.app.balance.internal.components.BalanceHeader
import com.flipcash.app.core.ui.onboarding.AddMoneyRow
import com.flipcash.app.core.navigation.LocalTabBarPadding
import com.flipcash.app.core.ui.TileButton
import com.flipcash.app.core.ui.TileButtonStyle
import com.flipcash.app.tokens.ui.SelectTokenViewModel
import com.flipcash.shared.transactionhistory.FeedSyncState
import com.flipcash.shared.transactionhistory.MoneyActivitySection
import com.flipcash.shared.transactionhistory.moneyActivityWindow
import com.flipcash.shared.transactionhistory.recentActivitySection
import com.flipcash.app.core.tokens.TokenPurpose
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.TabLargeTitle
import com.getcode.ui.components.TabTitleDefaults
import com.getcode.ui.components.TabTopAppBar
import com.getcode.ui.components.TopScrollEdge
import com.getcode.ui.core.drawnMarker
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.theme.ScaffoldBarPlacement
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

private const val TokenStackKey = "tokenStack"

@Composable
fun WalletScreen(
    viewModel: WalletViewModel,
    tokenViewModel: SelectTokenViewModel,
    money: Boolean = false,
    onProcessingVisible: ((Long) -> AutoCloseable)? = null,
    topBar: @Composable () -> Unit = {},
) {
    val balanceState by viewModel.stateFlow.collectAsStateWithLifecycle()
    val tokenState by tokenViewModel.stateFlow.collectAsStateWithLifecycle()
    WalletScreenContent(
        balanceState = balanceState,
        tokenState = tokenState,
        dispatchEvent = viewModel::dispatchEvent,
        money = money,
        onProcessingVisible = onProcessingVisible,
        topBar = topBar,
    )
}

/**
 * @param topBar The Money tab's pinned bar (the avatar), drawn only when [money]. The wallet's bar
 * has no actions. Either way the tab's large title is the list's first row, so it scrolls away
 * under the bar.
 */
@Composable
internal fun WalletScreenContent(
    balanceState: WalletViewModel.State,
    tokenState: SelectTokenViewModel.State,
    dispatchEvent: (WalletViewModel.Event) -> Unit,
    money: Boolean = false,
    onProcessingVisible: ((Long) -> AutoCloseable)? = null,
    topBar: @Composable () -> Unit = {},
) {
    // Time-to-full-display for a logged-in launch. This tab is where the app lands, and the gate
    // below means "landed" is not the same frame as "composed" -- registering a reporter here holds
    // the activity's report open until the content below the gate has actually been drawn. Keyed to
    // the same condition as that gate: what the launch is finished for is the balance and the deck.
    ReportDrawnWhenSeam { !tokenState.isAwaitingTokens }

    // Above the loading gate so the Money bar's scroll edge has it while the tab loads.
    val listState = rememberLazyListState()

    // Money's activity runs to the bottom of the tab, so it previews more rows than the wallet's
    // three. Sent both ways, so turning the layout off in Beta Features gives the wallet its three back.
    LaunchedEffect(money) {
        dispatchEvent(
            WalletViewModel.Event.OnActivityPreviewSizeChanged(
                if (money) WalletViewModel.MONEY_PREVIEW_COUNT else WalletViewModel.RECENT_PREVIEW_COUNT
            )
        )
    }

    // Pinned the way the Groups tab pins its bar: the list runs the full height and passes under the
    // bar, blurring into it (TopScrollEdge). Only the bar's actions are pinned: the tab's large title
    // (Money's, or the wallet's "Wallet"; every tab home has one, redesign plan §0) is the list's
    // first row, resting in the bar's row and scrolling away under it.
    val hazeState = rememberHazeState()
    CodeScaffold(
        barPlacement = ScaffoldBarPlacement.Overlay,
        topBar = {
            if (money) topBar() else TabTopAppBar()
        },
    ) { barPadding ->
        val barHeight = barPadding.calculateTopPadding()
        Box(modifier = Modifier.fillMaxSize()) {
            WalletBody(
                balanceState = balanceState,
                tokenState = tokenState,
                dispatchEvent = dispatchEvent,
                money = money,
                onProcessingVisible = onProcessingVisible,
                listState = listState,
                // The title row starts in the bar's own row, so the list is padded by the bar less it.
                listTop = (barHeight - TabTitleDefaults.RowHeight).coerceAtLeast(0.dp),
                listModifier = Modifier.hazeSource(hazeState),
            )
            TopScrollEdge(hazeState = hazeState, listState = listState, height = barHeight)
        }
    }
}

/**
 * The tab below its bar: its title over a spinner until the token set arrives, then the list,
 * which starts with the title.
 *
 * @param listTop The list's top content padding, where its first row (the title) comes to rest.
 */
@Composable
private fun WalletBody(
    balanceState: WalletViewModel.State,
    tokenState: SelectTokenViewModel.State,
    dispatchEvent: (WalletViewModel.Event) -> Unit,
    money: Boolean,
    onProcessingVisible: ((Long) -> AutoCloseable)?,
    listState: LazyListState,
    listTop: Dp,
    listModifier: Modifier = Modifier,
) {
    // The tab waits on the token set and nothing else. Tokens are what the balance and the card deck
    // are made of, so there is no drawing the tab without them; the activity preview and the Add Money
    // row are separate reads that arrive later and fill in underneath.
    //
    // Waiting on the activity feed here as well (the earlier gate was `isAwaitingTokens ||
    // isAwaitingActivity`) held a resolved balance behind an unresolved history. The two things that
    // gate bought are both kept below without the wait: the activity section draws only once there
    // are rows to draw, and by then tokens have resolved, so a convert row titles itself
    // "USDF -> Dad Cash" from both mints rather than falling back to the server's bare "Converted";
    // and the Add Money row, the one thing that would be *wrong* rather than late if drawn from a
    // still-empty cache -- telling an established account it is new -- keeps the activity wait
    // explicitly. BalanceHeader's own spinner stays dead code: the header is only ever drawn once
    // the balance has resolved.
    if (tokenState.isAwaitingTokens) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Where the list's first row will rest, so the title is in place before the balance is.
            WalletTabTitle(money = money, modifier = Modifier.padding(top = listTop))
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = LocalTabBarPadding.current.calculateBottomPadding()),
                contentAlignment = Alignment.Center,
            ) {
                CodeCircularProgressIndicator()
            }
        }
        return
    }

    // The preview is read one row past what this layout lists (see WalletViewModel), so a layout can
    // tell whether history lies past its rows: the Money tab offers See More only then.
    val previewLimit = if (money) WalletViewModel.MONEY_PREVIEW_COUNT else WalletViewModel.RECENT_PREVIEW_COUNT
    // The Money tab's placeholder for a withdrawal in flight takes one of the rows and gives way
    // once the feed lists that withdrawal; the wallet layout draws no placeholder.
    val activity = moneyActivityWindow(
        transactions = balanceState.transactions,
        processing = balanceState.processingWithdrawal.takeIf { money },
        limit = previewLimit,
    )
    val listedTransactions = activity.rows
    val hasMoreActivity = activity.hasMore

    // A claim the user just accepted, held until the bill it came from is off screen so the money
    // arrives rather than being there already. Reported as displayed *after* the loading gate above,
    // so a slow tab doesn't spend its share of the hold behind a spinner.
    val reveal = balanceState.reveal
    LaunchedEffect(reveal != null) {
        if (reveal != null) dispatchEvent(WalletViewModel.Event.OnRevealDisplayed)
    }

    // A card in a currency the wallet did not hold. Set while the reveal is up so the deck has it in
    // its layout from the first frame — held off-stage, not withheld — and outlives the reveal, which
    // is the moment it is released to rise into the slot already made for it.
    var arrivingMint by remember { mutableStateOf<Mint?>(null) }
    LaunchedEffect(reveal?.mint, reveal?.isNewToken) {
        val mint = reveal?.mint ?: return@LaunchedEffect
        if (reveal.isNewToken) arrivingMint = mint
    }
    LaunchedEffect(arrivingMint, reveal == null) {
        if (arrivingMint == null || reveal != null) return@LaunchedEffect
        // Timed from the reveal ending rather than from the flag being set, because that is the frame
        // the arrival starts on — the hold before it has no fixed length. Long enough to cover the
        // rise; clearing it stops a later return to the tab replaying the animation.
        delay(ArrivalRetention)
        arrivingMint = null
    }

    // Px the token stack has scrolled above the viewport top, read live so the stack collapses (then
    // releases and scrolls off) as the list scrolls. A lambda so the stack reads it in its placement
    // phase without recomposing.
    val scrolledPast = {
        listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == TokenStackKey }
            ?.let { -it.offset.toFloat() } ?: 0f
    }
    val grid = CodeTheme.dimens.grid

    // Card-expand (iOS #587): tapping a card asks the app-level host (LocalCardExpansion) to expand its
    // currency-info as an overlay above this screen. The deck stays composed and reorganises in step with
    // the shared progress scalar — cards part around the tapped one (which is hidden here; the overlay
    // draws the flying hero) and the header fades.
    val cardExpansion = LocalCardExpansion.current
    val expansionScope = rememberCoroutineScope()
    val expandingMint = cardExpansion?.expandedKey as? Mint
    val heroProgress = {
        cardExpansion?.let { CardExpansionController.heroProgress(it.progress.value) } ?: 0f
    }

    LazyColumn(
        state = listState,
        // Only ever in the tree past the loading gate above, so it is the anchor for "the wallet
        // drew its content" -- what the startup benchmark waits on before it stops the trace. Same
        // condition as ReportDrawnWhenSeam above, so the trace stays open exactly as long as the report.
        modifier = listModifier
            .fillMaxSize()
            .testTag("wallet_content")
            .drawnMarker("wallet_content"),
        contentPadding = PaddingValues(
            top = listTop,
            start = CodeTheme.dimens.inset,
            end = CodeTheme.dimens.inset,
            // Clearance under the last row (the action tiles) once the list is scrolled to the end. The
            // tab-bar inset already covers the floating bar and its own 15 dp drop, so this is only the
            // visible gap above the bar: 40 dp, matching iOS (a 96 pt trailing spacer against a 58 pt bar).
            bottom = LocalTabBarPadding.current.calculateBottomPadding() + CodeTheme.dimens.grid.x8,
        ),
    ) {
        if (money) item(key = "money", contentType = "money") {
            // Recent Activity takes the height left under the balance and its buttons, down to the
            // bottom of the list (node 13729:744), and grows past it when it has more rows than fit.
            StretchLastToList {
                // Inside the stretch, so the activity fills what the title leaves at rest.
                WalletTabTitle(money = true, listHorizontalPadding = CodeTheme.dimens.inset)
                MoneyHeader(
                    balance = reveal?.let { LocalFiat.fromUsd(it.totalBefore, tokenState.rate) }
                        ?: tokenState.totalBalance,
                    currencyCount = tokenState.tokens?.size ?: 0,
                    rate = tokenState.rate,
                    balanceAlpha = { 1f - heroProgress() },
                    // One withdrawal at a time, and not with nothing to withdraw (1.1a).
                    canWithdraw = balanceState.canWithdraw,
                    withdrawEntry = balanceState.withdrawEntry,
                    dispatchEvent = dispatchEvent,
                )
                val startedAt = activity.processing?.startedAt?.toEpochMilliseconds()
                if (startedAt != null && onProcessingVisible != null) {
                    LifecycleResumeEffect(startedAt, onProcessingVisible) {
                        val row = onProcessingVisible(startedAt)
                        onPauseOrDispose { row.close() }
                    }
                }
                MoneyActivitySection(
                    transactions = listedTransactions,
                    processing = activity.processing,
                    // Until a fetch has answered, an empty feed is a cache that has not heard from
                    // the server, and an established account must not be told it has no activity.
                    showEmpty = balanceState.feedSyncState != FeedSyncState.Unknown,
                    modifier = Modifier
                        .padding(top = MoneyActionsToActivityGap)
                        .testTag("money_activity"),
                    onItemClick = { item ->
                        dispatchEvent(WalletViewModel.Event.OpenTransaction(item))
                    },
                    // The header is plain text here; this is the way into the full history, offered
                    // only when there is more of it than the rows above.
                    seeMore = if (hasMoreActivity) {
                        {
                            MoneySeeMoreButton(
                                text = stringResource(Res.string.action_moneySeeMore),
                                contentDescription = stringResource(Res.string.action_moneySeeMoreDescription),
                                modifier = Modifier
                                    // The last row's own bottom padding already sits above this, so
                                    // the visible gap to its content is that padding plus this.
                                    .padding(top = (SEE_MORE_GAP - grid.x2).coerceAtLeast(0.dp))
                                    .testTag("money_see_more"),
                            ) {
                                dispatchEvent(WalletViewModel.Event.OpenScreen(AppRoute.Sheets.ActivityHistory))
                            }
                        }
                    } else {
                        null
                    },
                )
            }
        } else {
            item(key = "title", contentType = "title") {
                WalletTabTitle(money = false, listHorizontalPadding = CodeTheme.dimens.inset)
            }
        }

        if (!money) item {
            // v2 wallet header: 44 dp bottom per Figma node 8966:1578. The frame's 96 dp top sat under
            // no bar; under the large title the balance takes Money's gap instead.
            BalanceHeader(
                modifier = Modifier
                    .fillMaxWidth()
                    // Fade the balance out as the deck parts behind the opening card (iOS deckOpacity).
                    .graphicsLayer { alpha = 1f - heroProgress() },
                // AnimatedNumberText rolls whichever digits change, so opening on the pre-claim
                // total is all the tick-up needs.
                balance = reveal?.let { LocalFiat.fromUsd(it.totalBefore, tokenState.rate) }
                    ?: tokenState.totalBalance,
                appreciation = tokenState.aggregateAppreciation,
                bottomPadding = 44.dp,
                appreciationStyle = AppreciationStyle.Pill,
            ) {
                dispatchEvent(WalletViewModel.Event.OpenCurrencySelection)
            }
        }

        if (!money) item {
            Spacer(Modifier.height(CodeTheme.dimens.grid.x6))
        }

        // Money has its own Add Money button, so the row that stands in for one is the wallet's alone.
        // The added-money answer is a read of a local cache that starts empty on a fresh login, so
        // an established account would be shown this row until its history arrived. It has to wait
        // the feed out (see State.showAddMoney) -- drawing it early is wrong, not merely early.
        if (!money && balanceState.showAddMoney) {
            item {
                AddMoneyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = CodeTheme.dimens.grid.x5),
                ) {
                    dispatchEvent(WalletViewModel.Event.PresentDepositOptions)
                }
            }
        }

        // Money shows the currencies as a count that opens their list instead of the deck.
        if (!money) tokenState.tokens
            ?.let { tokens ->
                // A currency the wallet already held: hold that card's own number back too, so it
                // rolls in step with the total above it instead of sitting there already updated. A
                // card that is only now arriving has no earlier number to roll from — it rises into
                // the deck showing what it holds.
                if (reveal == null || reveal.isNewToken) tokens
                else tokens.map { entry ->
                    if (entry.token.address != reveal.mint) entry
                    else entry.copy(
                        balance = LocalFiat.fromUsd(
                            usdf = reveal.mintBalanceBefore,
                            rate = tokenState.rate,
                            mint = reveal.mint,
                        )
                    )
                }
            }
            ?.takeIf { it.isNotEmpty() }?.let { tokens ->
            item(key = TokenStackKey) {
                TokenCardStack(
                    tokens = tokens,
                    arrival = arrivingMint?.let { TokenCardArrival(mint = it, held = reveal != null) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("wallet_token_card_stack"),
                    // Measured from the list's top padding, which is the bar's row's top: the title's
                    // row down, so the deck pins clear of the bar.
                    pinInset = TabTitleDefaults.RowHeight + CodeTheme.dimens.grid.x2,
                    scrolledPast = scrolledPast,
                    expansion = expandingMint?.let { mint ->
                        TokenCardExpansion(
                            mint = mint,
                            heroTarget = cardExpansion?.heroBounds,
                            progress = heroProgress,
                            pullOffset = { cardExpansion?.pullOffset ?: 0f },
                        )
                    },
                    onCardClick = { token, bounds ->
                        // Expand the tapped card's currency-info as an overlay (app-level host draws it);
                        // the deck reorganises here in step with the shared progress scalar.
                        cardExpansion?.let { controller ->
                            controller.begin(token.token.address, bounds)
                            expansionScope.launch {
                                // Snap to a fully-collapsed deck first: tapping a card while a prior one is
                                // still collapsing would otherwise open from that card's mid-progress, so the
                                // whole deck (including the one just closed) jumps into a half-reorganised
                                // pose and animates from there ("stacked" enter animations).
                                controller.snapTo(0f)
                                controller.animateTo(1f)
                            }
                        }
                    },
                )
            }
        }

        if (!money && listedTransactions.isNotEmpty()) {
            // Preview of the most recent activity (newest first); the full paged history lives on its own
            // screen. Tap the header to dive in. Shared with the token-info screen for consistency.
            recentActivitySection(
                transactions = listedTransactions,
                modifier = Modifier
                    .padding(top = grid.x2)
                    .clickable {
                        dispatchEvent(WalletViewModel.Event.OpenScreen(AppRoute.Sheets.ActivityHistory))
                    }
                    .padding(top = grid.x4, bottom = grid.x1),
                onItemClick = { item ->
                    dispatchEvent(WalletViewModel.Event.OpenTransaction(item))
                },
            )
        }

        // Money moves these to its two buttons and drops the rest (node 13729:744).
        if (!money && balanceState.hasReceivedMoney) {
            item {
                Spacer(Modifier.height(CodeTheme.dimens.grid.x6))
            }

            item {
                // 2x2 action grid. Fixed, width-proportional tile height (like iOS) so tiles are
                // equal height and tall enough for the icon (top) and label (bottom) to sit apart —
                // labels bottom-align even when one wraps to two lines.
                Column(
                    modifier = Modifier.testTag("wallet_tiles"),
                    verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
                ) {
                    // Currency creation lives here rather than as a Discover promo.
                    CurrencyShortcutTiles(
                        onClick = { dispatchEvent(WalletViewModel.Event.OpenScreen(it.route)) },
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
                    ) {
                        // ic_menu_deposit/ic_menu_withdraw are the app's canonical glyphs for this
                        // pair (the Settings-sheet money tiles) — matched arrows, not ad-hoc icons.
                        TileButton(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1.45f),
                            style = TileButtonStyle.Spread,
                            text = stringResource(Res.string.action_addDollars),
                            icon = painterResource(Res.drawable.ic_menu_deposit),
                        ) {
                            dispatchEvent(WalletViewModel.Event.PresentDepositOptions)
                        }

                        TileButton(
                            modifier = Modifier
                                .weight(1f)
                                .aspectRatio(1.45f),
                            style = TileButtonStyle.Spread,
                            text = stringResource(Res.string.action_withdrawDollars),
                            icon = painterResource(Res.drawable.ic_menu_withdraw),
                            // One withdrawal at a time: inert until the last one has an end.
                            enabled = balanceState.canWithdraw,
                        ) {
                            withdrawEvent(balanceState.withdrawEntry, tokenState.rate)?.let(dispatchEvent)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The top of the Money tab under its title bar (node 13729:744): the balance, the number of
 * currencies held directly under it, which opens their list, and Add Money beside Withdraw. Both
 * buttons start today's flows, the same ones the wallet's tiles start. The wallet's appreciation
 * pill is the classic layout's alone, so Money neither draws it nor reserves room for it.
 *
 * @param balanceAlpha The balance's opacity, read in the draw phase so a currency opening over the
 *   tab fades it the way it fades the wallet's.
 */
@Composable
private fun MoneyHeader(
    balance: LocalFiat?,
    currencyCount: Int,
    rate: Rate,
    balanceAlpha: () -> Float,
    canWithdraw: Boolean,
    withdrawEntry: WithdrawEntry,
    dispatchEvent: (WalletViewModel.Event) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        BalanceHeader(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = MoneyTitleToBalanceGap)
                .graphicsLayer { alpha = balanceAlpha() }
                .testTag("money_balance"),
            balance = balance,
            appreciation = null,
            topPadding = 0.dp,
            bottomPadding = 0.dp,
            showCurrency = false,
        ) {
            dispatchEvent(WalletViewModel.Event.OpenCurrencySelection)
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                // The count's own x1 padding is part of the gap under the balance, so add only
                // the rest of BalanceToCountGap.
                .padding(top = (BalanceToCountGap - CodeTheme.dimens.grid.x1).coerceAtLeast(0.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                modifier = Modifier
                    .testTag("money_currencies")
                    .clickable {
                        dispatchEvent(
                            WalletViewModel.Event.OpenScreen(AppRoute.Sheets.TokenSelection(TokenPurpose.Balance))
                        )
                    }
                    .padding(vertical = CodeTheme.dimens.grid.x1),
                horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = pluralStringResource(Res.plurals.label_currencyCount, currencyCount, currencyCount),
                    style = CodeTheme.typography.textSmall,
                    color = CodeTheme.colors.textSecondary,
                )
                Icon(
                    modifier = Modifier.size(CodeTheme.dimens.staticGrid.x3),
                    painter = painterResource(UiRes.drawable.ic_chevron_right),
                    contentDescription = null,
                    tint = CodeTheme.colors.textSecondary,
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                // The count row's own bottom x1 padding already sits above this, so add only the rest.
                .padding(top = (MoneyCountToActionsGap - CodeTheme.dimens.grid.x1).coerceAtLeast(0.dp)),
            horizontalArrangement = Arrangement.spacedBy(MoneyActionsGap),
        ) {
            MoneyActionButton(
                text = stringResource(Res.string.action_addMoney),
                primary = true,
                modifier = Modifier.weight(1f),
            ) {
                // The Money tab goes straight to Deposit USDC; the picker stays for every other
                // Add Money entry.
                dispatchEvent(WalletViewModel.Event.PresentMoneyDeposit(rate))
            }
            MoneyActionButton(
                text = stringResource(Res.string.action_withdraw),
                primary = false,
                modifier = Modifier.weight(1f),
                enabled = canWithdraw,
            ) {
                withdrawEvent(withdrawEntry, rate)?.let(dispatchEvent)
            }
        }
    }
}

/**
 * The tab's large title, as its list's first row: "Money" beside the bar's avatar, or "Wallet",
 * whose bar has no actions.
 *
 * @param listHorizontalPadding The list's start and end padding, which the row reaches through so
 * the title sits on the screen's keyline.
 */
@Composable
private fun WalletTabTitle(
    money: Boolean,
    modifier: Modifier = Modifier,
    listHorizontalPadding: Dp = 0.dp,
) {
    TabLargeTitle(
        title = stringResource(if (money) Res.string.title_tabMoney else Res.string.title_tabWallet),
        modifier = modifier,
        titleTestTag = if (money) "money_title" else "wallet_title",
        listHorizontalPadding = listHorizontalPadding,
        trailingSpace = if (money) TabTitleDefaults.TrailingSpaceBesideAction else TabTitleDefaults.Keyline,
    )
}

/**
 * [content]'s children top to bottom, the last stretched so the whole is at least as tall as the
 * list: what the list has left once the children above it are drawn. Content taller than the list
 * keeps its own height and scrolls.
 */
@Composable
private fun LazyItemScope.StretchLastToList(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(
        modifier = modifier,
        content = {
            // Measured, never placed. fillParentMaxHeight is how an item reads the list's height in
            // the same pass, and the list has already taken its content padding off it.
            Spacer(Modifier.fillParentMaxHeight())
            content()
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minHeight = 0)
        val listHeight = measurables.first().measure(loose).height
        val children = measurables.drop(1)
        val above = children.dropLast(1).map { it.measure(loose) }
        val used = above.sumOf { it.height }
        val last = children.lastOrNull()
            ?.measure(loose.copy(minHeight = (listHeight - used).coerceIn(0, loose.maxHeight)))
        val placeables = above + listOfNotNull(last)
        val width = (placeables.maxOfOrNull { it.width } ?: 0)
            .coerceIn(constraints.minWidth, constraints.maxWidth)
        val height = placeables.sumOf { it.height }.coerceAtLeast(constraints.minHeight)
        layout(width, height) {
            var y = 0
            placeables.forEach { placeable ->
                placeable.place(0, y)
                y += placeable.height
            }
        }
    }
}

/**
 * How long a newly-claimed mint stays flagged as arriving — the rise plus slack, after which the
 * card is just another card in the deck.
 */
private val ArrivalRetention = 1500.milliseconds

/** From the bottom of the Money title row to the top of the balance, matching iOS's 64 pt. */
private val MoneyTitleToBalanceGap = 64.dp

/**
 * From the bottom of the Money tab's balance to the top of the "N currencies" text. A fixed size
 * rather than a grid step: the grid's x1 is 2.5 dp on a compact width and 5 dp on a normal one, and
 * this gap is 10 at every width, as on iOS.
 */
private val BalanceToCountGap = 10.dp

/** From the bottom of the "N currencies" label to the Add Money / Withdraw buttons, matching iOS's 40 pt. */
private val MoneyCountToActionsGap = 40.dp

/** Between Add Money and Withdraw, matching iOS's `Metrics.buttonGap` (12 pt). */
private val MoneyActionsGap = 12.dp

/** From the Add Money / Withdraw buttons to Recent Activity, matching iOS's 44 pt. */
private val MoneyActionsToActivityGap = 44.dp

/** The visible gap from the last Recent Activity row's content to the See More button below it. */
private val SEE_MORE_GAP = 16.dp

/**
 * What a tap on Withdraw sends, for both its openers (the Money button and the wallet's tile): the flow, or the
 * below-the-fee tray when the money that can be withdrawn does not clear the fee. The flow gets no preselected
 * mint: Withdraw is v2's, which reads the balances itself.
 */
internal fun withdrawEvent(entry: WithdrawEntry, rate: Rate): WalletViewModel.Event? =
    entry.onTap(
        open = { WalletViewModel.Event.OpenScreen(it) },
        belowFee = { WalletViewModel.Event.PresentWithdrawBelowFee(it, rate) },
    )
