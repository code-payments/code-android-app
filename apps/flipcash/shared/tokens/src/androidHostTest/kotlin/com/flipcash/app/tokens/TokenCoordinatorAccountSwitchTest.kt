package com.flipcash.app.tokens

import com.flipcash.app.core.backup.AccessKeyFunding
import com.flipcash.app.persistence.FlipcashDatabase
import com.flipcash.app.persistence.entities.TokenEntity
import com.flipcash.app.persistence.entities.TokenValuationEntity
import com.flipcash.app.persistence.init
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
import com.getcode.solana.keys.Mint
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.robolectric.RuntimeEnvironment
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
 * they did before the answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TokenCoordinatorAccountSwitchTest : TokenCoordinatorTestBase() {

    private val b: AccountCluster = mockk(relaxed = true)

    private fun dollars(usd: Double) = Fiat(usd, CurrencyCode.USD)

    private fun oneDollarOf(token: Token) = LocalFiat(
        underlyingTokenAmount = dollars(1.0),
        nativeAmount = dollars(1.0),
        rate = Rate.oneToOne,
        mint = token.address,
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

    /**
     * Starts [call] as A and holds A's [request] open while A signs out and B signs in. Then
     * [answer] reaches A's request and [call] finishes, and B's wallet must read as it did before.
     * Returns what [call] returned.
     */
    private suspend fun <T, R> TestScope.answeredAfterBSignsIn(
        coordinator: TokenCoordinator,
        request: Request<T>,
        answer: T,
        call: suspend () -> R,
    ): R {
        val pending = async { call() }
        request.sent.await()
        val bs = coordinator.signAOutAndBIn()
        request.answer.complete(answer)
        return pending.await().also {
            settle()
            assertEquals(bs, coordinator.wallet())
        }
    }

    // region P3: a refresh of every account, as the cold preflight of a paid send starts it

    @Test
    fun `a refresh answered for A after B signed in changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        val accounts = Request<Result<List<AccountInfo>>>()
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers { accounts.answered() }
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns listOf(held(coin, 50.0), held(usdf, 3.0))
        val coordinator = signedInCoordinator()

        val refreshed = answeredAfterBSignsIn(coordinator, accounts, Result.success(listOf(mockk(relaxed = true)))) {
            coordinator.refresh()
        }

        assertFalse(refreshed, "A's refresh did not refresh the wallet that is now signed in")
        assertEquals(TokenSyncState.Unknown, coordinator.syncStatusOnNextStart())
    }

    @Test
    fun `a refresh that fails for A after B signed in leaves B's sync status`() = runTest(dispatchers.dispatcher) {
        val accounts = Request<Result<List<AccountInfo>>>()
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers { accounts.answered() }
        val coordinator = signedInCoordinator()

        // Unknown, not Unavailable: nothing has been asked of the server for B yet.
        val refreshed = answeredAfterBSignsIn(coordinator, accounts, Result.failure(IllegalStateException("offline"))) {
            coordinator.refresh()
        }

        assertFalse(refreshed)
    }

    @Test
    fun `metadata refreshed for A after B signed in is not stored for B`() = runTest(dispatchers.dispatcher) {
        dataSource.upsertWithBalances(listOf(held(coin, 50.0)))
        val metadata = Request<Result<List<MintMetadata>>>()
        coEvery { tokenController.getTokenMetadata(any<List<Mint>>()) } coAnswers { metadata.answered() }
        serverIsUnreachable()
        val coordinator = signedInCoordinator()

        val refreshed = answeredAfterBSignsIn(coordinator, metadata, Result.success(listOf(coin.copy(name = "Coin, renamed")))) {
            coordinator.refresh()
        }

        assertFalse(refreshed)
    }

    // endregion

    // region R3 finding 3 and P3: the debit that follows an accepted payment

    @Test
    fun `a debit's balance fetch answered for A after B signed in changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        // A holds none of the mint in memory, so the debit asks the server for the balance.
        val account = Request<Result<TokenWithBalance>>()
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } coAnswers { account.answered() }
        val coordinator = signedInCoordinator()

        // The same mint B holds, with A's balance.
        answeredAfterBSignsIn(coordinator, account, Result.success(held(usdf, 400.0))) {
            coordinator.subtract(usdf, oneDollarOf(usdf))
        }
    }

    @Test
    fun `the fetch launched behind A's debit, answered after B signed in, changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        // A holds ten Dollars, so the debit is applied in memory and a fetch is launched behind it.
        dataSource.upsertWithBalances(listOf(held(usdf, 10.0)))
        val account = Request<Result<TokenWithBalance>>()
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } coAnswers { account.answered() }
        val coordinator = signedInCoordinator()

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
        val coordinator = signedInCoordinator()

        val read = answeredAfterBSignsIn(coordinator, account, Result.success(held(usdf, 400.0))) {
            runCatching { coordinator.refreshTokenAccountOrThrow(Mint.usdf) }
        }

        // A success here would tell the caller that the balance it reads next is fresh from the
        // server; what it would read is B's, restored from disk.
        assertTrue(read.isFailure)
    }

    @Test
    fun `B's own fetch of a mint is not skipped for A's fetch still in flight`() = runTest(dispatchers.dispatcher) {
        val forA = Request<Result<TokenWithBalance>>()
        coEvery { tokenController.fetchTokenAccount(a, Mint.usdf, any()) } coAnswers { forA.answered() }
        coEvery { tokenController.fetchTokenAccount(b, Mint.usdf, any()) } returns Result.success(held(usdf, 8.0))
        val coordinator = signedInCoordinator()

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
        val coordinator = signedInCoordinator()

        val found = answeredAfterBSignsIn(coordinator, lookup, Result.success(TokenResult(coin, DataSource.Network))) {
            coordinator.getTokenMetadata(coin.address)
        }

        // The caller still gets what it asked for; only the stores are B's.
        assertEquals(coin, found.getOrThrow().token)
    }

    // endregion

    // region The same paths with nobody else signing in

    @Test
    fun `a refresh answered while A is still signed in is applied, stored and marked synced`() = runTest(dispatchers.dispatcher) {
        serverHolds(listOf(mockk(relaxed = true)), listOf(held(coin, 50.0), held(usdf, 3.0)))
        val coordinator = signedInCoordinator()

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
        val coordinator = signedInCoordinator()

        coordinator.subtract(usdf, oneDollarOf(usdf))

        val wallet = coordinator.wallet()
        assertEquals(dollars(4.0), wallet.balances[Mint.usdf])
        assertEquals(1, wallet.balanceRows.size)
    }

    // region R3#7: a funded account the refresh could not read

    @Test
    fun `money in an account whose token could not be read leaves the wallet incomplete`() =
        refreshOf(listOf(account(coin, 5_000L)), emptyList(), unread = true, hasBalance = false)

    @Test
    fun `money read beside an account that could not be is still incomplete`() = refreshOf(
        listOf(account(usdf, 3_000L), account(coin, 5_000L)), listOf(held(usdf, 3.0)), unread = true, hasBalance = true,
    )

    @Test
    fun `an empty account whose token could not be read is not unread money`() = refreshOf(
        listOf(account(usdf, 3_000L), account(coin, 0L)), listOf(held(usdf, 3.0)), unread = false, hasBalance = true,
    )

    @Test
    fun `a refresh that reads every funded account clears unread money`() = runTest(dispatchers.dispatcher) {
        serverHolds(listOf(account(coin, 5_000L)), emptyList())
        val coordinator = signedInCoordinator()
        coordinator.refresh()
        assertTrue(coordinator.hasUnreadFunds())

        serverHolds(listOf(account(coin, 5_000L)), listOf(held(coin, 50.0)))
        assertTrue(coordinator.refresh())

        assertFalse(coordinator.hasUnreadFunds())
        assertTrue(coordinator.hasBalance())
    }

    @Test
    fun `a refresh that fails leaves unread money as it was found`() = runTest(dispatchers.dispatcher) {
        serverHolds(listOf(account(coin, 5_000L)), emptyList())
        val coordinator = signedInCoordinator()
        coordinator.refresh()

        serverIsUnreachable()
        assertFalse(coordinator.refresh())

        assertTrue(coordinator.hasUnreadFunds())
    }

    @Test
    fun `A's unread money, found after B signed in, is not B's`() = runTest(dispatchers.dispatcher) {
        val accounts = Request<Result<List<AccountInfo>>>()
        coEvery { tokenController.fetchPrimaryAccounts(a) } coAnswers { accounts.answered() }
        coEvery { tokenController.buildTokenBalances(any(), any()) } returns emptyList()
        val coordinator = signedInCoordinator()

        val refreshed = answeredAfterBSignsIn(coordinator, accounts, Result.success(listOf(account(coin, 5_000L)))) {
            coordinator.refresh()
        }

        assertFalse(refreshed)
        assertFalse(coordinator.hasUnreadFunds())
    }

    @Test
    fun `unread money found for A is gone once A signs out and B signs in`() = runTest(dispatchers.dispatcher) {
        serverHolds(listOf(account(coin, 5_000L)), emptyList())
        val coordinator = signedInCoordinator()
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
        serverHolds(listOf(account(coin, 5_000L)), listOf(held(coin, 5.0)))
        coEvery { tokenController.fetchPrimaryAccounts(b) } returns Result.failure(IllegalStateException("offline"))
    }

    /**
     * Starts A's sign-in and holds it at its preferences read, where it is not in force yet. It is
     * let go once [whileHeld] has run, and its result is what [whileHeld] returned.
     */
    private suspend fun <T> TestScope.signInAHeldAtPreferencesRead(
        coordinator: TokenCoordinator,
        whileHeld: suspend () -> T,
    ): T {
        val paused = HeldResumptions(afterwards = dispatchers.dispatcher)
        val signInA = async(paused, start = CoroutineStart.UNDISPATCHED) { coordinator.onUserLoggedIn(a) }
        val readAnswered = paused.next()
        assertNull(coordinator.signedIn())

        return whileHeld().also {
            paused.release(readAnswered)
            signInA.await()
            settle()
        }
    }

    @Test
    fun `A's sign-in held at its preferences read while A signs out and B signs in changes nothing of B's`() = runTest(dispatchers.dispatcher) {
        val coordinator = coordinator()
        val bs = signInAHeldAtPreferencesRead(coordinator) { coordinator.signAOutAndBIn() }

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
        signInAHeldAtPreferencesRead(coordinator) { coordinator.reset() }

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
        signInAHeldAtPreferencesRead(coordinator) { coordinator.onUserLoggedIn(b) }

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
}
