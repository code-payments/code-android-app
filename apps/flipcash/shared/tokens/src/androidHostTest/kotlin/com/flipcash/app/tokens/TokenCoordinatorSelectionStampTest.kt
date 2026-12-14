package com.flipcash.app.tokens

import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.core.lifecycle.AppProcessLifecycle
import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.app.persistence.sources.TokenDataSource
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * [TokenCoordinator.selectionStamp] is what a payment compares, without suspending, to learn that
 * the token it is about to spend is still the one selected. These run the real coordinator over a
 * real preferences file.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TokenCoordinatorSelectionStampTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val networkObserver: NetworkConnectivityListener = mockk(relaxed = true)
    private val exchange: Exchange = mockk(relaxed = true)
    private val dispatchers = TestDispatchers(TestCoroutineScheduler())

    private val other = Mint("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAaaaaaaaaaaa")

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
        tokenController = mockk<TokenController>(relaxed = true),
        accountController = mockk<AccountController>(relaxed = true),
        networkObserver = networkObserver,
        exchange = exchange,
        dataSource = mockk<TokenDataSource>(relaxed = true),
        dispatchers = dispatchers,
    )

    @Test
    fun `a selection made and landed between two stamps shows in them`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        val agreed = coordinator.selectionStamp()

        coordinator.selectToken(other)
        val changed = assertNotNull(coordinator.selectionStamp())
        assertNotEquals(agreed, changed)

        // Selecting the first token again is still a change: the payer agreed before it.
        coordinator.selectToken(Mint.usdf)
        assertNotEquals(changed, coordinator.selectionStamp())
        assertNotEquals(agreed, coordinator.selectionStamp())
    }

    @Test
    fun `signing out moves the stamp`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        val agreed = coordinator.selectionStamp()

        coordinator.reset()

        assertNotEquals(agreed, assertNotNull(coordinator.selectionStamp()))
    }
}
