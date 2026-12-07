package com.flipcash.app.deposit.internal

import android.content.ClipboardManager
import androidx.lifecycle.viewModelScope
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.tokens.DepositWait
import com.flipcash.app.tokens.SweptDeposit
import com.flipcash.app.tokens.UsdcDepositSweep
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.CollectionFunder
import com.flipcash.shared.payments.request.CollectionFundingPlanner
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.solana.keys.PublicKey
import com.getcode.util.resources.ResourceHelper
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The Deposit USDC screen asks the sweep for the deposit on a fixed tick for as long as it is in the
 * foreground: from the moment it opens (before the address is copied, as iOS does), not only once the
 * wait is armed, and not while the app is backgrounded.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UsdcDepositViewModelPollingTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val swept = MutableSharedFlow<SweptDeposit>(extraBufferCapacity = 2)
    private val sweep: UsdcDepositSweep = mockk(relaxed = true) {
        every { this@mockk.swept } returns this@UsdcDepositViewModelPollingTest.swept
    }
    private val wait = DepositWait(sweep, TestScope(dispatcher)) { 1_000L }
    private val cluster = mockk<AccountCluster> {
        every { authorityPublicKey } returns PublicKey(ByteArray(32) { 7 }.toList())
    }
    private val userManager = mockk<UserManager> {
        every { accountCluster } returns cluster
        every { authState } returns AuthState.Ready
    }
    private val dispatchers = mockk<DispatcherProvider> {
        every { Default } returns dispatcher
        every { Main } returns dispatcher
        every { IO } returns dispatcher
    }

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private fun viewModel() = UsdcDepositViewModel(
        purpose = DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"),
        userManager = userManager,
        clipboardManager = mockk<ClipboardManager>(relaxed = true),
        resources = mockk<ResourceHelper>(relaxed = true),
        analytics = mockk<FlipcashAnalytics>(relaxed = true),
        wait = wait,
        sweep = sweep,
        payments = mockk<CollectionFundingPlanner>(relaxed = true),
        funder = mockk<CollectionFunder>(relaxed = true),
        dispatchers = dispatchers,
    )

    // advanceTimeBy stops short of a task due exactly at the end, so run what is due then too.
    private fun advanceBy(ms: Long) {
        dispatcher.scheduler.advanceTimeBy(ms)
        dispatcher.scheduler.runCurrent()
    }

    private fun checks(count: Int) = verify(exactly = count) { sweep.execute(cluster, retry = false) }

    @Test
    fun `nothing is asked until the screen is in the foreground`() {
        viewModel()
        advanceBy(UsdcDepositViewModel.POLL_INTERVAL.inWholeMilliseconds * 3)

        checks(0)
    }

    @Test
    fun `it checks on arrival and every tick, before the address is copied`() {
        val vm = viewModel()

        vm.onForegroundChanged(true)
        checks(1)

        advanceBy(UsdcDepositViewModel.POLL_INTERVAL.inWholeMilliseconds)
        checks(2)
        advanceBy(UsdcDepositViewModel.POLL_INTERVAL.inWholeMilliseconds)
        checks(3)
    }

    @Test
    fun `it stops asking in the background and checks again on return`() {
        val vm = viewModel()
        val tick = UsdcDepositViewModel.POLL_INTERVAL.inWholeMilliseconds
        vm.onForegroundChanged(true)
        checks(1)

        vm.onForegroundChanged(false)
        advanceBy(tick * 4)
        checks(1)

        vm.onForegroundChanged(true)
        checks(2)
        advanceBy(tick)
        checks(3)
    }

    @Test
    fun `a repeated foreground report does not start a second poll`() {
        val vm = viewModel()
        val tick = UsdcDepositViewModel.POLL_INTERVAL.inWholeMilliseconds

        vm.onForegroundChanged(true)
        vm.onForegroundChanged(true)
        advanceBy(tick)

        checks(2)
    }

    @Test
    fun `copying the address neither starts nor doubles the poll`() {
        val vm = viewModel()
        val tick = UsdcDepositViewModel.POLL_INTERVAL.inWholeMilliseconds
        vm.onForegroundChanged(true)

        vm.copyAddress()
        advanceBy(tick)

        checks(2)
    }

    @Test
    fun `the poll ends when the screen is cleared`() {
        val vm = viewModel()
        val tick = UsdcDepositViewModel.POLL_INTERVAL.inWholeMilliseconds
        vm.onForegroundChanged(true)
        checks(1)

        vm.viewModelScope.cancel()
        advanceBy(tick * 3)

        checks(1)
    }
}
