package com.flipcash.app.tokens

import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.core.lifecycle.AppProcessLifecycle
import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.app.persistence.sources.TokenDataSource
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.PrimaryAccountNotFoundException
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.solana.keys.Mint
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The pre-sweep baseline `BalancePoller.refreshedBalance` hands the deposit sweep. These go through a
 * real [TokenCoordinator.updateTokenAccount]-backed fetch with a failing or still-running
 * `tokenController.fetchTokenAccount`: a fake `refreshedBalance` that throws would pass without the fix.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BalancePollerRefreshedBalanceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val tokenController: TokenController = mockk(relaxed = true)
    private val accountController: AccountController = mockk(relaxed = true)
    private val networkObserver: NetworkConnectivityListener = mockk(relaxed = true)
    private val exchange: Exchange = mockk(relaxed = true)
    private val dataSource: TokenDataSource = mockk(relaxed = true)
    private val owner: AccountCluster = mockk(relaxed = true)

    private val dispatchers = TestDispatchers(TestCoroutineScheduler())

    private val usdfToken: Token = mockk(relaxed = true) { every { address } returns Mint.usdf }

    private fun dollars(usd: Double) = Fiat(usd, CurrencyCode.USD)

    private fun account(usd: Double) = TokenWithBalance(usdfToken, dollars(usd))

    @Before
    fun setUp() {
        mockkObject(AppProcessLifecycle)
        every { AppProcessLifecycle.addObserver(any()) } just Runs
        every { networkObserver.state } returns MutableStateFlow(NetworkState.Default)
        every { exchange.preferredRate } returns Rate.oneToOne
    }

    @After
    fun tearDown() {
        unmockkObject(AppProcessLifecycle)
    }

    private fun coordinator() = TokenCoordinator(
        preferencesFiles = PreferencesFiles { name -> File(tmp.root, "$name.preferences_pb") },
        tokenController = tokenController,
        accountController = accountController,
        networkObserver = networkObserver,
        exchange = exchange,
        dataSource = dataSource,
        dispatchers = dispatchers,
    )

    private fun stubFetch(result: Result<TokenWithBalance>) {
        coEvery { tokenController.fetchTokenAccount(any(), any(), any()) } returns result
    }

    @Test
    fun `a failed fetch throws instead of returning a cached balance as fresh`() = runTest(dispatchers.dispatcher) {
        // Ten Dollars the account held last session, restored from Room.
        coEvery { dataSource.getTokensWithBalances() } returns listOf(account(10.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(owner)
        stubFetch(Result.failure(IllegalStateException("offline")))

        assertFailsWith<IllegalStateException> {
            BalancePoller(coordinator).refreshedBalance(Mint.usdf)
        }
    }

    @Test
    fun `a failed fetch with nothing cached throws instead of returning zero`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(owner)
        stubFetch(Result.failure(IllegalStateException("offline")))

        assertFailsWith<IllegalStateException> {
            BalancePoller(coordinator).refreshedBalance(Mint.usdf)
        }
    }

    @Test
    fun `a fetch that throws also fails the read`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(owner)
        coEvery { tokenController.fetchTokenAccount(any(), any(), any()) } throws IllegalStateException("boom")

        assertFailsWith<IllegalStateException> {
            BalancePoller(coordinator).refreshedBalance(Mint.usdf)
        }
    }

    @Test
    fun `nobody signed in throws, since nothing was fetched`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        stubFetch(Result.success(account(10.0)))

        assertFailsWith<IllegalStateException> {
            BalancePoller(coordinator).refreshedBalance(Mint.usdf)
        }
    }

    @Test
    fun `a successful fetch returns the fetched balance`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(owner)
        stubFetch(Result.success(account(10.0)))

        assertEquals(dollars(10.0), BalancePoller(coordinator).refreshedBalance(Mint.usdf))
    }

    @Test
    fun `a server that has no account for the mint is a zero balance, not a failed read`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(owner)
        stubFetch(Result.failure(PrimaryAccountNotFoundException("No primary account found")))

        assertEquals(Fiat.Zero, BalancePoller(coordinator).refreshedBalance(Mint.usdf))
    }

    @Test
    fun `a read that finds another fetch in flight waits for it and uses its failure`() = runTest(dispatchers.dispatcher) {
        coEvery { dataSource.getTokensWithBalances() } returns listOf(account(10.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(owner)

        val release = CompletableDeferred<Unit>()
        coEvery { tokenController.fetchTokenAccount(any(), any(), any()) } coAnswers {
            release.await()
            Result.failure(IllegalStateException("offline"))
        }

        val first = async { runCatching { coordinator.updateTokenAccount(Mint.usdf) } }
        runCurrent()
        val second = async { runCatching { BalancePoller(coordinator).refreshedBalance(Mint.usdf) } }
        runCurrent()
        assertFalse(second.isCompleted, "the read must wait for the fetch already in flight, not skip it")

        release.complete(Unit)
        runCurrent()

        assertTrue(first.await().isSuccess, "a plain refresh keeps swallowing its failure")
        assertTrue(second.await().exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `a read that finds another fetch in flight returns that fetch's balance`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(owner)

        val release = CompletableDeferred<Unit>()
        coEvery { tokenController.fetchTokenAccount(any(), any(), any()) } coAnswers {
            release.await()
            Result.success(account(10.0))
        }

        val first = async { coordinator.updateTokenAccount(Mint.usdf) }
        runCurrent()
        val second = async { BalancePoller(coordinator).refreshedBalance(Mint.usdf) }
        runCurrent()
        assertFalse(second.isCompleted)

        release.complete(Unit)
        runCurrent()
        first.await()

        assertEquals(dollars(10.0), second.await())
    }
}
