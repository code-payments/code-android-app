package com.flipcash.app.deposit.internal

import android.content.ClipboardManager
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.tokens.DepositWait
import com.flipcash.app.tokens.Rational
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
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The Money route reads its rate at Copy (M6): the payload carries the rate from the tap that opened
 * the screen, but the wait is armed with the rate the app holds when the address is copied. With none
 * usable, the arrival bill is USD at 1:1. As on iOS (`UsdcDepositScreen.copied`, `MoneyDepositBill.rate`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UsdcDepositViewModelMoneyRateTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val sweep: UsdcDepositSweep = mockk(relaxed = true) {
        every { swept } returns MutableSharedFlow<SweptDeposit>(extraBufferCapacity = 2)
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

    /** The rate the app holds when the address is copied; null is no usable rate. */
    private var held: Rational? = null

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private fun viewModel(purpose: DepositUsdcPurpose): UsdcDepositViewModel {
        val payments = mockk<CollectionFundingPlanner> {
            every { heldRate(any()) } answers { held }
        }
        return UsdcDepositViewModel(
            purpose = purpose,
            userManager = userManager,
            clipboardManager = mockk<ClipboardManager>(relaxed = true),
            resources = mockk<ResourceHelper>(relaxed = true),
            analytics = mockk<FlipcashAnalytics>(relaxed = true),
            wait = wait,
            sweep = sweep,
            payments = payments,
            funder = mockk<CollectionFunder>(),
            dispatchers = dispatchers,
        )
    }

    private fun rational(text: String) = assertNotNull(Rational.parseFraction(text))

    @Test
    fun `the money route arms the wait at the rate held when the address is copied`() {
        held = rational("3/2")
        val vm = viewModel(DepositUsdcPurpose.Money(currencyCode = "CAD", rate = "7/5"))

        // The rate moved after the screen opened.
        held = rational("8/5")
        vm.copyAddress()

        val armed = assertNotNull(wait.state.value.armed)
        assertEquals(CurrencyCode.CAD, armed.currency)
        assertEquals(rational("8/5"), armed.usdRate)
    }

    @Test
    fun `the money route arms USD at 1 to 1 when no usable rate is held at copy`() {
        held = rational("3/2")
        val vm = viewModel(DepositUsdcPurpose.Money(currencyCode = "CAD", rate = "7/5"))

        held = null
        vm.copyAddress()

        val armed = assertNotNull(wait.state.value.armed)
        assertEquals(CurrencyCode.USD, armed.currency)
        assertEquals(rational("1/1"), armed.usdRate)
    }

    @Test
    fun `a rate that could not price at the tap is priced at copy once the app holds a usable one`() {
        // The wallet row was tapped with no usable rate, so the payload carries the currency at a placeholder.
        held = null
        val vm = viewModel(DepositUsdcPurpose.Money(currencyCode = "CAD", rate = "1/1"))

        held = rational("3/2")
        vm.copyAddress()

        val armed = assertNotNull(wait.state.value.armed)
        assertEquals(CurrencyCode.CAD, armed.currency)
        assertEquals(rational("3/2"), armed.usdRate)
    }

    @Test
    fun `a later copy reads the held rate again`() {
        held = rational("3/2")
        val vm = viewModel(DepositUsdcPurpose.Money(currencyCode = "CAD", rate = "7/5"))
        vm.copyAddress()

        held = null
        vm.copyAddress()

        val armed = assertNotNull(wait.state.value.armed)
        assertEquals(CurrencyCode.USD, armed.currency)
    }

    @Test
    fun `a money route already in USD stays at 1 to 1`() {
        held = rational("1/1")
        val vm = viewModel(DepositUsdcPurpose.Money(currencyCode = "USD", rate = "1/1"))

        vm.copyAddress()

        val armed = assertNotNull(wait.state.value.armed)
        assertEquals(CurrencyCode.USD, armed.currency)
        assertEquals(rational("1/1"), armed.usdRate)
    }
}
