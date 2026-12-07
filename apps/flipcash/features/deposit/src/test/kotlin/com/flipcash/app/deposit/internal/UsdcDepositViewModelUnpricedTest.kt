package com.flipcash.app.deposit.internal

import android.content.ClipboardManager
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.tokens.DepositWait
import com.flipcash.app.tokens.SweptDeposit
import com.flipcash.app.tokens.UsdcDepositSweep
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.UserManager
import com.flipcash.shared.payments.request.CollectionFunder
import com.flipcash.shared.payments.request.CollectionFundingPlanner
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.getcode.util.resources.ResourceHelper
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Deposit USDC screen for a request with no rate to price it by (item 19): it leaves out the
 * "Needed to pay this request" card and keeps the address, Copy and the way back to the request. The
 * arrival bill shows the deposit in USD at 1:1.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UsdcDepositViewModelUnpricedTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val swept = MutableSharedFlow<SweptDeposit>(extraBufferCapacity = 2)
    private val sweep: UsdcDepositSweep = mockk(relaxed = true) {
        every { this@mockk.swept } returns this@UsdcDepositViewModelUnpricedTest.swept
    }
    private val wait = DepositWait(sweep, TestScope(dispatcher)) { 1_000L }
    private val ownerKey = PublicKey(ByteArray(32) { 7 }.toList())

    private val userManager = mockk<UserManager> {
        every { accountCluster } returns mockk<AccountCluster> { every { authorityPublicKey } returns ownerKey }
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

    private fun viewModel(purpose: DepositUsdcPurpose) = UsdcDepositViewModel(
        purpose = purpose,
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

    @Test
    fun `an unpriced request shows the address and no amount card, and goes back to the request`() {
        val state = viewModel(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1")).state.value

        assertNull(state.card)
        assertFalse(state.isMoney)
        assertEquals(ownerKey.base58(), state.address)
    }

    @Test
    fun `an unpriced request with no rate arms the wait in USD at 1 to 1 on copy`() {
        val vm = viewModel(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"))

        vm.copyAddress()

        val armed = assertNotNull(wait.state.value.armed)
        assertEquals(CurrencyCode.USD, armed.currency)
        assertTrue(vm.state.value.isCopied)
        assertNull(vm.state.value.card)
    }

    @Test
    fun `the arrival bill for an unpriced request shows the deposit in USD`() {
        val vm = viewModel(DepositUsdcPurpose.Unpriced(currencyCode = "USD", rate = "1/1"))
        vm.copyAddress()

        wait.sweepLanded(SweptDeposit(ownerKey.base58(), 6_990_000L, observedAt = 1_000L))

        val receipt = assertNotNull(wait.state.value.receipt)
        assertEquals(CurrencyCode.USD, receipt.amount.currencyCode)
        assertEquals(6_990_000L, receipt.amount.quarks)
    }
}
