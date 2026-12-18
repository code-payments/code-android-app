package com.flipcash.app.router.internal

import android.util.Base64
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatIdentifier
import com.flipcash.app.core.extensions.navigateAll
import com.flipcash.app.core.extensions.resolveBackStack
import com.flipcash.app.core.navigation.DeeplinkAction
import com.flipcash.app.core.navigation.homeRoute
import com.flipcash.app.core.verification.email.EmailDeeplinkOrigin
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.AuthState
import com.getcode.navigation.core.CodeNavigator
import com.getcode.navigation.core.EmptyCodeNavigator
import com.getcode.navigation.core.NavOptions
import com.getcode.opencode.model.core.bytes
import dev.theolm.rinku.DeepLink
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URLEncoder
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The stacks the links to the signed-in account build, and where Back goes from them: `/tab/you`,
 * your own profile link, your own tip card, and the MyAccount email verification link.
 *
 * A cold launch is replayed the way `applyLaunch` applies it (the launch base, then the link's
 * routes through `navigateAll`); a warm one applies the routes to the stack the person is on, as
 * App's deeplink effect does. OffBarTabs and the launch screen itself are app code and not run.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class OwnProfileDeeplinkStackTest {

    private companion object {
        const val SELF_ID = "11111111-1111-1111-1111-111111111111"
        const val SELF_HANDLE = "sally_streamer"
    }

    private val quietOptions = NavOptions(debugRouting = false)

    private val router = AppRouter(
        authStateProvider = { AuthState.Ready },
        currentUserProvider = {
            AppRouter.CurrentUser(UUID.fromString(SELF_ID).bytes, SELF_HANDLE)
        },
    )

    /** Every link that shows the signed-in account, by the forms the router accepts. */
    private val ownProfileLinks = listOf(
        "https://app.flipcash.com/tab/you",
        "flipcash://tab/you",
        "https://flipcash.com/$SELF_ID",
        "https://flipcash.com/$SELF_HANDLE",
        "https://app.flipcash.com/tip/$SELF_ID",
    )

    private val myAccountVerifyLink: String = run {
        val origin = Base64.encodeToString("myaccount".toByteArray(), Base64.NO_WRAP)
        val clientData = """{"origin":"$origin"}"""
        "https://app.flipcash.com/verify" +
            "?email=test%40example.com" +
            "&code=123456" +
            "&client_data=${URLEncoder.encode(clientData, "UTF-8")}"
    }

    private var rootReached = 0

    private fun navigator(vararg entries: NavKey): CodeNavigator {
        val backStack = NavBackStack<NavKey>(entries.first())
        entries.drop(1).forEach { backStack.add(it) }
        return CodeNavigator(
            backStack = backStack,
            resultStore = EmptyCodeNavigator.resultStore,
            onRootReached = { rootReached++ },
        )
    }

    private fun routesFor(link: String): List<AppRoute> {
        val action = router.dispatch(DeepLink(link))
        assertIs<DeeplinkAction.Navigate>(action, link)
        return action.routes
    }

    /** MainRoot's launch for a Navigate link: base [homeRoute], then the routes on top. */
    private fun coldLaunch(routes: List<AppRoute>): CodeNavigator =
        navigator(homeRoute).apply { navigateAll(routes, quietOptions) }

    private val chat = AppRoute.Messaging.Chat(ChatIdentifier.ByChatId(ChatId(UUID.fromString("22222222-2222-2222-2222-222222222222").bytes)))

    // region own-profile links

    @Test
    fun `cold launch lands on You over Money and Back returns to Money`() {
        ownProfileLinks.forEach { link ->
            rootReached = 0
            val routes = routesFor(link)
            val navigator = coldLaunch(routes)

            val expected = listOf(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile)
            assertEquals(expected, navigator.backStack.toList(), link)
            // applyLaunch skips the launch when the live stack already starts with this prediction.
            assertEquals(expected, resolveBackStack(listOf(homeRoute), routes), link)

            navigator.pop()
            assertEquals(listOf(AppRoute.Tabs.Wallet), navigator.backStack.toList(), link)
            assertEquals(0, rootReached, link)
        }
    }

    @Test
    fun `warm link over a chat replaces it with You over Money`() {
        ownProfileLinks.forEach { link ->
            val navigator = navigator(AppRoute.Tabs.Chats, chat)

            navigator.navigateAll(routesFor(link), quietOptions)

            assertEquals(
                listOf(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile),
                navigator.backStack.toList(),
                link,
            )
            navigator.pop()
            assertEquals(listOf(AppRoute.Tabs.Wallet), navigator.backStack.toList(), link)
        }
    }

    @Test
    fun `repeated link while You is showing keeps one You`() {
        val navigator = navigator(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile)

        repeat(3) { navigator.navigateAll(routesFor("https://app.flipcash.com/tip/$SELF_ID"), quietOptions) }

        assertEquals(
            listOf(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile),
            navigator.backStack.toList(),
        )
    }

    @Test
    fun `warm link with a sheet open dismisses the sheet before showing You`() {
        val sheet = AppRoute.Main.Sheet(AppRoute.Sheets.ActivityHistory)
        val navigator = navigator(AppRoute.Tabs.Chats, sheet)

        navigator.navigateAll(routesFor("https://app.flipcash.com/tab/you"), quietOptions)

        // Nothing moves until the sheet has animated out.
        val dismiss = assertNotNull(navigator.pendingSheetDismiss)
        assertEquals(listOf(AppRoute.Tabs.Chats, sheet), navigator.backStack.toList())

        navigator.backStack.removeAt(navigator.backStack.lastIndex)
        dismiss()

        assertEquals(
            listOf(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile),
            navigator.backStack.toList(),
        )
    }

    @Test
    fun `other tab links still switch tabs with nothing pushed`() {
        val navigator = navigator(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile)

        navigator.navigateAll(routesFor("https://app.flipcash.com/tab/chats"), quietOptions)

        assertEquals(listOf(AppRoute.Tabs.Chats), navigator.backStack.toList())
    }

    // endregion

    // region email verification

    @Test
    fun `cold MyAccount verify link backs out through Account and You to Money`() {
        rootReached = 0
        val navigator = coldLaunch(routesFor(myAccountVerifyLink))

        val stack = navigator.backStack.toList()
        assertEquals(
            listOf(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile, AppRoute.Menu.SettingsAccount),
            stack.dropLast(1),
        )
        assertIs<AppRoute.Verification>(stack.last())

        navigator.pop()
        assertEquals(AppRoute.Menu.SettingsAccount, navigator.backStack.last())
        navigator.pop()
        assertEquals(AppRoute.Menu.OwnProfile, navigator.backStack.last())
        navigator.pop()
        assertEquals(listOf(AppRoute.Tabs.Wallet), navigator.backStack.toList())
        assertEquals(0, rootReached)
    }

    @Test
    fun `warm MyAccount verify link replaces the stack rather than stacking a second You`() {
        val navigator = navigator(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile, AppRoute.Menu.SettingsAccount)

        navigator.navigateAll(routesFor(myAccountVerifyLink), quietOptions)

        val stack = navigator.backStack.toList()
        assertEquals(1, stack.count { it == AppRoute.Menu.OwnProfile })
        assertEquals(
            listOf(AppRoute.Tabs.Wallet, AppRoute.Menu.OwnProfile, AppRoute.Menu.SettingsAccount),
            stack.dropLast(1),
        )
    }

    @Test
    fun `MyAccount verify route keeps its payload and resends as myaccount`() {
        val verification = routesFor(myAccountVerifyLink).last()
        assertIs<AppRoute.Verification>(verification)

        assertEquals("test@example.com", verification.email)
        assertEquals("123456", verification.emailVerificationCode)
        assertEquals(false, verification.includePhone)
        assertNull(verification.target)
        // The flow derives the client_data of a resent code from this origin.
        val origin = assertNotNull(EmailDeeplinkOrigin.fromRoute(verification.origin))
        assertEquals(EmailDeeplinkOrigin.MyAccount, origin)
        assertEquals("myaccount", origin.serialize())
    }

    // endregion
}
