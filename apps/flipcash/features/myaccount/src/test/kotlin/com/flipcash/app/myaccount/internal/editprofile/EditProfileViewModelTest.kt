package com.flipcash.app.myaccount.internal.editprofile

import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.exchange.Exchange
import com.flipcash.analytics.AddMoneySource
import com.flipcash.analytics.AnalyticsEvent
import com.flipcash.analytics.events.ProfileEvents
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.analytics.RecordingAnalytics
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.MainCoroutineRule
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.core.userprofile.UpdateProfileStep
import com.flipcash.app.funding.PurchaseMethodController
import com.flipcash.app.tokens.core.TotalBalanceProvider
import com.flipcash.app.userflags.ResolvedUserFlags
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.app.userflags.UsernameGate
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMetadata
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.FeaturedGroupsStore
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.financial.Fiat
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import kotlin.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EditProfileViewModelTest {

    @get:Rule
    var mainCoroutineRule = MainCoroutineRule(UnconfinedTestDispatcher())

    private val purchaseMethodController = mockk<PurchaseMethodController>(relaxed = true)
    private val featuredGroups = FeaturedGroupsStore(mockk(relaxed = true))

    @Before
    @After
    fun clearAlerts() {
        BottomBarManager.clear()
    }

    private fun TestScope.viewModel(
        analytics: FlipcashAnalytics = mockk<FlipcashAnalytics>(relaxed = true),
    ): EditProfileViewModel {
        val userManager = mockk<UserManager>(relaxed = true)
        every { userManager.state } returns MutableStateFlow(UserManager.State())
        val userFlags = mockk<UserFlagsCoordinator>(relaxed = true)
        every { userFlags.resolvedFlags } returns MutableStateFlow(mockk<ResolvedUserFlags>(relaxed = true))
        val totalBalance = mockk<TotalBalanceProvider>()
        every { totalBalance.observeTotalBalance() } returns emptyFlow()
        return EditProfileViewModel(
            userManager = userManager,
            userFlags = userFlags,
            totalBalance = totalBalance,
            tipPayments = mockk<TipPaymentDelegate>(relaxed = true),
            featuredGroups = featuredGroups,
            purchaseMethodController = purchaseMethodController,
            analytics = analytics,
            resources = FakeResourceHelper(),
            exchange = mockk<Exchange> {
                every { preferredRate } returns Rate.oneToOne
                every { rates() } returns emptyMap()
            },
            dispatchers = TestDispatchers(testScheduler),
        )
    }

    @Test
    fun `opening the screen sends Edit Profile Viewed once`() = runTest(mainCoroutineRule.dispatcher) {
        val analytics = RecordingAnalytics()
        viewModel(analytics)
        advanceUntilIdle()

        assertEquals(listOf<AnalyticsEvent>(ProfileEvents.editProfileViewed()), analytics.events)
    }

    private fun locked() = UsernameGate.Locked(
        minimum = mockk<Fiat>(relaxed = true),
        shortfall = mockk<Fiat>(relaxed = true),
        fraction = 0.5f,
    )

    /** Seeds the claim and gate state, clicks the username row, and returns every event it produced. */
    private fun TestScope.clickUsername(
        vm: EditProfileViewModel,
        username: String?,
        gate: UsernameGate,
    ): MutableList<EditProfileViewModel.Event> {
        val events = mutableListOf<EditProfileViewModel.Event>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.eventFlow.collect { events += it } }
        vm.dispatchEvent(EditProfileViewModel.Event.OnProfileChanged(profile(username = username)))
        vm.dispatchEvent(EditProfileViewModel.Event.OnUsernameGateChanged(gate, "$100"))
        advanceUntilIdle()
        events.clear()
        vm.dispatchEvent(EditProfileViewModel.Event.UsernameClicked)
        advanceUntilIdle()
        return events
    }

    private val openedUsernameStep = EditProfileViewModel.Event.OpenStep(UpdateProfileStep.Username)

    @Test
    fun `claiming while locked shows the balance minimum and does not open the step`() =
        runTest(mainCoroutineRule.dispatcher) {
            val events = clickUsername(viewModel(), username = null, gate = locked())

            assertTrue(events.none { it is EditProfileViewModel.Event.OpenStep })
            assertEquals(
                "error_title_usernameBalanceRequired",
                BottomBarManager.messages.value.firstOrNull()?.title,
            )
        }

    @Test
    fun `claiming while unlocked opens the username step`() = runTest(mainCoroutineRule.dispatcher) {
        val events = clickUsername(viewModel(), username = null, gate = UsernameGate.Unlocked)

        assertTrue(openedUsernameStep in events)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `a held username opens the step even while locked`() = runTest(mainCoroutineRule.dispatcher) {
        val events = clickUsername(viewModel(), username = "mcansh", gate = locked())

        assertTrue(openedUsernameStep in events)
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }

    @Test
    fun `the Add Money action presents deposit options`() = runTest(mainCoroutineRule.dispatcher) {
        val route = mockk<AppRoute>()
        coEvery { purchaseMethodController.presentDepositOptions(popToRoot = true) } returns route
        val vm = viewModel()
        val events = clickUsername(vm, username = null, gate = locked())
        assertTrue(events.none { it is EditProfileViewModel.Event.OpenStep })

        events.clear()
        val addMoney = BottomBarManager.messages.value.first().actions
            .first { it.text.text == "action_addMoney" }
        addMoney.onClick()
        advanceUntilIdle()

        assertTrue(EditProfileViewModel.Event.PresentDepositOptions(AddMoneySource.USERNAME_SHORTFALL) in events)
        coVerify { purchaseMethodController.presentDepositOptions(popToRoot = true) }
        assertTrue(EditProfileViewModel.Event.OpenScreen(route) in events)
    }

    @Test
    fun `the balance gate stops only an unchosen handle that is short of the minimum`() {
        val gate = EditProfileViewModel.isUsernameBalanceRequired(usernameNeedsClaim = true, gate = locked())
        assertTrue(gate)
        // Enough balance, or no minimum configured: straight to the username flow.
        assertFalse(EditProfileViewModel.isUsernameBalanceRequired(true, UsernameGate.Unlocked))
        // A handle the user already chose is not re-gated.
        assertFalse(EditProfileViewModel.isUsernameBalanceRequired(false, locked()))
        assertFalse(EditProfileViewModel.isUsernameBalanceRequired(false, UsernameGate.Claimed))
    }

    @Test
    fun `an auto-assigned handle is shown and still gated`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = viewModel()
        vm.dispatchEvent(
            EditProfileViewModel.Event.OnProfileChanged(profile(username = "mike_2", autoAssigned = true)),
        )
        advanceUntilIdle()
        assertEquals("mike_2", vm.stateFlow.value.username)
        assertTrue(vm.stateFlow.value.usernameNeedsClaim)
    }

    private val reduce = EditProfileViewModel.updateStateForEvent

    private fun profile(
        name: String = "Brandon",
        username: String? = null,
        autoAssigned: Boolean = false,
        bio: String = "",
    ) = UserProfile.Empty.copy(
        displayName = name,
        username = username,
        isUsernameAutoAssigned = autoAssigned,
        bio = bio,
    )

    private fun EditProfileViewModel.State.after(profile: UserProfile) =
        reduce(EditProfileViewModel.Event.OnProfileChanged(profile))(this)

    @Test
    fun `a profile with no username still needs the claim`() {
        assertTrue(EditProfileViewModel.State().after(profile(username = null)).usernameNeedsClaim)
        assertTrue(EditProfileViewModel.State().after(profile(username = "")).usernameNeedsClaim)
    }

    @Test
    fun `a server-assigned username still needs the claim`() {
        val state = EditProfileViewModel.State().after(profile(username = "brandon123", autoAssigned = true))
        assertTrue(state.usernameNeedsClaim)
    }

    @Test
    fun `a chosen username does not need the claim and is carried for display`() {
        val state = EditProfileViewModel.State().after(profile(username = "mcansh"))
        assertFalse(state.usernameNeedsClaim)
        assertEquals("mcansh", state.username)
    }

    @Test
    fun `the profile link footer and the username value need a handle`() {
        assertEquals("ted", EditProfileViewModel.profileLinkHandle("ted"))
        assertEquals("@ted", EditProfileViewModel.usernameValue("ted"))
        listOf(null, "", "  ").forEach { missing ->
            assertNull(EditProfileViewModel.profileLinkHandle(missing))
            assertNull(EditProfileViewModel.usernameValue(missing))
        }
    }

    @Test
    fun `name and bio follow the profile, including being cleared`() {
        val filled = EditProfileViewModel.State().after(profile(name = "Brandon", bio = "hello"))
        assertEquals("Brandon", filled.displayName)
        assertEquals("hello", filled.bio)

        val cleared = filled.after(profile(name = "", bio = ""))
        assertEquals("", cleared.displayName)
        assertEquals("", cleared.bio)
    }

    @Test
    fun `minimum to chat is unknown until it resolves`() {
        assertNull(EditProfileViewModel.State().minimumToChat)
        val state = reduce(EditProfileViewModel.Event.OnMinimumToChatChanged("$1.00"))(EditProfileViewModel.State())
        assertEquals("$1.00", state.minimumToChat)
    }

    @Test
    fun `the featured groups count follows the session list`() = runTest(mainCoroutineRule.dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        assertEquals(0, vm.stateFlow.value.featuredGroupCount)

        featuredGroups.replace(listOf(group("aa"), group("bb")))
        advanceUntilIdle()
        assertEquals(2, vm.stateFlow.value.featuredGroupCount)

        featuredGroups.reset()
        advanceUntilIdle()
        assertEquals(0, vm.stateFlow.value.featuredGroupCount)
    }

    private fun group(hex: String) = ChatMetadata(
        chatId = ChatId(hex),
        type = ChatType.GROUP,
        members = emptyList(),
        lastMessage = null,
        lastActivity = Instant.fromEpochMilliseconds(0),
    )
}
