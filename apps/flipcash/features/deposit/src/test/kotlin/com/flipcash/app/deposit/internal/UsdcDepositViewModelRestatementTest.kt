package com.flipcash.app.deposit.internal

import android.content.ClipboardManager
import com.flipcash.app.analytics.FlipcashAnalytics
import com.flipcash.app.core.deposit.DepositUsdcPurpose
import com.flipcash.app.tokens.DepositWait
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.SweptDeposit
import com.flipcash.app.tokens.UsdcDepositSweep
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.user.AuthState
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * A deposit that landed but could not be restated for the bill keeps the screen open with the
 * "Not Delivered. Tap to retry" row in place of the waiting badge. Tapping it restates the deposit
 * at the rate the app holds now: a bill when it fits, the row again when it does not.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UsdcDepositViewModelRestatementTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val swept = MutableSharedFlow<SweptDeposit>(extraBufferCapacity = 2)
    private val sweep: UsdcDepositSweep = mockk(relaxed = true) {
        every { this@mockk.swept } returns this@UsdcDepositViewModelRestatementTest.swept
    }
    private val wait = DepositWait(sweep, TestScope(dispatcher)) { 1_000L }
    private val key = PublicKey(ByteArray(32) { 7 }.toList())
    private val cluster = mockk<AccountCluster> {
        every { authorityPublicKey } returns key
    }
    private val userManager = mockk<UserManager> {
        every { accountCluster } returns cluster
        every { authState } returns AuthState.Ready
    }
    private val owner = key.base58()

    // A rate the deposit overflows at, and one it fits at.
    private val overflowing = "14325/10000"
    private val fitting = "1/1000"

    @Before
    fun setUp() {
        kotlinx.coroutines.Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        kotlinx.coroutines.Dispatchers.resetMain()
    }

    private fun request(rate: String) = DepositUsdcPurpose.Request(
        currencyCode = "CAD",
        rate = rate,
        haveMinor = 0,
        addMinor = 0,
        conversionFeesMinor = 0,
        priceBufferMicros = 0,
        usdcMicros = 0,
        sellsCommunityCurrency = false,
        fxBufferApplied = false,
    )

    /** The rate the app holds when the retry reads it; null is no usable rate. */
    private var held: Rational? = Rational.parseFraction(fitting)
    private var heldReads = 0

    private fun viewModel(default: CoroutineDispatcher = dispatcher): UsdcDepositViewModel {
        val dispatchers = mockk<DispatcherProvider> {
            every { Default } returns default
            every { Main } returns dispatcher
            every { IO } returns default
        }
        val funder = mockk<CollectionFunder> {
            every { refreshed(any()) } returns request(overflowing)
        }
        val payments = mockk<CollectionFundingPlanner> {
            every { heldRate(CurrencyCode.CAD) } answers { heldReads++; held }
        }
        return UsdcDepositViewModel(
            purpose = request(overflowing),
            userManager = userManager,
            clipboardManager = mockk<ClipboardManager>(relaxed = true),
            resources = mockk<ResourceHelper>(relaxed = true),
            analytics = mockk<FlipcashAnalytics>(relaxed = true),
            wait = wait,
            sweep = sweep,
            payments = payments,
            funder = funder,
            dispatchers = dispatchers,
        )
    }

    private fun landedButUnrestated(vm: UsdcDepositViewModel) {
        vm.copyAddress()
        // Overflows once restated at 1.4325, fits at 1:1 and at 1/1000.
        wait.sweepLanded(SweptDeposit(owner = owner, usdcMicros = 7_000_000_000_000_000_000L, observedAt = 2_000L))
    }

    @Test
    fun `a deposit that cannot be restated keeps the screen open on the retry row`() {
        val vm = viewModel()
        val effects = mutableListOf<UsdcDepositViewModel.Effect>()
        TestScope(dispatcher).launch { vm.effects.collect { effects += it } }

        landedButUnrestated(vm)

        assertTrue(vm.state.value.restatementFailed)
        assertFalse(vm.state.value.isWaiting)
        assertNull(wait.state.value.receipt)
        assertTrue(effects.isEmpty())
    }

    @Test
    fun `retrying at the rate the app holds shows the bill and clears the row`() {
        val vm = viewModel()
        landedButUnrestated(vm)

        vm.retryRestatement()

        assertFalse(vm.state.value.restatementFailed)
        assertEquals(CurrencyCode.CAD, requireNotNull(wait.state.value.receipt).amount.currencyCode)
    }

    @Test
    fun `retrying with no usable rate restates in USD at 1 to 1`() {
        held = null
        val vm = viewModel()
        landedButUnrestated(vm)

        vm.retryRestatement()

        assertFalse(vm.state.value.restatementFailed)
        assertEquals(CurrencyCode.USD, requireNotNull(wait.state.value.receipt).amount.currencyCode)
    }

    @Test
    fun `retrying at a rate that still overflows keeps the row and shows no bill`() {
        held = Rational.parseFraction(overflowing)
        val vm = viewModel()
        landedButUnrestated(vm)

        vm.retryRestatement()

        assertTrue(vm.state.value.restatementFailed)
        assertFalse(vm.state.value.isRetrying)
        assertNull(wait.state.value.receipt)
    }

    @Test
    fun `copying the address again keeps the retry row and shows the wait`() {
        val vm = viewModel()
        landedButUnrestated(vm)

        vm.copyAddress()

        assertTrue(vm.state.value.restatementFailed)
        assertTrue(vm.state.value.isWaiting)
    }

    @Test
    fun `leaving the screen keeps the failed restatement for the next visit`() {
        val vm = viewModel()
        landedButUnrestated(vm)

        val onCleared = UsdcDepositViewModel::class.java.getDeclaredMethod("onCleared")
        onCleared.isAccessible = true
        onCleared.invoke(vm)

        assertNotNull(wait.state.value.unrestated)
        assertTrue(viewModel().state.value.restatementFailed)
    }

    @Test
    fun `while a retry runs the row is busy and a second tap is ignored, and it comes back on failure`() {
        held = Rational.parseFraction(overflowing)
        // A retry that runs off the main dispatcher, so it can be seen mid-way.
        val scheduler = TestCoroutineScheduler()
        val background = StandardTestDispatcher(scheduler)
        val vm = viewModel(default = background)
        landedButUnrestated(vm)
        heldReads = 0

        vm.retryRestatement()
        assertTrue(vm.state.value.isRetrying)
        vm.retryRestatement()
        scheduler.advanceUntilIdle()

        assertEquals(1, heldReads)
        assertFalse(vm.state.value.isRetrying)
        assertTrue(vm.state.value.restatementFailed)
        assertNull(wait.state.value.receipt)
    }
}
