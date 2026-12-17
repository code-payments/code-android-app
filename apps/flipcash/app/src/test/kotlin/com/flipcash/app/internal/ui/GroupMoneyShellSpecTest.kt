package com.flipcash.app.internal.ui

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.chat.ProfileAddress
import com.flipcash.app.core.extensions.navigateAll
import com.flipcash.app.core.extensions.openChatFromSearch
import com.flipcash.app.core.navigation.DeeplinkAction
import com.flipcash.app.core.navigation.DeeplinkType
import com.flipcash.app.core.navigation.NavBarButton
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.core.navigation.destinationRoute
import com.flipcash.app.core.navigation.selectedTab
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureTrack
import com.flipcash.app.featureflags.isShownInLabs
import com.flipcash.app.featureflags.message
import com.flipcash.app.featureflags.title
import com.flipcash.app.internal.ui.navigation.LaunchNavGraph
import com.flipcash.app.internal.ui.navigation.OffBarTabs
import com.flipcash.app.internal.ui.navigation.buildNavGraphForLaunch
import com.flipcash.app.messenger.internal.screens.pushOwnProfile
import com.flipcash.app.messenger.replaceWithOwnProfile
import com.flipcash.app.router.Router
import com.flipcash.app.scanner.internal.showOwnProfileForScan
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.AuthState
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import com.getcode.solana.keys.Mint
import dev.theolm.rinku.DeepLink
import io.mockk.every
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Spec for phase 1 of the Group Money redesign (frames node 13729:413 Groups, node 13729:744
 * Money): who sees the left-aligned bar toggle, the two-tab bar, and the routes that open it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class GroupMoneyShellSpecTest {

    // region flag

    // The left-aligned tab bar flag only moves the Group Money bar, so it stays behind staff or the beta override.

    @Test
    fun `the left-aligned tab bar flag exists and is off by default`() {
        val flag = FeatureFlag.LeftAlignedTabBar
        assertEquals("left_aligned_tab_bar_enabled", flag.key)
        assertEquals(false, flag.default)
        assertFalse(flag.launched)
        assertTrue(flag.visible)
        assertEquals(FeatureTrack.Internal, flag.minTrack)
    }

    @Test
    fun `the left-aligned tab bar flag is listed in Labs with its title and message`() {
        val flag = FeatureFlag.LeftAlignedTabBar
        assertTrue(flag in FeatureFlag.entries)
        assertTrue(flag in FeatureFlag.availableEntries)
        assertEquals("Left-Aligned Tab Bar", flag.title)
        assertTrue("Groups and Money" in flag.message, "the message names the flag it needs")
    }

    @Test
    fun `Labs shows the left-aligned tab bar toggle to staff and the beta override only`() {
        assertFalse(FeatureFlag.LeftAlignedTabBar.isShownInLabs(showAllFlags = false, isStaff = false, onboarding = false))
        assertTrue(FeatureFlag.LeftAlignedTabBar.isShownInLabs(showAllFlags = false, isStaff = true, onboarding = false))
        assertTrue(FeatureFlag.LeftAlignedTabBar.isShownInLabs(showAllFlags = true, isStaff = false, onboarding = false))
    }

    @Test
    fun `Labs keeps today's rule for every other flag`() {
        // Staff alone still sees only Production flags; the override still shows everything.
        assertFalse(FeatureFlag.LinkDesktop.isShownInLabs(showAllFlags = false, isStaff = true, onboarding = false))
        assertTrue(FeatureFlag.LinkDesktop.isShownInLabs(showAllFlags = true, isStaff = false, onboarding = false))
        assertTrue(FeatureFlag.ChatCashBill.isShownInLabs(showAllFlags = false, isStaff = false, onboarding = false))
    }

    // endregion

    // region tabs

    @Test
    fun `the group money shell has exactly the Groups and Money tabs`() {
        assertEquals(listOf(NavBarButton.Chats, NavBarButton.Wallet), NavBarShell.GroupMoney.tabs)
    }

    @Test
    fun `Groups opens today's Chats tab and Money opens today's Wallet tab`() {
        val (groups, money) = NavBarShell.GroupMoney.tabs
        assertEquals(AppRoute.Tabs.Chats, groups.destinationRoute())
        assertEquals(AppRoute.Tabs.Wallet, money.destinationRoute())
    }

    @Test
    fun `the selected tab is the shell tab that owns the stack`() {
        assertEquals(NavBarButton.Chats, NavBarShell.GroupMoney.selectedTab(listOf(AppRoute.Tabs.Chats)))
        assertEquals(
            NavBarButton.Chats,
            NavBarShell.GroupMoney.selectedTab(listOf(AppRoute.Tabs.Chats, AppRoute.Messaging.Search)),
        )
        assertEquals(
            NavBarButton.Wallet,
            NavBarShell.GroupMoney.selectedTab(listOf(AppRoute.Tabs.Wallet, AppRoute.Sheets.ActivityHistory)),
        )
    }

    // endregion

    // region launch and deeplinks

    private class FakeRouter(private val action: DeeplinkAction) : Router {
        override fun dispatch(deepLink: DeepLink): DeeplinkAction = action
        override fun classify(deepLink: DeepLink): DeeplinkType? = null
    }

    private val anyLink = DeepLink("https://app.flipcash.com/anything")

    private fun launch(action: DeeplinkAction, deepLink: DeepLink?): LaunchNavGraph =
        requireNotNull(
            buildNavGraphForLaunch(
                state = AuthState.Ready,
                router = FakeRouter(action),
                deepLink = { deepLink },
            )
        )

    @Test
    fun `a cold launch opens on Groups`() {
        val stack = launch(DeeplinkAction.None, deepLink = null).resolvedBackStack()
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats), stack)
        assertEquals(NavBarButton.Chats, NavBarShell.GroupMoney.selectedTab(stack))
    }

    @Test
    fun `a wallet deeplink opens on Money`() {
        val route = AppRoute.Token.Info(Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"))
        val stack = launch(DeeplinkAction.Navigate(listOf(route)), anyLink).resolvedBackStack()
        assertEquals(AppRoute.Tabs.Wallet, stack.first())
        assertEquals(NavBarButton.Wallet, NavBarShell.GroupMoney.selectedTab(stack))
    }

    @Test
    fun `the Scanner route still resolves at launch`() {
        val stack = launch(DeeplinkAction.Navigate(listOf(AppRoute.Tabs.Scanner)), anyLink).resolvedBackStack()
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Scanner), stack)
    }

    // endregion

    // region navigator

    private fun navigatorOn(vararg routes: NavKey) = CodeNavigator(
        backStack = NavBackStack(*routes),
        resultStore = EmptyCodeNavigator.resultStore,
        onRootReached = {},
    )

    private val chat = AppRoute.Messaging.Chat(
        identifier = ChatIdentifier.ByChatId(ChatId(ByteArray(32) { 1 })),
        jumpToMessageId = null,
    )

    @Test
    fun `a search chat result from Money opens in Groups`() {
        val navigator = navigatorOn(AppRoute.Tabs.Wallet, AppRoute.Messaging.Search)
        navigator.openChatFromSearch(chat)
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats, chat), navigator.backStack.toList())
    }

    @Test
    fun `a search chat result from Groups opens over the search`() {
        val navigator = navigatorOn(AppRoute.Tabs.Chats, AppRoute.Messaging.Search)
        navigator.openChatFromSearch(chat)
        assertEquals(
            listOf<NavKey>(AppRoute.Tabs.Chats, AppRoute.Messaging.Search, chat),
            navigator.backStack.toList(),
        )
    }

    @Test
    fun `the Scanner and You routes still resolve on the navigator`() {
        val navigator = navigatorOn(AppRoute.Tabs.Chats)
        navigator.navigateAll(listOf(AppRoute.Tabs.Scanner))
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Scanner), navigator.backStack.toList())

        // The Money avatar opens You the way the Wallet's OpenScreen does today: a push.
        val money = navigatorOn(AppRoute.Tabs.Wallet)
        money.push(AppRoute.Menu.OwnProfile)
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile), money.backStack.toList())
    }

    // endregion

    // region own-profile entries

    // A mention, a scan or a profile lookup that leads to the viewer opens You as the pushed
    // Menu.OwnProfile page, never the old You tab, and You's Back (OffBarTabs.close) leaves it.

    private fun offBarTabsOn(navigator: CodeNavigator) =
        OffBarTabs(navigator).also { it.track(navigator.backStack.toList()) }

    @Test
    fun `an own mention pushes You over the chat and Back returns to the chat`() {
        val navigator = navigatorOn(AppRoute.Tabs.Chats, chat)
        val offBarTabs = offBarTabsOn(navigator)

        navigator.pushOwnProfile()
        navigator.pushOwnProfile()
        offBarTabs.track(navigator.backStack.toList())

        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats, chat, AppRoute.Menu.OwnProfile), navigator.backStack.toList())
        assertFalse(offBarTabs.takesSystemBack)
        offBarTabs.close()
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats, chat), navigator.backStack.toList())
    }

    @Test
    fun `a profile lookup that is your own swaps in You and Back returns to the chat`() {
        val lookup = AppRoute.Messaging.Profile(ProfileAddress.ByUsername("me"))
        val navigator = navigatorOn(AppRoute.Tabs.Chats, chat, lookup)
        val offBarTabs = offBarTabsOn(navigator)

        navigator.replaceWithOwnProfile()
        offBarTabs.track(navigator.backStack.toList())

        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats, chat, AppRoute.Menu.OwnProfile), navigator.backStack.toList())
        offBarTabs.close()
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats, chat), navigator.backStack.toList())
    }

    @Test
    fun `a lookup that was the whole stack leaves You alone, and Back closes to Groups`() {
        val navigator = navigatorOn(AppRoute.Tabs.Wallet)
        val offBarTabs = offBarTabsOn(navigator)
        navigator.replaceAll(AppRoute.Messaging.Profile(ProfileAddress.ByUsername("me")))
        offBarTabs.track(navigator.backStack.toList())

        navigator.replaceWithOwnProfile()
        offBarTabs.track(navigator.backStack.toList())

        assertEquals(listOf<NavKey>(AppRoute.Menu.OwnProfile), navigator.backStack.toList())
        assertTrue(offBarTabs.takesSystemBack)
        offBarTabs.close()
        // A stack of only the lookup has left the tabs, so OffBarTabs forgot Money; the exit is
        // still a tab home, not a blank screen.
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Chats), navigator.backStack.toList())
    }

    @Test
    fun `scanning your own code opens one You and Back returns to the last bar tab`() {
        val navigator = navigatorOn(AppRoute.Tabs.Wallet)
        val offBarTabs = offBarTabsOn(navigator)
        navigator.navigateAll(listOf(AppRoute.Tabs.Scanner))
        offBarTabs.track(navigator.backStack.toList())

        // The camera reports the same code on every frame.
        repeat(3) {
            navigator.showOwnProfileForScan()
            offBarTabs.track(navigator.backStack.toList())
        }

        assertEquals(listOf<NavKey>(AppRoute.Menu.OwnProfile), navigator.backStack.toList())
        assertTrue(offBarTabs.takesSystemBack)
        offBarTabs.close()
        assertEquals(listOf<NavKey>(AppRoute.Tabs.Wallet), navigator.backStack.toList())
    }

    // endregion
}
