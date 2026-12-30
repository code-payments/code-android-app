package com.flipcash.app.tokens

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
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
import com.getcode.solana.keys.base58
import com.getcode.utils.network.NetworkConnectivityListener
import com.getcode.utils.network.NetworkState
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Money in an account whose token a refresh could not read, across a restart of the same account
 * with no sign-out between.
 *
 * A wallet that reads as empty is only known to be empty once a refresh has read every funded
 * account. Each test ends one coordinator and starts the next on the same preferences file and
 * Room database, which is what a cold start of a signed-in account does. The coordinator, the data
 * source, the preferences store and Room are the real ones; only the network is faked.
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class TokenCoordinatorUnreadFundsRestartTest {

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

    private val usdf: Token = MintMetadata.usdf

    /** A token whose metadata the balance build cannot read in these tests. */
    private val coin: Token = usdf.copy(
        address = Mint(List(32) { 7.toByte() }),
        name = "Coin",
        symbol = "COIN",
    )

    private fun held(token: Token, usd: Double) =
        TokenWithBalance(token, Fiat(usd, CurrencyCode.USD), tokenQuarks = 1_000L)

    /** An account of [token] holding [quarks], as the accounts fetch returns it. */
    private fun account(token: Token, quarks: Long): AccountInfo = mockk(relaxed = true) {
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
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), "a-entropy")
    }

    @After
    fun tearDown() {
        FlipcashDatabase.closeDb()
        unmockkObject(AppProcessLifecycle)
    }

    private fun coordinator(dataSource: TokenDataSource = this.dataSource) = TokenCoordinator(
        preferencesFiles = PreferencesFiles { name -> preferencesFile(name) },
        tokenController = tokenController,
        accountController = accountController,
        networkObserver = networkObserver,
        exchange = exchange,
        dataSource = dataSource,
        dispatchers = dispatchers,
    )

    private fun preferencesFile(name: String) = File(tmp.root, "$name.preferences_pb")

    /** The server holds [accounts], of which the balance build can read [readable]. */
    private fun serverHolds(accounts: List<AccountInfo>, readable: List<TokenWithBalance>) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.success(accounts)
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns readable
        // A start that already holds tokens also asks for their metadata; it has not changed.
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } returns Result.success(emptyList())
    }

    private fun serverIsUnreachable() {
        coEvery { tokenController.fetchPrimaryAccounts(a) } returns Result.failure(IllegalStateException("offline"))
    }

    /**
     * Ends this coordinator the way the process ending does: its scope stops, which also frees
     * the preferences file for the coordinator of the next start. Nothing is reset, since the
     * account never signed out.
     */
    private suspend fun TokenCoordinator.endProcess() {
        val scope = javaClass.getDeclaredField("scope").apply { isAccessible = true }.get(this) as CoroutineScope
        scope.coroutineContext.job.cancelAndJoin()
    }

    /** One start of the app for A that refreshes once, then ends. */
    private suspend fun startRefreshAndEnd(): TokenCoordinator {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)
        assertTrue(coordinator.refresh())
        return coordinator.also { it.endProcess() }
    }

    // region an unread funded account, then a restart

    @Test
    fun `unread money is still unread after a restart whose first refresh fails`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, 5_000L)), readable = emptyList())
        val first = startRefreshAndEnd()
        assertTrue(first.hasUnreadFunds())
        assertEquals(TokenSyncState.Synced, first.syncState.value)

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        // Known before any refresh answers: the payer reads this to decide whether to fetch.
        assertTrue(restarted.hasUnreadFunds())
        assertFalse(restarted.hasBalance())
        assertEquals(TokenSyncState.Synced, restarted.syncState.value)

        assertFalse(restarted.refresh())

        assertTrue(restarted.hasUnreadFunds())
        assertFalse(restarted.hasBalance())
    }

    @Test
    fun `unread money is still unread while the first refresh after a restart hangs`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, 5_000L)), readable = emptyList())
        startRefreshAndEnd()

        val asked = CompletableDeferred<Unit>()
        val answer = CompletableDeferred<Result<List<AccountInfo>>>()
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers {
            asked.complete(Unit)
            answer.await()
        }
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        val refresh = async { restarted.refresh() }
        asked.await()

        // The request is out and unanswered: the wallet reads as empty and is not known to be.
        assertTrue(restarted.hasUnreadFunds())
        assertFalse(restarted.hasBalance())

        // Once the server answers and the account can be read, the money is there and nothing is unread.
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(coin, 50.0))
        answer.complete(Result.success(listOf(account(coin, 5_000L))))

        assertTrue(refresh.await())
        assertFalse(restarted.hasUnreadFunds())
        assertTrue(restarted.hasBalance())
    }

    @Test
    fun `a refresh that reads every funded account ends unread money for later restarts too`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, 5_000L)), readable = emptyList())
        assertTrue(startRefreshAndEnd().hasUnreadFunds())

        // The second start can read the account, and the money is then spent down to nothing.
        serverHolds(accounts = listOf(account(coin, 0L)), readable = emptyList())
        assertFalse(startRefreshAndEnd().hasUnreadFunds())

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertFalse(restarted.hasUnreadFunds())
        assertFalse(restarted.refresh())
        assertFalse(restarted.hasUnreadFunds())
        assertEquals(TokenSyncState.Synced, restarted.syncState.value)
    }

    @Test
    fun `money that goes unread on a later refresh is unread after the restart that follows`() = runTest(dispatchers.dispatcher) {
        // The first start reads the whole wallet, so it is recorded as complete.
        serverHolds(accounts = listOf(account(usdf, 3_000L)), readable = listOf(held(usdf, 3.0)))
        assertFalse(startRefreshAndEnd().hasUnreadFunds())

        // The second start finds a funded account it cannot read.
        serverHolds(
            accounts = listOf(account(usdf, 3_000L), account(coin, 5_000L)),
            readable = listOf(held(usdf, 3.0)),
        )
        assertTrue(startRefreshAndEnd().hasUnreadFunds())

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertTrue(restarted.hasUnreadFunds())
    }

    @Test
    fun `a wallet synced before completeness was recorded is unread until a refresh reads it`() = runTest(dispatchers.dispatcher) {
        // What an earlier build left behind: the account has synced, with no word on whether the
        // sync read every funded account.
        val store = CoroutineScope(dispatchers.IO + SupervisorJob())
        PreferenceDataStoreFactory.create(scope = store) { preferencesFile("selected-token") }
            .edit { it[booleanPreferencesKey("hasSyncedTokens")] = true }
        store.coroutineContext.job.cancelAndJoin()

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertEquals(TokenSyncState.Synced, restarted.syncState.value)
        assertTrue(restarted.hasUnreadFunds())

        serverHolds(accounts = emptyList(), readable = emptyList())
        assertTrue(restarted.refresh())

        assertFalse(restarted.hasUnreadFunds())
    }

    // endregion

    // region two refreshes of one sign-in whose records reach the disk out of order

    /** An account of [token] the build could read, holding nothing. */
    private fun empty(token: Token) = TokenWithBalance(token, Fiat(0.0, CurrencyCode.USD), tokenQuarks = 0L)

    /**
     * Starts a refresh and stops it once its answer is applied in memory, with its record of
     * whether every funded account was read still to be written. Returns the refresh and the
     * resumption it is stopped at.
     *
     * That is the first time it is dispatched after the balances are in memory. The preference
     * store runs a write's transform in the caller's context, so a refresh that writes next is
     * stopped with its write at the head of the store's queue: a refresh started after it applies
     * its balances but cannot finish its own write until this one is released.
     */
    private suspend fun TestScope.refreshHeldBeforeItsRecord(
        coordinator: TokenCoordinator,
        paused: HeldResumptions,
    ): Pair<Deferred<Boolean>, Runnable> {
        val refresh = async(paused, start = CoroutineStart.UNDISPATCHED) { coordinator.refresh() }
        var resumption = paused.next()
        while (coordinator.serverLoads.value == 0) {
            resumption.run()
            resumption = paused.next()
        }
        return refresh to resumption
    }

    @Test
    fun `a complete refresh recorded after a later incomplete one leaves the money unread after a restart`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        // The older refresh reads the whole wallet, one empty account, and stops before recording it.
        serverHolds(accounts = listOf(account(usdf, 0L)), readable = listOf(empty(usdf)))
        val paused = HeldResumptions(afterwards = dispatchers.dispatcher)
        val (older, record) = refreshHeldBeforeItsRecord(coordinator, paused)
        assertFalse(coordinator.hasUnreadFunds())

        // The newer one finds a funded account it cannot read, and finishes first.
        serverHolds(
            accounts = listOf(account(usdf, 0L), account(coin, 5_000L)),
            readable = listOf(empty(usdf)),
        )
        // The older one is stopped short of the preference store, so the newer one's record is on
        // disk before the older one is let go.
        val newer = async { coordinator.refresh() }
        assertTrue(withinRealTime("the newer refresh") { newer.await() })
        assertTrue(coordinator.hasUnreadFunds())

        paused.release(record)
        assertTrue(withinRealTime("the older refresh") { older.await() })
        assertTrue(coordinator.hasUnreadFunds())
        coordinator.endProcess()

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertTrue(restarted.hasUnreadFunds())
        assertFalse(restarted.refresh())
        assertTrue(restarted.hasUnreadFunds())
        assertFalse(restarted.hasBalance())
        assertEquals(TokenSyncState.Synced, restarted.syncState.value)
    }

    @Test
    fun `an incomplete refresh recorded after a later complete one leaves nothing unread after a restart`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        // The older refresh finds a funded account it cannot read, and stops before recording it.
        serverHolds(
            accounts = listOf(account(usdf, 0L), account(coin, 5_000L)),
            readable = listOf(empty(usdf)),
        )
        val paused = HeldResumptions(afterwards = dispatchers.dispatcher)
        val (older, record) = refreshHeldBeforeItsRecord(coordinator, paused)
        assertTrue(coordinator.hasUnreadFunds())

        // The newer one reads the whole wallet. The older one is stopped inside its write to the
        // preference store, at the head of the store's queue, so the newer one's write waits
        // behind it: the older one is let go once the newer one's balances are showing.
        serverHolds(accounts = listOf(account(usdf, 0L)), readable = listOf(empty(usdf)))
        val newer = async { coordinator.refresh() }
        withinRealTime("the newer refresh's balances") { coordinator.serverLoads.first { it == 2 } }
        assertFalse(coordinator.hasUnreadFunds())

        paused.release(record)
        assertTrue(withinRealTime("the newer refresh") { newer.await() })
        assertTrue(withinRealTime("the older refresh") { older.await() })
        assertFalse(coordinator.hasUnreadFunds())
        coordinator.endProcess()

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertFalse(restarted.hasUnreadFunds())
        assertFalse(restarted.refresh())
        assertFalse(restarted.hasUnreadFunds())
        assertEquals(TokenSyncState.Synced, restarted.syncState.value)
    }

    // endregion

    // region two refreshes of one sign-in that reach Room out of order

    private val tokenDao get() = FlipcashDatabase.requireInstance().tokenDao()

    /** The USDF balance in Room, which is what the next start shows until a refresh answers. */
    private suspend fun storedUsdfQuarks(): Long? = tokenDao.getBalance(usdf.address.base58())?.balanceQuarks

    private val sevenDollars = TokenWithBalance(usdf, Fiat(7.0, CurrencyCode.USD), tokenQuarks = 7_000_000L)

    /**
     * Stops the first refresh to reach Room one step short of it: where it turns its first token
     * into a row, the last thing it does before it writes. Its answer is in memory by then and
     * nothing of it is in Room.
     *
     * [HeldResumptions] cannot stop a refresh there. Nothing suspends between its answer reaching
     * memory and its write, and the write has run on Room's thread by the time the refresh is
     * next dispatched. So the refresh runs on a thread of its own, which waits here for [release].
     */
    private class HeldBeforeRoom {
        private val reached = CompletableDeferred<Unit>()
        private val released = CountDownLatch(1)
        private val first = AtomicBoolean(true)

        val mapper: TokenToEntityMapper = spyk(TokenToEntityMapper()).also { mapper ->
            every { mapper.map(any()) } answers {
                if (first.compareAndSet(true, false)) {
                    reached.complete(Unit)
                    check(released.await(20, TimeUnit.SECONDS)) { "Waited 20 seconds to be let on to Room" }
                }
                callOriginal()
            }
        }

        suspend fun awaitReached() = withinRealTime("a refresh to reach its Room write") { reached.await() }

        fun release() = released.countDown()
    }

    /**
     * Two refreshes of one sign-in whose writes reach Room in the other order. The older one is
     * stopped before it has written anything. The newer one, which read the whole wallet and found
     * seven dollars of USDF, finishes. Then the older one is let go.
     *
     * The older one has to leave Room as the newer one left it, token rows included: a token row
     * written again replaces the one there, and Room deletes the replaced row's balance with it.
     * So the balance is checked whether the older refresh read USDF as empty or as the same seven
     * dollars, and after the database has been closed and opened again.
     */
    private fun olderRefreshReachesRoomAfterTheNewer(
        olderReadTheSameBalance: Boolean,
        olderReadEveryFundedAccount: Boolean,
    ) = runTest(dispatchers.dispatcher) {
        val held = HeldBeforeRoom()
        val coordinator = coordinator(
            TokenDataSource(held.mapper, entityToToken, RelationToTokenWithBalanceMapper(entityToToken)),
        )
        coordinator.onUserLoggedIn(a)

        val (olderAccount, olderRead) =
            if (olderReadTheSameBalance) account(usdf, 7_000_000L) to sevenDollars else account(usdf, 0L) to empty(usdf)
        serverHolds(
            accounts = listOfNotNull(olderAccount, account(coin, 5_000L).takeIf { !olderReadEveryFundedAccount }),
            readable = listOf(olderRead),
        )
        val older = async(Dispatchers.IO) { coordinator.refresh() }
        held.awaitReached()
        try {
            assertEquals(1, coordinator.serverLoads.value)
            assertEquals(!olderReadEveryFundedAccount, coordinator.hasUnreadFunds())
            assertTrue(tokenDao.getAll().isEmpty(), "the older refresh is stopped before it writes to Room")

            serverHolds(accounts = listOf(account(usdf, 7_000_000L)), readable = listOf(sevenDollars))
            val newer = async { coordinator.refresh() }
            assertTrue(withinRealTime("the newer refresh") { newer.await() })
            assertEquals(7_000_000L, storedUsdfQuarks())
            assertFalse(coordinator.hasUnreadFunds())
        } finally {
            held.release()
        }
        assertTrue(withinRealTime("the older refresh") { older.await() })

        // Memory, Room and the record of a complete read are all the newer refresh's.
        assertEquals(7_000_000L, coordinator.currentBalance(usdf.address).quarks)
        assertFalse(coordinator.hasUnreadFunds())
        assertEquals(7_000_000L, storedUsdfQuarks())
        coordinator.endProcess()

        // The next start opens the database again and is offline, so Room and the record are all
        // it has: a wallet recorded as read in full must not come back empty.
        FlipcashDatabase.closeDb()
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), "a-entropy")
        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertFalse(restarted.refresh())
        assertEquals(TokenSyncState.Synced, restarted.syncState.value)
        assertFalse(restarted.hasUnreadFunds())
        assertEquals(7_000_000L, storedUsdfQuarks())
        assertEquals(7_000_000L, restarted.currentBalance(usdf.address).quarks)
        assertTrue(restarted.hasBalance())
    }

    @Test
    fun `an older complete refresh's empty balance written after a newer one's does not replace it for the restart`() =
        olderRefreshReachesRoomAfterTheNewer(olderReadTheSameBalance = false, olderReadEveryFundedAccount = true)

    @Test
    fun `an older incomplete refresh's empty balance written after a newer complete one's does not replace it for the restart`() =
        olderRefreshReachesRoomAfterTheNewer(olderReadTheSameBalance = false, olderReadEveryFundedAccount = false)

    @Test
    fun `an older complete refresh's equal balance written after a newer one's leaves it in Room for the restart`() =
        olderRefreshReachesRoomAfterTheNewer(olderReadTheSameBalance = true, olderReadEveryFundedAccount = true)

    @Test
    fun `an older incomplete refresh's equal balance written after a newer complete one's leaves it in Room for the restart`() =
        olderRefreshReachesRoomAfterTheNewer(olderReadTheSameBalance = true, olderReadEveryFundedAccount = false)

    // endregion

    // region a metadata update that lands before an accounts fetch that fails

    /**
     * A funded wallet whose token metadata changes in a refresh whose accounts fetch then fails.
     * The metadata write replaced the token's Room row, and deleting the old row deleted its
     * balance (the valuation's foreign key cascades), so the next start found the token with no
     * balance: an empty wallet that no refresh had found empty.
     */
    @Test
    fun `a metadata update followed by a failed accounts fetch keeps the wallet's cached balance for the restart`() =
        runTest(dispatchers.dispatcher) {
            serverHolds(accounts = listOf(account(usdf, 7_000_000L)), readable = listOf(sevenDollars))
            startRefreshAndEnd()
            assertEquals(7_000_000L, storedUsdfQuarks())

            // The next start reads fresh metadata for the token it holds, then loses the accounts fetch.
            val renamed = usdf.copy(name = "Renamed")
            serverIsUnreachable()
            coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } returns Result.success(listOf(renamed))
            val second = coordinator()
            second.onUserLoggedIn(a)
            assertFalse(second.refresh())
            second.endProcess()

            assertEquals("Renamed", tokenDao.getByMint(usdf.address.base58())?.name)
            assertEquals(7_000_000L, storedUsdfQuarks())

            // A restart that cannot reach the server shows the $7 it held, not a wallet found empty.
            val restarted = coordinator()
            restarted.onUserLoggedIn(a)

            assertTrue(restarted.hasBalance())
            assertEquals(7.0, restarted.balanceForToken(usdf).decimalValue)
            assertFalse(restarted.hasUnreadFunds())
            assertEquals(TokenSyncState.Synced, restarted.syncState.value)
        }

    // endregion

    // region controls: a wallet known to be empty

    @Test
    fun `a wallet a refresh found empty is known to be empty after a restart whose first refresh fails`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = emptyList(), readable = emptyList())
        val first = startRefreshAndEnd()
        assertFalse(first.hasUnreadFunds())

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertFalse(restarted.hasUnreadFunds())
        assertFalse(restarted.refresh())

        // Synced, empty and nothing unread: the payer may call this wallet short.
        assertFalse(restarted.hasUnreadFunds())
        assertFalse(restarted.hasBalance())
        assertEquals(TokenSyncState.Synced, restarted.syncState.value)
    }

    @Test
    fun `an empty account whose token could not be read is not unread money after a restart`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, 0L)), readable = emptyList())
        assertFalse(startRefreshAndEnd().hasUnreadFunds())

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertFalse(restarted.hasUnreadFunds())
        assertEquals(TokenSyncState.Synced, restarted.syncState.value)
    }

    @Test
    fun `an account that has never synced has nothing unread and is not synced`() = runTest(dispatchers.dispatcher) {
        serverIsUnreachable()
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        // Never synced is its own answer, and the payer already fetches before calling it short.
        assertEquals(TokenSyncState.Unknown, coordinator.syncState.value)
        assertFalse(coordinator.hasUnreadFunds())
    }

    // endregion

    // region balances above Long.MAX_VALUE

    /** The server's balance is unsigned; one above [Long.MAX_VALUE] arrives as a negative [Long]. */
    private val aboveSignedMax = (Long.MAX_VALUE.toULong() + 5uL).toLong()

    @Test
    fun `money above the signed range in an account that could not be read is unread`() = runTest(dispatchers.dispatcher) {
        assertTrue(aboveSignedMax < 0)
        serverHolds(accounts = listOf(account(coin, aboveSignedMax)), readable = emptyList())
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertTrue(coordinator.hasUnreadFunds())
        assertFalse(coordinator.hasBalance())
    }

    @Test
    fun `the largest unsigned balance in an account that could not be read is unread`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, ULong.MAX_VALUE.toLong())), readable = emptyList())
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertTrue(coordinator.hasUnreadFunds())
    }

    @Test
    fun `money above the signed range is still unread after a restart whose first refresh fails`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, aboveSignedMax)), readable = emptyList())
        startRefreshAndEnd()

        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertTrue(restarted.hasUnreadFunds())
    }

    @Test
    fun `money above the signed range in an account that was read is not unread`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, aboveSignedMax)), readable = listOf(held(coin, 50.0)))
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertFalse(coordinator.hasUnreadFunds())
        assertTrue(coordinator.hasBalance())
    }

    @Test
    fun `an ordinary balance in an account that could not be read is unread`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, 5_000L)), readable = emptyList())
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertTrue(coordinator.hasUnreadFunds())
    }

    @Test
    fun `a zero balance in an account that could not be read is not unread`() = runTest(dispatchers.dispatcher) {
        serverHolds(accounts = listOf(account(coin, 0L)), readable = emptyList())
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)

        assertTrue(coordinator.refresh())

        assertFalse(coordinator.hasUnreadFunds())
    }

    // endregion

    // region a refresh whose answer comes after a later refresh's

    /**
     * Makes the first metadata lookup wait for [gate], and says on [reached] that it has. The
     * accounts fetch of a refresh is made before the lookup returns, so a refresh stopped here
     * holds the accounts as they were when it asked.
     */
    private fun firstMetadataLookupWaits(reached: CompletableDeferred<Unit>, gate: CompletableDeferred<Unit>) {
        val first = AtomicBoolean(true)
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } coAnswers {
            if (first.compareAndSet(true, false)) {
                reached.complete(Unit)
                gate.await()
            }
            Result.success(emptyList())
        }
    }

    /** The wallet as the accounts fetch of the next refresh will find it; [asked] says when it has. */
    private fun walletIs(
        accounts: List<AccountInfo>,
        readable: List<TokenWithBalance>,
        asked: CompletableDeferred<Unit>? = null,
    ) {
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers {
            asked?.complete(Unit)
            Result.success(accounts)
        }
        // Keyed on the accounts: a refresh held up after its fetch builds from what it fetched,
        // not from what the wallet is by then.
        coEvery { tokenController.buildTokenBalances(accounts, any()) } returns readable
    }

    /**
     * A refresh that fetched an empty USDF account and is held up by its metadata lookup while a
     * later refresh finds seven dollars and finishes. Then the earlier one is let go.
     *
     * Its answer is older than what the wallet shows, however late it comes, so it must leave
     * memory, Room and the completeness record as the later refresh left them.
     */
    @Test
    fun `an older refresh held up by its metadata lookup does not replace a newer one's balance`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)
        // A token the wallet already holds, so a refresh has metadata to look up.
        walletIs(listOf(account(usdf, 1_000_000L)), listOf(held(usdf, 1.0)))
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } returns Result.success(emptyList())
        assertTrue(coordinator.refresh())

        val reached = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        firstMetadataLookupWaits(reached, gate)
        val asked = CompletableDeferred<Unit>()
        walletIs(listOf(account(usdf, 0L)), listOf(empty(usdf)), asked)
        val older = async(Dispatchers.IO) { coordinator.refresh() }
        withinRealTime("the older refresh's metadata lookup") { reached.await() }
        withinRealTime("the older refresh's accounts fetch") { asked.await() }

        walletIs(listOf(account(usdf, 7_000_000L)), listOf(sevenDollars))
        val newer = async { coordinator.refresh() }
        assertTrue(withinRealTime("the newer refresh") { newer.await() })
        assertEquals(7_000_000L, coordinator.currentBalance(usdf.address).quarks)
        assertEquals(7_000_000L, storedUsdfQuarks())

        gate.complete(Unit)
        assertTrue(withinRealTime("the older refresh") { older.await() })

        assertEquals(7_000_000L, coordinator.currentBalance(usdf.address).quarks)
        assertEquals(7_000_000L, storedUsdfQuarks())
        assertFalse(coordinator.hasUnreadFunds())
        assertEquals(TokenSyncState.Synced, coordinator.syncState.value)
        assertEquals(2, coordinator.serverLoads.value, "the older answer was not counted as a load")
        coordinator.endProcess()

        FlipcashDatabase.closeDb()
        FlipcashDatabase.init(RuntimeEnvironment.getApplication(), "a-entropy")
        serverIsUnreachable()
        val restarted = coordinator()
        restarted.onUserLoggedIn(a)

        assertEquals(7.0, restarted.balanceForToken(usdf).decimalValue)
        assertFalse(restarted.hasUnreadFunds())
    }

    /**
     * The earlier of two refreshes is the only one that answers: the later one fails. Turning the
     * earlier one away for being earlier would leave the wallet on its balances from before both.
     */
    @Test
    fun `an older refresh is applied when the newer one it was started before fails`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        coordinator.onUserLoggedIn(a)
        walletIs(listOf(account(usdf, 1_000_000L)), listOf(held(usdf, 1.0)))
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } returns Result.success(emptyList())
        assertTrue(coordinator.refresh())

        val reached = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        firstMetadataLookupWaits(reached, gate)
        val asked = CompletableDeferred<Unit>()
        walletIs(listOf(account(usdf, 7_000_000L)), listOf(sevenDollars), asked)
        val older = async(Dispatchers.IO) { coordinator.refresh() }
        withinRealTime("the older refresh's metadata lookup") { reached.await() }
        withinRealTime("the older refresh's accounts fetch") { asked.await() }

        serverIsUnreachable()
        val newer = async { coordinator.refresh() }
        assertFalse(withinRealTime("the newer refresh") { newer.await() })
        assertEquals(1_000_000L, coordinator.currentBalance(usdf.address).quarks)

        gate.complete(Unit)
        assertTrue(withinRealTime("the older refresh") { older.await() })

        assertEquals(7_000_000L, coordinator.currentBalance(usdf.address).quarks)
        assertEquals(7_000_000L, storedUsdfQuarks())
        assertEquals(TokenSyncState.Synced, coordinator.syncState.value)
    }

    // endregion

    // region a single-account write that outlives its sign-in

    /**
     * An account fetch that answered and is stopped before its write reaches Room, while the
     * account signs out and signs in again. Room's database is the same one: it is only emptied.
     * The write belongs to the sign-in that ended, so it lands nowhere.
     */
    @Test
    fun `a token account write stopped before Room does not land after the account signs out and in again`() = runTest(dispatchers.dispatcher) {
        val held = HeldBeforeRoom()
        val coordinator = coordinator(
            TokenDataSource(held.mapper, entityToToken, RelationToTokenWithBalanceMapper(entityToToken)),
        )
        coordinator.onUserLoggedIn(a)
        coEvery { tokenController.fetchTokenAccount(any(), any(), any()) } returns Result.success(sevenDollars)

        val fetch = async(Dispatchers.IO) { runCatching { coordinator.refreshTokenAccountOrThrow(usdf.address) } }
        held.awaitReached()
        try {
            coordinator.reset()
            coordinator.onUserLoggedIn(a)
        } finally {
            held.release()
        }
        withinRealTime("the stopped fetch") { fetch.await() }

        assertTrue(tokenDao.getAll().isEmpty(), "the ended sign-in's token row is not in Room")
        assertEquals(null, storedUsdfQuarks())
        assertFalse(coordinator.hasBalance())
    }

    // endregion
}
