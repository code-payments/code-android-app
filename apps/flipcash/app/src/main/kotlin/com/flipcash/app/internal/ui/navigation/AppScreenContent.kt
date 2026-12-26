package com.flipcash.app.internal.ui.navigation

import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.scene.OverlayScene
import androidx.navigation3.scene.SinglePaneSceneStrategy
import com.flipcash.app.devicelogs.DeviceLogsScreen
import com.flipcash.app.myaccount.LinkDesktopScreen
import com.flipcash.app.purchase.OnboardingPurchaseStep
import com.flipcash.app.notificationstatus.NotificationStatusScreen
import com.flipcash.app.backupkey.BackupKeyScreen
import com.flipcash.app.balance.WalletScreen
import com.flipcash.app.cash.CashScreen
import com.flipcash.app.contact.verification.VerificationFlowScreen
import com.flipcash.app.currencycreator.CurrencyCreatorFlowScreen
import com.flipcash.app.internal.ui.MoneyProfileAvatar
import com.flipcash.app.internal.ui.SearchMorph
import com.flipcash.app.internal.ui.SearchOriginTabButton
import com.flipcash.app.internal.ui.youTabLongClick
import com.flipcash.app.search.SearchScreen
import com.flipcash.app.tipping.FindByUsernameScreen
import com.flipcash.app.tipping.ArchivedChatsScreen
import com.flipcash.app.tipping.RequestsScreen
import com.flipcash.app.tipping.NewChatScreen
import com.flipcash.app.tipping.NewGroupFlowScreen
import com.flipcash.app.tipping.ChatsScreen
import com.flipcash.shared.transactionhistory.ActivityHistoryScreen
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.navigation.DeeplinkAction
import com.flipcash.app.currency.RegionSelectionScreen
import com.flipcash.app.deposit.DepositFlowScreen
import com.flipcash.app.deposit.UsdcDepositRoute
import com.flipcash.app.invite.InviteContactScreen
import com.flipcash.app.messenger.ChatFlowScreen
import com.flipcash.app.tokens.internal.CommunityChatsScreen
import com.flipcash.app.messenger.CurrencySendScreen
import com.flipcash.app.messenger.internal.screens.profile.GroupInviteScreen
import com.flipcash.app.messenger.E2eeLearnMoreScreen
import com.flipcash.app.messenger.MuteChatScreen
import com.flipcash.app.messenger.PendingDmFlowScreen
import com.flipcash.app.messenger.MuteChatsScreen
import com.flipcash.app.messenger.SilenceUserScreen
import com.flipcash.app.messenger.ProfileScreen
import com.flipcash.app.messenger.SharePickerScreen
import com.flipcash.app.messenger.ShareCurrencyToChatsScreen
import com.flipcash.app.messenger.ShareProfileToChatsScreen
import com.flipcash.app.messenger.ReportFlowScreen
import com.flipcash.app.discovery.TokenDiscoveryScreen
import com.flipcash.app.internal.ui.navigation.decorators.rememberNavMessagingEntryDecorator
import com.flipcash.app.lab.DesignPlaygroundScreen
import com.flipcash.app.lab.LabsScreen
import com.flipcash.app.login.AccountSelectionScreen
import com.flipcash.app.login.OnboardingFlowScreen
import com.flipcash.app.menu.MenuScreen
import com.flipcash.app.menu.GroupCardScreen
import com.flipcash.app.menu.ProfileCardScreen
import com.flipcash.app.myaccount.BlocklistScreen
import com.flipcash.app.myaccount.UserProfileScreen
import com.flipcash.app.myaccount.EditProfileScreen
import com.flipcash.app.myaccount.SettingsScreen
import com.flipcash.app.myaccount.OwnProfileVersionCard
import com.flipcash.app.myaccount.SettingsAccountScreen
import com.flipcash.app.myaccount.SettingsAdvancedScreen
import com.flipcash.app.myaccount.SettingsHelpScreen
import com.flipcash.app.myaccount.SettingsPrivacyScreen
import com.flipcash.app.myaccount.TrustedWebsitesScreen
import com.flipcash.app.scanner.ScannerScreen
import com.flipcash.app.shareapp.ShareAppScreen
import com.flipcash.app.tokens.SwapFlowScreen
import com.flipcash.app.tokens.MarketCapExplainerScreen
import com.flipcash.app.tokens.TokenInfoScreen
import com.flipcash.app.tokens.TokenSelectScreen

import com.flipcash.app.transactions.TransactionDetailsScreen
import com.flipcash.app.transactions.TransactionHistoryScreen
import com.flipcash.app.userflags.UserFlagsScreen
import com.flipcash.app.userprofile.UpdateUserProfileFlowScreen
import com.flipcash.app.withdrawal.WithdrawalFlowScreen
import com.flipcash.app.withdrawal.v2.WithdrawFlowHost
import com.getcode.navigation.AppNavHost
import com.getcode.navigation.NonDismissableRoute
import com.getcode.navigation.NonDraggableRoute
import com.getcode.navigation.annotatedEntry
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.navigation.core.rememberCodeNavigator
import com.getcode.navigation.results.NavResultStateRegistry
import com.getcode.navigation.scenes.LocalBottomSheetDismissDispatcher
import com.getcode.navigation.scenes.LocalSheetNavigator
import com.getcode.navigation.scenes.ModalBottomSheetSceneStrategy
import com.getcode.ui.components.bars.BarManager
import dev.theolm.rinku.DeepLink

internal fun appEntryProvider(
    resultStateRegistry: NavResultStateRegistry,
    barManager: BarManager,
    deepLink: () -> DeepLink?,
    onPendingAction: (DeeplinkAction) -> Unit = {},
    searchMorph: SearchMorph? = null,
    offBarTabs: OffBarTabs? = null,
    // The Switch Accounts gate the nav bar's You tab uses, read inside the entry that needs it so
    // the entry follows the gate when it opens after the provider was built.
    canSwitchAccounts: () -> Boolean = { false },
): (NavKey) -> NavEntry<NavKey> = entryProvider {

    // Loading / splash
    annotatedEntry<AppRoute.Loading> { MainRoot(deepLink, onPendingAction) }

    // Onboarding flow
    annotatedEntry<AppRoute.OnboardingFlow> { key ->
        OnboardingFlowScreen(
            route = key,
            resultStateRegistry = resultStateRegistry,
            purchaseStep = { onAccountCreated -> OnboardingPurchaseStep(onAccountCreated) },
        )
    }

    // Main
    annotatedEntry<AppRoute.Main.Sheet> { key ->
        SheetContent(key, resultStateRegistry, barManager)
    }
    annotatedEntry<AppRoute.Main.AppRestricted> { key -> AppRestrictedScreen(key.restrictionType) }
    annotatedEntry<AppRoute.Main.RegionSelection> { RegionSelectionScreen() }
    annotatedEntry<AppRoute.Main.InviteContact> { key -> InviteContactScreen(key.phoneNumber) }

    // Tabs (nav bar homes — flat on the root backstack, never wrapped in Main.Sheet)
    // Under the Group Money shell, Scanner and You have no tab: drawn without the bar, with a close.
    annotatedEntry<AppRoute.Tabs.Scanner> {
        ScannerScreen(onClose = offBarTabs?.closeFor(AppRoute.Tabs.Scanner))
    }
    annotatedEntry<AppRoute.Tabs.Wallet> {
        // The wallet hosts the card-expand overlay in-entry so a pushed action (Give/Convert/Withdraw)
        // covers the expanded currency-info with correct z-order (iOS WalletScreen structure).
        // The wallet is laid out as the Money tab (node 13729:744).
        val navigator = LocalCodeNavigator.current
        CardExpandHost {
            WalletScreen(
                money = true,
                profileAvatar = { MoneyProfileAvatar(Modifier.fillMaxSize()) },
                // The shell has no You tab, so the avatar that opens You takes its long press too.
                onProfileLongClick = youTabLongClick(canSwitchAccounts(), navigator),
            )
        }
    }
    annotatedEntry<AppRoute.Tabs.Chats> { ChatsScreen() }
    annotatedEntry<AppRoute.Tabs.Menu> {
        MenuScreen(
            onClose = offBarTabs?.closeFor(AppRoute.Tabs.Menu),
            versionCard = { pinned, haze -> OwnProfileVersionCard(pinnedSlot = pinned, hazeState = haze) },
        )
    }
    // You pushed over Money (the Money avatar, or a link to your own profile). Back pops to what
    // opened it; opened as the whole stack, it closes to the last bar tab.
    annotatedEntry<AppRoute.Menu.OwnProfile> {
        val navigator = LocalCodeNavigator.current
        MenuScreen(
            onClose = offBarTabs?.closeForPushed() ?: { navigator.pop() },
            versionCard = { pinned, haze -> OwnProfileVersionCard(pinnedSlot = pinned, hazeState = haze) },
        )
    }

    // Sheets (inner content — wrapped in Main.Sheet by navigateTo())
    // Route type is `Give` but the screen is the Cash/Give screen the flows call cash_screen.
    annotatedEntry<AppRoute.Sheets.CurrencySend>(testTag = "currency_send_screen") { key -> CurrencySendScreen(key.mint, resultStateRegistry) }
    annotatedEntry<AppRoute.Sheets.Give>(testTag = "cash_screen") { key -> CashScreen(key.mint, key.fromTokenInfo, key.amount) }
    annotatedEntry<AppRoute.Sheets.TokenSelection> { key -> TokenSelectScreen(key.purpose) }
    annotatedEntry<AppRoute.Sheets.ShareApp> { ShareAppScreen() }
    annotatedEntry<AppRoute.Sheets.ActivityHistory> { ActivityHistoryScreen() }
    annotatedEntry<AppRoute.Sheets.TransactionDetails> { key -> TransactionDetailsScreen(key.id) }

    // Messaging
    annotatedEntry<AppRoute.Messaging.Chat> { key ->
        // A chat is never opened by user id any more; the profile is where a person without a DM
        // is reached. A saved route that still carries one lands there instead of on a gated chat.
        val identifier = key.identifier
        if (identifier is ChatIdentifier.ByUser) {
            ProfileScreen(ProfileAddress.ById(identifier.userId), ProfileOrigin.Link)
        } else {
            ChatFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
        }
    }
    annotatedEntry<AppRoute.Messaging.GroupInvite> { key -> GroupInviteScreen(key.secret, key.source) }
    annotatedEntry<AppRoute.Messaging.Profile> { key -> ProfileScreen(key.address, key.origin) }
    annotatedEntry<AppRoute.Messaging.NewChat> { NewChatScreen() }
    annotatedEntry<AppRoute.Messaging.PendingDm> { key ->
        PendingDmFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }
    annotatedEntry<AppRoute.Messaging.ArchivedChats> { ArchivedChatsScreen() }
    annotatedEntry<AppRoute.Messaging.Search> {
        // The field grows out of the nav bar's search button as the keyboard rises; see SearchMorph.
        searchMorph?.Publish()
        val navigator = LocalCodeNavigator.current
        SearchScreen(
            field = { modifier, field ->
                if (searchMorph != null) field(with(searchMorph) { modifier.morphField() }) else field(modifier)
            },
            close = searchMorph?.let { morph -> { raised, imeBottom -> morph.close(raised, imeBottom) } },
            backButton = { onClick, hazeState ->
                SearchOriginTabButton(navigator = navigator, hazeState = hazeState, onClick = onClick)
            },
            barButtons = if (searchMorph != null) with(searchMorph) { Modifier.morphBarButton() } else Modifier,
        )
    }
    annotatedEntry<AppRoute.Messaging.Requests> { RequestsScreen() }
    annotatedEntry<AppRoute.Messaging.FindByUsername> { FindByUsernameScreen() }
    annotatedEntry<AppRoute.Messaging.NewGroup> { key ->
        NewGroupFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }
    annotatedEntry<AppRoute.Messaging.Report> { key ->
        ReportFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }
    annotatedEntry<AppRoute.Messaging.SharePicker> { SharePickerScreen() }
    annotatedEntry<AppRoute.Messaging.ShareProfileToChats> { key -> ShareProfileToChatsScreen(key) }
    annotatedEntry<AppRoute.Messaging.ShareCurrencyToChats> { key -> ShareCurrencyToChatsScreen(key) }
    annotatedEntry<AppRoute.Messaging.MuteChat> { key -> MuteChatScreen(key.chatId, key.chatType) }
    annotatedEntry<AppRoute.Messaging.MuteChats> { key -> MuteChatsScreen(key.chatIds, key.chatTypes) }
    annotatedEntry<AppRoute.Messaging.SilenceUser> { key ->
        SilenceUserScreen(key.chatId, key.userId, key.firstName, key.groupTitle)
    }
    annotatedEntry<AppRoute.Messaging.E2eeDmInfo> { E2eeLearnMoreScreen(forGroup = false) }
    annotatedEntry<AppRoute.Messaging.E2eeGroupInfo> { E2eeLearnMoreScreen(forGroup = true) }
    annotatedEntry<AppRoute.Messaging.E2eePrivateGroupInfo> {
        E2eeLearnMoreScreen(forGroup = true, isPrivate = true)
    }

    // Tokens
    annotatedEntry<AppRoute.Token.Info>(testTag = "token_info_screen") { key ->
        TokenInfoScreen(key.mint, key.entry)
    }
    annotatedEntry<AppRoute.Token.Transactions>(testTag = "transaction_history_screen") { key ->
        TransactionHistoryScreen(key.mint)
    }
    annotatedEntry<AppRoute.Token.CommunityChats>(testTag = "community_chats_screen") { key -> CommunityChatsScreen(key.mint) }
    annotatedEntry<AppRoute.Token.MarketCapExplainer>(testTag = "market_cap_explainer_screen") { key ->
        MarketCapExplainerScreen(key.mint)
    }
    annotatedEntry<AppRoute.Token.Swap> { key ->
        SwapFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }
    annotatedEntry<AppRoute.Token.Discovery> { TokenDiscoveryScreen() }
    annotatedEntry<AppRoute.Token.CurrencyCreator> { key ->
        CurrencyCreatorFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }

    // Verification
    annotatedEntry<AppRoute.Verification> { key ->
        VerificationFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }

    // User Profile Management

    annotatedEntry<AppRoute.UpdateUserProfile> { key ->
        UpdateUserProfileFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }


    // Menu
    annotatedEntry<AppRoute.Menu.Lab> { key -> LabsScreen(onboarding = key.onboarding) }
    annotatedEntry<AppRoute.Menu.DesignPlayground> { DesignPlaygroundScreen() }
    annotatedEntry<AppRoute.Menu.UserProfile> { UserProfileScreen() }
    annotatedEntry<AppRoute.Menu.Settings> { SettingsScreen() }
    // You's five Settings categories.
    annotatedEntry<AppRoute.Menu.SettingsAccount> { SettingsAccountScreen() }
    annotatedEntry<AppRoute.Menu.SettingsPrivacy> { SettingsPrivacyScreen() }
    annotatedEntry<AppRoute.Menu.SettingsNotifications> { NotificationStatusScreen() }
    annotatedEntry<AppRoute.Menu.SettingsHelp> { SettingsHelpScreen() }
    annotatedEntry<AppRoute.Menu.SettingsAdvanced> { SettingsAdvancedScreen() }
    annotatedEntry<AppRoute.Menu.EditProfile> { EditProfileScreen() }
    annotatedEntry<AppRoute.Menu.ProfileCard> { key -> ProfileCardScreen(key) }
    annotatedEntry<AppRoute.Menu.GroupCard> { key -> GroupCardScreen(key) }
    annotatedEntry<AppRoute.Menu.Blocklist> { BlocklistScreen() }
    annotatedEntry<AppRoute.Menu.TrustedWebsites> { TrustedWebsitesScreen() }
    annotatedEntry<AppRoute.Menu.BackupKey> { BackupKeyScreen() }
    annotatedEntry<AppRoute.Menu.DeviceLogs> { DeviceLogsScreen() }
    annotatedEntry<AppRoute.Menu.LinkDesktop> { LinkDesktopScreen() }
    annotatedEntry<AppRoute.Menu.NotificationStatus> { NotificationStatusScreen() }
    annotatedEntry<AppRoute.Menu.AccountSelection> { AccountSelectionScreen() }

    annotatedEntry<AppRoute.UserFlags> { UserFlagsScreen() }

    // Transfers
    annotatedEntry<AppRoute.Transfers.Deposit> { key ->
        DepositFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
    }
    annotatedEntry<AppRoute.Transfers.DepositUsdc> { key ->
        UsdcDepositRoute(purpose = key.purpose)
    }
    annotatedEntry<AppRoute.Transfers.Withdrawal> { key ->
        // Money opens Withdraw with no currency chosen and gets the v2 flow. A currency's own Withdraw
        // (Currency Info) names its mint and stays on the flow it has always had.
        if (key.preselectedMint == null) {
            WithdrawFlowHost()
        } else {
            WithdrawalFlowScreen(route = key, resultStateRegistry = resultStateRegistry)
        }
    }
}

/**
 * Sheet content with nested [AppNavHost] for inner-sheet navigation.
 * Uses slide transitions for intra-sheet navigation.
 */
@Composable
private fun SheetContent(
    key: AppRoute.Main.Sheet,
    resultStateRegistry: NavResultStateRegistry,
    barManager: BarManager,
) {
    val sheetDismissDispatcher = LocalBottomSheetDismissDispatcher.current
    // Seed the backstack with initialRoute + innerRoutes so the sheet
    // appears already on the final destination (no visible push transition).
    val backStack = remember {
        NavBackStack<NavKey>(key.initialRoute).apply {
            key.innerRoutes.forEach { add(it) }
        }
    }
    val navigator = rememberCodeNavigator(
        backStack = backStack,
        resultStateRegistry = resultStateRegistry,
        onRootReached = { sheetDismissDispatcher() },
    )

    val onBack = {
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        } else {
            sheetDismissDispatcher()
        }
    }

    // Toggle the outer sheet's drag/dismiss behavior based on the current inner route.
    val sheetNavigator = LocalSheetNavigator.current
    val currentInnerRoute by remember {
        derivedStateOf { backStack.lastOrNull() }
    }
    if (sheetNavigator != null) {
        val isDragDisabled = currentInnerRoute is NonDraggableRoute
        val isDismissDisabled = currentInnerRoute is NonDismissableRoute
        DisposableEffect(isDragDisabled, isDismissDisabled) {
            sheetNavigator.sheetDragDisabled = isDragDisabled
            sheetNavigator.sheetDismissDisabled = isDismissDisabled
            onDispose {
                sheetNavigator.sheetDragDisabled = false
                sheetNavigator.sheetDismissDisabled = false
            }
        }
    }

    CompositionLocalProvider(LocalCodeNavigator provides navigator) {
        AppNavHost(
            navigator = navigator,
            resultStateRegistry = resultStateRegistry,
            decorators = listOf(
                rememberNavMessagingEntryDecorator(navigator.backStack, barManager)
            ),
            sceneStrategies = listOf(
                ModalBottomSheetSceneStrategy(navigator.resultStore) {
                    navigator.backStack.getOrNull(navigator.backStack.lastIndex - 1)
                },
                SinglePaneSceneStrategy(),
            ),
            transitionSpec = {
                if (targetState is OverlayScene<*> || initialState is OverlayScene<*>) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    slideInHorizontally(initialOffsetX = { it }) togetherWith
                            slideOutHorizontally(targetOffsetX = { -it })
                }
            },
            popTransitionSpec = {
                if (targetState is OverlayScene<*> || initialState is OverlayScene<*>) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                            slideOutHorizontally(targetOffsetX = { it })
                }
            },
            predictivePopTransitionSpec = {
                if (targetState is OverlayScene<*> || initialState is OverlayScene<*>) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    slideInHorizontally(initialOffsetX = { -it }) togetherWith
                            slideOutHorizontally(targetOffsetX = { it })
                }
            },
            onBack = { onBack() },
            entryProvider = appEntryProvider(resultStateRegistry, barManager, deepLink = { null }),
        )

        BackHandler { onBack() }
    }
}
