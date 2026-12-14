package com.flipcash.app.tokens

import com.flipcash.app.core.backup.AccessKeyFunding
import com.flipcash.app.core.dispatchers.TestDispatchers
import com.flipcash.app.core.lifecycle.AppProcessLifecycle
import com.flipcash.app.core.storage.PreferencesFiles
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.entities.TokenEntity
import com.flipcash.app.persistence.entities.TokenValuationEntity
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
import com.getcode.opencode.model.financial.DataSource
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenResult
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.model.financial.usdf
import com.getcode.solana.keys.Mint
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A wallet answer for account A that arrives after A signed out and B signed in.
 *
 * Each test holds one of A's requests open, signs A out, opens B's database, signs B in, then lets
 * the request answer. B's holdings, selected token, sync status and Room rows must read exactly as
 * they did before the answer. The coordinator, the data source and Room are the real ones; only
 * the network is faked.
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class TokenCoordinatorAccountSwitchTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val tokenController: TokenController = mockk(relaxed = true)
    private val accountController: AccountController = mockk(relaxed = true)
    private val networkObserver: NetworkConnectivityListener = mockk(relaxed = true)
    private val exchange: Exchange = mockk(relaxed = true)
    private val dispatchers = TestDispatchers(TestCoroutineScheduler())

    private val entityToToken = EntityToTokenMapper()
    private val dataSource = TokenDataSource(
        TokenToEntityMapper(),
        entityToToken,
        RelationToTokenWithBalanceMapper(entityToToken),
    )

    private val a: AccountCluster = mockk(relaxed = true)
    private val b: AccountCluster = mockk(relaxed = true)

    private val usdf: Token = MintMetadata.usdf

    /** A token only A holds, so a row of it in B's database can only have come from A. */
    private val coin: Token = usdf.copy(
        address = Mint(List(32) { 7.toByte() }),
        name = "Coin",
        symbol = "COIN",
    )

    private fun dollars(usd: Double) = Fiat(usd, CurrencyCode.USD)

    private fun held(token: Token, usd: Double) = TokenWithBalance(token, dollars(usd), tokenQuarks = 1_000L)

    private fun oneDollarOf(token: Token) = LocalFiat(
        underlyingTokenAmount = dollars(1.0),
        nativeAmount = dollars(1.0),
        rate = Rate.oneToOne,
        mint = token.address,
    )

    @Before
    fun setUp() {
        mockkObject(AppProcessLifecycle)
        every { AppProcessLifecycle.addObserver(any()) } just Runs
        every { networkObserver.state } returns MutableStateFlow(NetworkState.Default)
        every { exchange.preferredRate } returns Rate.oneToOne
        every { exchange.rateToUsd(any()) } returns Rate.oneToOne
        every { exchange.rateFor(any()) } returns Rate.oneToOne
        // The first six bytes of the entropy name the database file, so these two must differ there.
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), A_ENTROPY)
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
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

    /** One request of A's that the test answers when it chooses. */
    private class Request<T> {
        val sent = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<T>()

        suspend fun answered(): T {
            sent.complete(Unit)
            return answer.await()
        }
    }

    /** Everything of B's that an answer for A must leave alone. */
    private data class Wallet(
        val tokens: Set<Token>,
        val balances: Map<Mint, Fiat>,
        val funding: List<AccessKeyFunding.Holding>,
        val selected: Mint,
        val sync: TokenSyncState,
        val serverLoads: Int,
        val tokenRows: List<TokenEntity>,
        val balanceRows: List<TokenValuationEntity>,
    )

    private suspend fun TokenCoordinator.wallet(): Wallet {
        val dao = FlipcashDatabase.requireInstance().tokenDao()
        val tokens = cachedTokens()
        return Wallet(
            tokens = tokens.toSet(),
            balances = (tokens.map { it.address } + coin.address + Mint.usdf).associateWith { currentBalance(it) },
            funding = currentFundingHoldings(),
            selected = observeSelectedTokenMint().first(),
            sync = syncState.value,
            serverLoads = serverLoads.value,
            tokenRows = dao.getAll().sortedBy { it.address },
            balanceRows = dao.getAllBalances().sortedBy { it.tokenAddress },
        )
    }

    /** A signs out and B, who holds seven Dollars of USDF and nothing else, signs in. */
    private suspend fun TokenCoordinator.signAOutAndBIn(): Wallet {
        reset()
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), B_ENTROPY)
        dataSource.upsertWithBalances(listOf(held(usdf, 7.0)))
        onUserLoggedIn(b)
        return wallet().also {
            // B's wallet as it stands: restored from B's rows, never reconciled with the server.
            assertEquals(dollars(7.0), it.balances[Mint.usdf])
            assertEquals(Fiat.Zero, it.balances[coin.address])
            assertEquals(Mint.usdf, it.selected)
            assertEquals(TokenSyncState.Unknown, it.sync)
            assertEquals(1, it.tokenRows.size)
        }
    }

    /**
     * The persisted "this account has synced" answer, read the way the next cold start reads it:
     * signing B in again seeds the sync status from it.
     */
    private suspend fun TokenCoordinator.syncStatusOnNextStart(): TokenSyncState {
        onUserLoggedIn(b)
        return syncState.value
    }

    // region P3: a refresh of every account, as the cold preflight of a paid send starts it

    @Test
    fun `a refresh answered for A after B signed in changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        val accounts = Request<Result<List<AccountInfo>>>()
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers { accounts.answered() }
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(coin, 50.0), held(usdf, 3.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val refresh = async { coordinator.refresh() }
        accounts.sent.await()
        val bs = coordinator.signAOutAndBIn()

        accounts.answer.complete(Result.success(listOf(mockk(relaxed = true))))

        assertFalse(refresh.await(), "A's refresh did not refresh the wallet that is now signed in")
        settle()
        assertEquals(bs, coordinator.wallet())
        assertEquals(TokenSyncState.Unknown, coordinator.syncStatusOnNextStart())
    }

    @Test
    fun `a refresh that fails for A after B signed in leaves B's sync status`() = runTest(dispatchers.dispatcher) {
        val accounts = Request<Result<List<AccountInfo>>>()
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers { accounts.answered() }
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val refresh = async { coordinator.refresh() }
        accounts.sent.await()
        val bs = coordinator.signAOutAndBIn()

        accounts.answer.complete(Result.failure(IllegalStateException("offline")))

        assertFalse(refresh.await())
        settle()
        // Unknown, not Unavailable: nothing has been asked of the server for B yet.
        assertEquals(bs, coordinator.wallet())
    }

    @Test
    fun `metadata refreshed for A after B signed in is not stored for B`() = runTest(dispatchers.dispatcher) {
        dataSource.upsertWithBalances(listOf(held(coin, 50.0)))
        val metadata = Request<Result<List<MintMetadata>>>()
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } coAnswers { metadata.answered() }
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.failure(IllegalStateException("offline"))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val refresh = async { coordinator.refresh() }
        metadata.sent.await()
        val bs = coordinator.signAOutAndBIn()

        metadata.answer.complete(Result.success(listOf(coin.copy(name = "Coin, renamed"))))

        assertFalse(refresh.await())
        settle()
        assertEquals(bs, coordinator.wallet())
    }

    // endregion

    // region R3 finding 3 and P3: the debit that follows an accepted payment

    @Test
    fun `a debit's balance fetch answered for A after B signed in changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        // A holds none of the mint in memory, so the debit asks the server for the balance.
        val account = Request<Result<TokenWithBalance>>()
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } coAnswers { account.answered() }
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val debit = async { coordinator.subtract(usdf, oneDollarOf(usdf)) }
        account.sent.await()
        val bs = coordinator.signAOutAndBIn()

        // The same mint B holds, with A's balance.
        account.answer.complete(Result.success(held(usdf, 400.0)))

        debit.await()
        settle()
        assertEquals(bs, coordinator.wallet())
    }

    @Test
    fun `the fetch launched behind A's debit, answered after B signed in, changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        // A holds ten Dollars, so the debit is applied in memory and a fetch is launched behind it.
        dataSource.upsertWithBalances(listOf(held(usdf, 10.0)))
        val account = Request<Result<TokenWithBalance>>()
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } coAnswers { account.answered() }
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        coordinator.subtract(usdf, oneDollarOf(usdf))
        assertEquals(dollars(9.0), coordinator.currentBalance(Mint.usdf))
        runCurrent()
        account.sent.await()
        val bs = coordinator.signAOutAndBIn()

        account.answer.complete(Result.success(held(usdf, 9.0)))

        settle()
        assertEquals(bs, coordinator.wallet())
    }

    @Test
    fun `a balance read waiting on A's fetch fails once B has signed in`() = runTest(dispatchers.dispatcher) {
        val account = Request<Result<TokenWithBalance>>()
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } coAnswers { account.answered() }
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val read = async { runCatching { coordinator.refreshTokenAccountOrThrow(Mint.usdf) } }
        account.sent.await()
        val bs = coordinator.signAOutAndBIn()

        account.answer.complete(Result.success(held(usdf, 400.0)))

        // A success here would tell the caller that the balance it reads next is fresh from the
        // server; what it would read is B's, restored from disk.
        assertTrue(read.await().isFailure)
        settle()
        assertEquals(bs, coordinator.wallet())
    }

    @Test
    fun `B's own fetch of a mint is not skipped for A's fetch still in flight`() = runTest(dispatchers.dispatcher) {
        val forA = Request<Result<TokenWithBalance>>()
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } coAnswers { forA.answered() }
        coEvery { tokenController.fetchTokenAccount(b, Mint.usdf, any()) } returns Result.success(held(usdf, 8.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val stale = async { coordinator.updateTokenAccount(Mint.usdf) }
        forA.sent.await()
        coordinator.signAOutAndBIn()

        // A's fetch of USDF is still open. B's must run, and return B's balance.
        coordinator.refreshTokenAccountOrThrow(Mint.usdf)
        assertEquals(dollars(8.0), coordinator.currentBalance(Mint.usdf))

        forA.answer.complete(Result.success(held(usdf, 400.0)))
        stale.await()
        settle()
        assertEquals(dollars(8.0), coordinator.currentBalance(Mint.usdf))
    }

    // endregion

    // region Metadata looked up for a token nobody has cached

    @Test
    fun `metadata fetched for A after B signed in is not stored for B`() = runTest(dispatchers.dispatcher) {
        val lookup = Request<Result<TokenResult>>()
        coEvery { tokenController.getTokenMetadata(coin.address) } coAnswers { lookup.answered() }
        // A has an account for the mint, which is what makes the coordinator keep the metadata.
        every { accountController.hasAccountFor(coin.address) } returns true
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val found = async { coordinator.getTokenMetadata(coin.address) }
        lookup.sent.await()
        val bs = coordinator.signAOutAndBIn()

        lookup.answer.complete(Result.success(TokenResult(coin, DataSource.Network)))

        // The caller still gets what it asked for; only the stores are B's.
        assertEquals(coin, found.await().getOrThrow().token)
        settle()
        assertEquals(bs, coordinator.wallet())
    }

    // endregion

    // region The same paths with nobody else signing in

    @Test
    fun `a refresh answered while A is still signed in is applied, stored and marked synced`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(listOf(mockk(relaxed = true)))
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(coin, 50.0), held(usdf, 3.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        val wallet = coordinator.wallet()
        assertEquals(dollars(50.0), wallet.balances[coin.address])
        assertEquals(dollars(3.0), wallet.balances[Mint.usdf])
        assertEquals(TokenSyncState.Synced, wallet.sync)
        assertEquals(1, wallet.serverLoads)
        assertEquals(coin.address, wallet.selected)
        assertEquals(2, wallet.tokenRows.size)
        assertEquals(2, wallet.balanceRows.size)
    }

    @Test
    fun `a debit's balance fetch answered while A is still signed in is applied and stored`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } returns Result.success(held(usdf, 4.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        coordinator.subtract(usdf, oneDollarOf(usdf))

        val wallet = coordinator.wallet()
        assertEquals(dollars(4.0), wallet.balances[Mint.usdf])
        assertEquals(1, wallet.balanceRows.size)
    }

    // region R3#7: a funded account the refresh could not read

    /** An account of [token] holding [quarks], as the accounts fetch returns it. */
    private fun account(token: Token, quarks: Long): AccountInfo = mockk(relaxed = true) {
        every { mint } returns token.address
        every { balance } returns quarks
    }

    @Test
    fun `money in an account whose token could not be read leaves the wallet incomplete`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(listOf(account(coin, 5_000L)))
        // The builder drops an account whose metadata lookup fails.
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns emptyList()
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertTrue(coordinator.hasUnreadFunds())
        assertFalse(coordinator.hasBalance())
        // What "synced" means is unchanged: the server answered and what could be read was applied.
        assertEquals(TokenSyncState.Synced, coordinator.syncState.value)
    }

    @Test
    fun `money read beside an account that could not be is still incomplete`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns
            Result.success(listOf(account(usdf, 3_000L), account(coin, 5_000L)))
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(usdf, 3.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertTrue(coordinator.hasUnreadFunds())
        assertTrue(coordinator.hasBalance())
    }

    @Test
    fun `an empty account whose token could not be read is not unread money`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns
            Result.success(listOf(account(usdf, 3_000L), account(coin, 0L)))
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(usdf, 3.0))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertFalse(coordinator.hasUnreadFunds())
    }

    @Test
    fun `a refresh that reads every funded account clears unread money`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(listOf(account(coin, 5_000L)))
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns emptyList()
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)
        coordinator.refresh()
        assertTrue(coordinator.hasUnreadFunds())

        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(coin, 50.0))
        assertTrue(coordinator.refresh())

        assertFalse(coordinator.hasUnreadFunds())
        assertTrue(coordinator.hasBalance())
    }

    @Test
    fun `a refresh that fails leaves unread money as it was found`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(listOf(account(coin, 5_000L)))
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns emptyList()
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)
        coordinator.refresh()

        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.failure(IllegalStateException("offline"))
        assertFalse(coordinator.refresh())

        assertTrue(coordinator.hasUnreadFunds())
    }

    @Test
    fun `A's unread money, found after B signed in, is not B's`() = runTest(dispatchers.dispatcher) {
        val accounts = Request<Result<List<AccountInfo>>>()
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers { accounts.answered() }
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns emptyList()
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        val refresh = async { coordinator.refresh() }
        accounts.sent.await()
        val bs = coordinator.signAOutAndBIn()
        accounts.answer.complete(Result.success(listOf(account(coin, 5_000L))))

        assertFalse(refresh.await())
        settle()
        assertFalse(coordinator.hasUnreadFunds())
        assertEquals(bs, coordinator.wallet())
    }

    @Test
    fun `unread money found for A is gone once A signs out and B signs in`() = runTest(dispatchers.dispatcher) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(listOf(account(coin, 5_000L)))
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns emptyList()
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)
        coordinator.refresh()
        assertTrue(coordinator.hasUnreadFunds())

        coordinator.reset()
        assertFalse(coordinator.hasUnreadFunds())
        coordinator.signAOutAndBIn()

        assertFalse(coordinator.hasUnreadFunds())
    }

    // endregion

    @Test
    fun `a refresh with nobody signed in still fails`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()

        assertFalse(coordinator.refresh())
        assertFailsWith<IllegalStateException> { coordinator.refreshTokenAccountOrThrow(Mint.usdf) }
    }

    @Test
    fun `a store pinned while A's database is open writes nothing to B's`() = runTest(dispatchers.dispatcher) {
        val pinned = assertNotNull(dataSource.pin())
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), B_ENTROPY)

        // A's database closed when B's opened. Whether these throw is Room's business; where they
        // land is the pin's.
        runCatching { pinned.upsertWithBalances(listOf(held(coin, 12.0))) }
        runCatching { pinned.upsert(listOf(coin)) }
        runCatching { pinned.clear() }

        val dao = FlipcashDatabase.requireInstance().tokenDao()
        assertTrue(dao.getAll().isEmpty())
        assertTrue(dao.getAllBalances().isEmpty())

        // And the other way: what B holds survives a clear pinned to A.
        dataSource.upsertWithBalances(listOf(held(usdf, 7.0)))
        runCatching { pinned.clear() }
        assertEquals(1, dao.getAllBalances().size)
    }

    // endregion

    // region a sign-in still reading its preferences when the next sign-in or sign-out happens

    /** Whose sign-in is in force, read from the coordinator's private field: nothing public names it. */
    private fun TokenCoordinator.signedIn(): AccountCluster? {
        val session = javaClass.getDeclaredField("session").apply { isAccessible = true }.get(this) as StateFlow<*>
        val current = session.value ?: return null
        return current.javaClass.getDeclaredField("owner").apply { isAccessible = true }.get(current) as AccountCluster
    }

    /** What the server would give A's sign-in if it were in force: a coin only A holds. */
    private fun serverHoldsACoinForA() {
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } returns Result.success(emptyList())
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(listOf(account(coin, 5_000L)))
        coEvery { tokenController.fetchPrimaryAccounts(b) } returns Result.failure(IllegalStateException("offline"))
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(coin, 5.0))
    }

    @Test
    fun `A's sign-in held at its preferences read while A signs out and B signs in changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        val paused = HeldResumptions(afterwards = dispatchers.dispatcher)
        val signInA = async(paused, start = CoroutineStart.UNDISPATCHED) { coordinator.onUserLoggedIn(a) }
        val readAnswered = paused.next()
        // Held inside the read, so A's sign-in is not in force yet.
        assertNull(coordinator.signedIn())

        val bs = coordinator.signAOutAndBIn()
        paused.release(readAnswered)
        signInA.await()
        settle()

        assertSame(b, coordinator.signedIn())
        assertEquals(bs, coordinator.wallet())

        // B is offline, so only a refresh made as A could bring the coin in.
        serverHoldsACoinForA()
        assertFalse(coordinator.refresh())

        coVerify(exactly = 0) { tokenController.fetchPrimaryAccounts(a) }
        assertEquals(Fiat.Zero, coordinator.currentBalance(coin.address))
        val dao = FlipcashDatabase.requireInstance().tokenDao()
        assertEquals(bs.tokenRows, dao.getAll().sortedBy { it.address })
        assertEquals(bs.balanceRows, dao.getAllBalances().sortedBy { it.tokenAddress })
    }

    @Test
    fun `A's sign-in held at its preferences read while A signs out signs nobody in`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        val paused = HeldResumptions(afterwards = dispatchers.dispatcher)
        val signInA = async(paused, start = CoroutineStart.UNDISPATCHED) { coordinator.onUserLoggedIn(a) }
        val readAnswered = paused.next()
        assertNull(coordinator.signedIn())

        coordinator.reset()
        paused.release(readAnswered)
        signInA.await()
        settle()

        assertNull(coordinator.signedIn())
        serverHoldsACoinForA()
        assertFalse(coordinator.refresh())

        coVerify(exactly = 0) { tokenController.fetchPrimaryAccounts(any()) }
        val dao = FlipcashDatabase.requireInstance().tokenDao()
        assertTrue(dao.getAll().isEmpty())
        assertTrue(dao.getAllBalances().isEmpty())
    }

    @Test
    fun `A's sign-in held at its preferences read while B signs in with no sign-out leaves B signed in`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        val paused = HeldResumptions(afterwards = dispatchers.dispatcher)
        val signInA = async(paused, start = CoroutineStart.UNDISPATCHED) { coordinator.onUserLoggedIn(a) }
        val readAnswered = paused.next()
        assertNull(coordinator.signedIn())

        coordinator.onUserLoggedIn(b)
        paused.release(readAnswered)
        signInA.await()
        settle()

        assertSame(b, coordinator.signedIn())
        serverHoldsACoinForA()
        assertFalse(coordinator.refresh())

        coVerify(exactly = 0) { tokenController.fetchPrimaryAccounts(a) }
        coVerify(exactly = 1) { tokenController.fetchPrimaryAccounts(b) }
        assertEquals(Fiat.Zero, coordinator.currentBalance(coin.address))
    }

    // endregion

    /** Runs what the coordinator launched on its own scope, which shares this test's scheduler. */
    private fun TestScope.settle() = runCurrent()

    private companion object {
        const val A_ENTROPY = "a-entropy"
        const val B_ENTROPY = "b-entropy"
    }
}
