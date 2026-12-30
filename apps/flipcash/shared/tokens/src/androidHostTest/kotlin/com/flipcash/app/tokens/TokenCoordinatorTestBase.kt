package com.flipcash.app.tokens

import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.core.lifecycle.AppProcessLifecycle
import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.init
import com.flipcash.app.persistence.sources.TokenDataSource
import com.flipcash.app.persistence.sources.mapper.tokens.EntityToTokenMapper
import com.flipcash.app.persistence.sources.mapper.tokens.RelationToTokenWithBalanceMapper
import com.flipcash.app.persistence.sources.mapper.tokens.TokenToEntityMapper
import com.getcode.opencode.controllers.AccountController
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.model.financial.usdf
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The first six bytes of the entropy name the database file, so these two must differ there. */
internal const val A_ENTROPY = "a-entropy"
internal const val B_ENTROPY = "b-entropy"

/**
 * What the token coordinator suites share. The coordinator, the data source, the preferences store
 * and Room are the real ones; only the network is faked. Account A's database is open when a test
 * starts.
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
abstract class TokenCoordinatorTestBase {

    @get:Rule
    val tmp = TemporaryFolder()

    protected val tokenController: TokenController = mockk(relaxed = true)
    protected val accountController: AccountController = mockk(relaxed = true)
    protected val networkObserver: NetworkConnectivityListener = mockk(relaxed = true)
    protected val exchange: Exchange = mockk(relaxed = true)
    protected val dispatchers = TestDispatchers(TestCoroutineScheduler())

    private val entityToToken = EntityToTokenMapper()
    protected val dataSource = dataSourceMapping(TokenToEntityMapper())

    /** A token data source over the real mappers, with [toEntity] to map a token to its row. */
    protected fun dataSourceMapping(toEntity: TokenToEntityMapper) =
        TokenDataSource(toEntity, entityToToken, RelationToTokenWithBalanceMapper(entityToToken))

    protected val a: AccountCluster = mockk(relaxed = true)

    protected val usdf: Token = MintMetadata.usdf

    /** A token whose metadata the balance build cannot read, and only A holds. */
    protected val coin: Token = usdf.copy(
        address = Mint(List(32) { 7.toByte() }),
        name = "Coin",
        symbol = "COIN",
    )

    protected fun held(token: Token, usd: Double) =
        TokenWithBalance(token, Fiat(usd, CurrencyCode.USD), tokenQuarks = 1_000L)

    /** An account of [token] holding [quarks], as the accounts fetch returns it. */
    protected fun account(token: Token, quarks: Long): AccountInfo = mockk(relaxed = true) {
        every { mint } returns token.address
        every { balance } returns quarks
    }

    @Before
    fun setUp() {
        mockkObject(AppProcessLifecycle)
        every { AppProcessLifecycle.addObserver(any()) } just Runs
        every { networkObserver.state } returns MutableStateFlow(NetworkState.Default)
        every { exchange.preferredRate } returns Rate.oneToOne
        every { exchange.rateToUsd(any()) } returns Rate.oneToOne
        every { exchange.rateFor(any()) } returns Rate.oneToOne
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), A_ENTROPY)
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
        unmockkObject(AppProcessLifecycle)
    }

    protected fun coordinator(dataSource: TokenDataSource = this.dataSource) = TokenCoordinator(
        preferencesFiles = PreferencesFiles { name -> preferencesFile(name) },
        tokenController = tokenController,
        accountController = accountController,
        networkObserver = networkObserver,
        exchange = exchange,
        dataSource = dataSource,
        dispatchers = dispatchers,
    )

    protected fun preferencesFile(name: String) = File(tmp.root, "$name.preferences_pb")

    /** A coordinator with A signed in. */
    protected suspend fun signedInCoordinator(dataSource: TokenDataSource = this.dataSource) =
        coordinator(dataSource).also { it.onUserLoggedIn(a) }

    /** The server holds [accounts], of which the balance build can read [readable]. */
    protected fun serverHolds(accounts: List<AccountInfo>, readable: List<TokenWithBalance>) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(accounts)
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns readable
        // A start that already holds tokens also asks for their metadata; it has not changed.
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } returns Result.success(emptyList())
    }

    protected fun serverIsUnreachable() {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.failure(IllegalStateException("offline"))
    }

    /**
     * One refresh of a wallet with [accounts], of which the balance build reads [readable] (it
     * drops an account whose metadata lookup fails). What "synced" means is unchanged: the server
     * answered and what could be read was applied.
     */
    protected fun refreshOf(
        accounts: List<AccountInfo>,
        readable: List<TokenWithBalance>,
        unread: Boolean,
        hasBalance: Boolean,
    ) = runTest(dispatchers.dispatcher) {
        serverHolds(accounts, readable)
        val coordinator = signedInCoordinator()

        assertTrue(coordinator.refresh())

        assertEquals(unread, coordinator.hasUnreadFunds())
        assertEquals(hasBalance, coordinator.hasBalance())
        assertEquals(TokenSyncState.Synced, coordinator.syncState.value)
    }
}
