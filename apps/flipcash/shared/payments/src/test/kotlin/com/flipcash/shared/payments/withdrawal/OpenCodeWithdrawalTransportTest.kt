package com.flipcash.shared.payments.withdrawal

import com.codeinc.opencode.gen.common.v1.solanaAccountId
import com.codeinc.opencode.gen.currency.v1.coreMintFiatExchangeRate
import com.codeinc.opencode.gen.currency.v1.launchpadCurrencyReserveState
import com.codeinc.opencode.gen.currency.v1.verifiedCoreMintFiatExchangeRate
import com.codeinc.opencode.gen.currency.v1.verifiedLaunchpadCurrencyReserveState
import com.flipcash.app.core.time.TimeProvider
import com.flipcash.app.tokens.Rational
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.models.UserFlags
import com.flipcash.services.user.UserManager
import com.getcode.opencode.controllers.CurrencyController
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.extensions.fractionDigits
import com.getcode.opencode.internal.manager.VerifiedProtoManager
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.opencode.model.accounts.AccountType
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdc
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.model.transactions.SwapFundingSource
import com.getcode.opencode.model.transactions.SwapMetadata
import com.getcode.opencode.model.transactions.SwapState
import com.getcode.opencode.model.transactions.VerifiedSwapMetadata
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import io.mockk.clearMocks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The transport over the shipped verified calculator and proof cache, with only the network mocked: a proof
 * is saved, ages and is replaced here the way the live stream does it.
 */
class OpenCodeWithdrawalTransportTest {

    private val accountKey = PublicKey(List(32) { 1 })
    private val owner = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns accountKey
    }
    private val other = mockk<AccountCluster>(relaxed = true) {
        every { authorityPublicKey } returns PublicKey(List(32) { 2 })
    }
    private val moony = Mint(List(32) { 7 })
    private val destination = PublicKey(List(32) { 22 })
    private val destinationOwner = PublicKey(List(32) { 21 })
    private val swapId = SwapId(PublicKey(List(32) { 40 }).bytes)
    private val fundingId = List<Byte>(32) { 41 }

    private var now = Instant.fromEpochSeconds(1_800_000_000)
    private val proofs = proofCache(object : Clock {
        override fun now(): Instant = this@OpenCodeWithdrawalTransportTest.now
    })
    /** What the server streams when the calculator has to ask for a proof. */
    private var onFetch: () -> Unit = {}
    private val currencies = mockk<CurrencyController> {
        coEvery { getLiveMintData(any(), any(), any()) } coAnswers {
            onFetch()
            Result.success(Unit)
        }
    }

    private var signedIn: AccountCluster? = owner
    private val transactions = mockk<TransactionOperations>()
    private val tokens = mockk<TokenCoordinator> {
        coEvery { refresh() } returns true
    }
    /** What the server says of moony now, and what happens while it is asked. */
    private var metadata: Result<List<Token>> = Result.success(listOf(launchpadToken(moony)))
    private var onMetadata: () -> Unit = {}
    private val tokenController = mockk<TokenController> {
        coEvery { getTokenMetadata(any<List<Mint>>()) } coAnswers {
            onMetadata()
            metadata
        }
    }
    /** What the server says the flat fee is now, and what happens while it is asked. */
    private var fee: Result<Long?> = Result.success(500_000L)
    private var onFee: () -> Unit = {}
    private val accounts = mockk<AccountController> {
        coEvery { getUserFlags() } coAnswers {
            onFee()
            fee.map { mockk<UserFlags>() }
        }
    }
    private val flags = mockk<UserFlagsCoordinator> {
        coEvery { withdrawalFeeFor(any()) } answers { fee.getOrThrow()?.let { Fiat(it, CurrencyCode.USD) } }
    }
    private val swapRepository = mockk<SwapRepository>()
    private val transport = OpenCodeWithdrawalTransport(
        transactions = transactions,
        swaps = swapRepository,
        tokenCoordinator = tokens,
        verifiedFiatCalculator = calculator(proofs, currencies),
        tokenController = tokenController,
        accounts = accounts,
        userFlags = flags,
        userManager = mockk<UserManager> { every { accountCluster } answers { signedIn } },
        time = object : TimeProvider {
            override fun now(): Instant = this@OpenCodeWithdrawalTransportTest.now
        },
    )

    @BeforeTest
    fun setUp() = CurveTestInitializer.initialize()

    private fun saveRate(currency: CurrencyCode, fx: Double) = proofs.saveRates(
        listOf(
            verifiedCoreMintFiatExchangeRate {
                exchangeRate = coreMintFiatExchangeRate {
                    currencyCode = currency.name
                    exchangeRate = fx
                    timestamp = signedNow()
                }
            },
        ),
    )

    private fun saveReserve(supply: Long = SUPPLY) = proofs.saveReserveStates(
        listOf(
            verifiedLaunchpadCurrencyReserveState {
                reserveState = launchpadCurrencyReserveState {
                    mint = solanaAccountId { value = ByteString.copyFrom(moony.bytes.toByteArray()) }
                    supplyFromBonding = supply
                    timestamp = signedNow()
                }
            },
        ),
    )

    private fun signedNow(): Timestamp = Timestamp.newBuilder().setSeconds(now.epochSeconds).build()

    // region 2: balances come from the owner's own response

    @Test
    fun `Dollars the account response leaves out are not held, whatever the wallet still shows`() = runTest {
        coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.success(listOf(account(moony, 500L)))

        val holdings = transport.holdings(owner).getOrThrow()

        assertEquals(mapOf(moony to 500L), holdings.quarks)
        coVerify(exactly = 1) { tokenController.fetchPrimaryAccounts(owner) }
    }

    @Test
    fun `balances are only the primary accounts of the owner`() = runTest {
        coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.success(
            listOf(
                account(Mint.usdf, 5_000_000L),
                account(moony, 500L),
                account(moony, 70L).copy(accountType = AccountType.Swap),
            ),
        )

        assertEquals(mapOf(Mint.usdf to 5_000_000L, moony to 500L), transport.holdings(owner).getOrThrow().quarks)
    }

    @Test
    fun `an entry that can't be trusted fails the read instead of being dropped`() = runTest {
        val good = account(Mint.usdf, 5_000_000L)
        val untrusted = mapOf(
            "another authority" to listOf(good.copy(authority = other.authorityPublicKey)),
            "another owner" to listOf(good.copy(owner = other.authorityPublicKey)),
            "no source" to listOf(good.copy(balanceSource = AccountInfo.BalanceSource.Unknown)),
            "negative" to listOf(good.copy(balance = -1L)),
            "listed twice" to listOf(good, good.copy(balance = 1L)),
        ) + AccountInfo.ManagementState.entries.filter { it != AccountInfo.ManagementState.Locked }.map { state ->
            "cached while $state" to
                listOf(good.copy(balanceSource = AccountInfo.BalanceSource.Cache, managementState = state))
        }
        for ((why, accounts) in untrusted) {
            coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.success(accounts)
            assertIs<WithdrawalTransportError.UnusableAccounts>(transport.holdings(owner).exceptionOrNull(), why)
        }
    }

    @Test
    fun `a cached balance counts only under the server's lock, a blockchain one always`() = runTest {
        val row = account(Mint.usdf, 5_000_000L)
        val trusted = listOf(row.copy(balanceSource = AccountInfo.BalanceSource.Cache)) +
            AccountInfo.ManagementState.entries.map { row.copy(managementState = it) }
        for (account in trusted) {
            coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.success(listOf(account))
            val holdings = transport.holdings(owner).getOrThrow()
            assertEquals(5_000_000L, holdings.dollarsUsdMicros, "${account.balanceSource} ${account.managementState}")
        }
    }

    @Test
    fun `balances that didn't load are a failure, not nothing held`() = runTest {
        coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.failure(IllegalStateException("offline"))
        assertTrue(transport.holdings(owner).isFailure)

        coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.success(listOf(account(Mint.usdf, 1L)))
        coEvery { tokens.refresh() } returns false
        assertTrue(transport.holdings(owner).isFailure)
    }

    // endregion

    // region vaults: only what the server tracks, for this owner, at its own address

    private val dollarsVault = PublicKey(List(32) { 60 })
    private val moonyVault = PublicKey(List(32) { 61 })
    private val both = setOf(Mint.usdf, moony)

    private fun deriveVaults() {
        every { owner.withTimelockForToken(any()) } answers {
            val vault = if (firstArg<Token>().address == Mint.usdf) dollarsVault else moonyVault
            mockk { every { vaultPublicKey } returns vault }
        }
    }

    private fun tracked(mint: Mint, balance: Long) = account(mint, balance).copy(
        address = if (mint == Mint.usdf) dollarsVault else moonyVault,
        balanceSource = AccountInfo.BalanceSource.Cache,
    )

    @Test
    fun `tracked vaults answer with their balances, read last and anew each time`() = runTest {
        deriveVaults()
        val order = mutableListOf<String>()
        onMetadata = { order += "metadata" }
        var dollars = 5_000_000L
        coEvery { tokenController.fetchPrimaryAccounts(owner) } coAnswers {
            order += "accounts"
            Result.success(listOf(tracked(Mint.usdf, dollars), tracked(moony, 500L)))
        }

        assertEquals(mapOf(Mint.usdf to 5_000_000L, moony to 500L), transport.vaults(owner, both).getOrThrow())
        dollars = 9_000_000L
        assertEquals(9_000_000L, transport.vaults(owner, both).getOrThrow()[Mint.usdf])

        assertEquals(listOf("metadata", "accounts", "metadata", "accounts"), order)
    }

    @Test
    fun `a vault that is missing, duplicated, unlocked, untracked or someone else's proves nothing`() = runTest {
        deriveVaults()
        val good = mapOf(Mint.usdf to tracked(Mint.usdf, 5_000_000L), moony to tracked(moony, 500L))
        val nowhere = PublicKey(List(32) { 62 })
        val changes: Map<String, (AccountInfo) -> List<AccountInfo>> = mapOf<String, (AccountInfo) -> List<AccountInfo>>(
            "missing" to { emptyList() },
            "another account type" to { listOf(it.copy(accountType = AccountType.Swap)) },
            "listed twice" to { listOf(it, it) },
            "another owner" to { listOf(it.copy(owner = other.authorityPublicKey)) },
            "another authority" to { listOf(it.copy(authority = other.authorityPublicKey)) },
            "no owner" to { listOf(it.copy(owner = null)) },
            "no authority" to { listOf(it.copy(authority = null)) },
            "another address" to { listOf(it.copy(address = nowhere)) },
            "negative" to { listOf(it.copy(balance = -1L)) },
        ) + AccountInfo.BalanceSource.entries.filter { it != AccountInfo.BalanceSource.Cache }.associate { source ->
            "balance from $source" to { row: AccountInfo -> listOf(row.copy(balanceSource = source)) }
        } + AccountInfo.ManagementState.entries.filter { it != AccountInfo.ManagementState.Locked }.associate { state ->
            "$state" to { row: AccountInfo -> listOf(row.copy(managementState = state)) }
        }
        for (mint in both) {
            for ((why, change) in changes) {
                val rows = good.flatMap { (listed, row) -> if (listed == mint) change(row) else listOf(row) }
                coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.success(rows)
                val where = "$why, ${if (mint == moony) "moony" else "Dollars"}"
                assertIs<WithdrawalTransportError.UnusableAccounts>(
                    transport.vaults(owner, both).exceptionOrNull(),
                    where,
                )
            }
        }
        coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.failure(IllegalStateException("offline"))
        assertTrue(transport.vaults(owner, both).isFailure)
    }

    /** Signs [owner]'s account out and in again. Its new cluster has the same account and is another instance. */
    private fun signBackIn() {
        signedIn = mockk(relaxed = true) { every { authorityPublicKey } returns accountKey }
        assertEquals(owner.withdrawalAccount, transport.activeAccount())
        assertFalse(transport.isSignedIn(owner))
    }

    @Test
    fun `the wallet isn't reloaded once the session ended`() = runTest {
        coEvery { tokens.refresh() } returns true
        signBackIn()

        assertIs<WithdrawalTransportError.AccountChanged>(transport.holdings(owner).exceptionOrNull())
        coVerify(exactly = 0) { tokens.refresh() }
        coVerify(exactly = 0) { tokenController.fetchPrimaryAccounts(any()) }
    }

    @Test
    fun `balances aren't read once the session ended during the wallet reload`() = runTest {
        coEvery { tokens.refresh() } coAnswers {
            signBackIn()
            true
        }

        assertIs<WithdrawalTransportError.AccountChanged>(transport.holdings(owner).exceptionOrNull())
        coVerify(exactly = 0) { tokenController.fetchPrimaryAccounts(any()) }
    }

    @Test
    fun `vaults aren't read once the session ended, unless only to look something up`() = runTest {
        deriveVaults()
        coEvery { tokenController.fetchPrimaryAccounts(owner) } returns
            Result.success(listOf(tracked(Mint.usdf, 5_000_000L), tracked(moony, 500L)))
        onMetadata = { signBackIn() }

        assertIs<WithdrawalTransportError.AccountChanged>(transport.vaults(owner, both).exceptionOrNull())
        coVerify(exactly = 0) { tokenController.fetchPrimaryAccounts(any()) }
        assertEquals(
            mapOf(Mint.usdf to 5_000_000L, moony to 500L),
            transport.vaults(owner, both, readOnly = true).getOrThrow(),
        )
    }

    @Test
    fun `only a reserve swap reads back as one`() {
        val funding = SwapFundingSource.SubmitIntent(fundingId)
        val amount = Fiat(SOLD, CurrencyCode.USD)
        val sale = VerifiedSwapMetadata.Reserve(swapId, moony, Mint.usdf, amount, null, funding)
        val stable = VerifiedSwapMetadata.StableCoin(
            swapId, moony, Mint.usdf, amount, null, funding, destinationOwner,
        )

        assertTrue(SwapMetadata(sale, SwapState.FINALIZED, emptyList()).view().reserve)
        assertFalse(SwapMetadata(stable, SwapState.FINALIZED, emptyList()).view().reserve)
    }

    @Test
    fun `the pending list is read for the signed-in account and shows who each Dollars withdrawal pays`() = runTest {
        val funding = SwapFundingSource.SubmitIntent(fundingId)
        val amount = Fiat(SOLD, CurrencyCode.USD)
        val withdrawal = VerifiedSwapMetadata.StableCoin(
            swapId, Mint.usdf, Mint.usdc, amount, null, funding, destinationOwner,
        )
        val otherId = SwapId(PublicKey(List(32) { 41 }).bytes)
        val sale = VerifiedSwapMetadata.Reserve(otherId, moony, Mint.usdf, amount, null, funding)
        val deposit = VerifiedSwapMetadata.StableCoin(
            SwapId(PublicKey(List(32) { 42 }).bytes), Mint.usdc, Mint.usdf, amount, null, funding, destinationOwner,
        )
        coEvery { swapRepository.getEveryPendingSwap(any()) } returns Result.success(
            listOf(withdrawal, sale, deposit).map { SwapMetadata(it, SwapState.FUNDED, emptyList()) },
        )

        val listed = transport.pendingSwaps(owner).getOrThrow()

        coVerify(exactly = 1) { swapRepository.getEveryPendingSwap(owner.authority.keyPair) }
        assertEquals(listOf(swapId, otherId, deposit.id), listed.map { it.id })
        assertEquals(listOf<PublicKey?>(destinationOwner, null, null), listed.map { it.withdrawalTo })
    }

    // endregion

    // region 3: a missing fee is not a zero one

    @Test
    fun `the flat fee is what the server says now, and missing is not zero`() = runTest {
        assertEquals(500_000L, transport.feeUsdMicros())

        fee = Result.success(0L)
        assertEquals(0L, transport.feeUsdMicros())

        fee = Result.success(null)
        assertNull(transport.feeUsdMicros())

        fee = Result.failure(IllegalStateException("offline"))
        assertNull(transport.feeUsdMicros())
        coVerify(exactly = 4) { accounts.getUserFlags() }
    }

    @Test
    fun `a flat fee answered to another account is no fee`() = runTest {
        onFee = { signedIn = other }

        assertNull(transport.feeUsdMicros())
    }

    @Test
    fun `a sell is priced at the pool fee the server gives now, and not at all without one`() = runTest {
        saveRate(CurrencyCode.USD, 1.0)
        saveReserve()
        assertEquals(0, transport.priceSell(moony, SOLD, Rate.oneToOne).getOrThrow().market.feeBps)

        metadata = Result.success(listOf(launchpadToken(moony, feeBps = 100)))
        assertEquals(100, transport.priceSell(moony, SOLD, Rate.oneToOne).getOrThrow().market.feeBps)

        for (missing in listOf(emptyList(), listOf(launchpadToken(moony).copy(launchpadMetadata = null)))) {
            metadata = Result.success(missing)
            assertIs<WithdrawalTransportError.UnknownCurrency>(
                transport.priceSell(moony, SOLD, Rate.oneToOne).exceptionOrNull(),
            )
        }
        metadata = Result.failure(IllegalStateException("offline"))
        assertIs<IllegalStateException>(transport.priceSell(moony, SOLD, Rate.oneToOne).exceptionOrNull())
    }

    // endregion

    // region 5: the account and the run are checked where the money moves

    @Test
    fun `an account that changed dispatches no sell, send or funding`() = runTest {
        val paying = paying()
        for (now in listOf(other, null)) {
            signedIn = now
            for ((what, dispatch) in paying) {
                assertIs<WithdrawalTransportError.AccountChanged>(dispatch().exceptionOrNull(), what)
            }
        }
        verifyNothingMoved()
    }

    @Test
    fun `a cancelled run dispatches no sell, send or funding`() = runTest {
        for ((what, dispatch) in paying()) {
            val run = async(start = CoroutineStart.UNDISPATCHED) {
                cancel()
                dispatch()
            }
            run.join()
            assertTrue(run.isCancelled, what)
        }
        verifyNothingMoved()
    }

    @Test
    fun `the signed-in owner's sell, send and funding are dispatched once each`() = runTest {
        acceptEverything()

        for ((what, dispatch) in paying()) assertTrue(dispatch().isSuccess, what)

        coVerify(exactly = 1) { transactions.sell(owner, any(), any(), swapId, any(), any()) }
        coVerify(exactly = 1) { transactions.withdrawUsdf(any(), owner, destination, destinationOwner, any(), swapId, any(), any()) }
        coVerify(exactly = 1) { transactions.fundSwap(owner, match { it.address == moony }, any(), fundingId, any()) }
        coVerify(exactly = 1) { transactions.fundSwap(owner, Token.usdf, any(), fundingId, any()) }
    }

    /** Answers what the network was told when it asked, holding the swap, whether to sign its funding. */
    private suspend fun signs(mayFund: suspend () -> Boolean): Map<String, Boolean> {
        val asked = mutableListOf<Boolean>()
        coEvery { transactions.sell(any(), any(), any(), any(), any(), captureLambda()) } coAnswers {
            asked += lambda<() -> Boolean>().captured()
            Result.success(swapId)
        }
        coEvery { transactions.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), captureLambda()) } coAnswers {
            asked += lambda<() -> Boolean>().captured()
            Result.success(swapId)
        }
        coEvery { transactions.fundSwap(any(), any(), any(), any(), captureLambda()) } coAnswers {
            asked += lambda<() -> Boolean>().captured()
            Result.success(Unit)
        }
        return paying(mayFund = mayFund).mapValues { (what, dispatch) ->
            asked.clear()
            signedIn = owner
            assertTrue(dispatch().isSuccess, what)
            asked.single()
        }
    }

    @Test
    fun `every funding is signed only if the record allows it`() = runTest {
        for (allowed in listOf(true, false)) {
            assertEquals(setOf(allowed), signs { allowed }.values.toSet())
        }
        assertEquals(setOf(false), signs { throw IOException("disk full") }.values.toSet())
    }

    @Test
    fun `the record isn't asked for a session that is over, and its answer doesn't outlive one`() = runTest {
        var asked = 0
        assertEquals(setOf(false), signs { asked++; signedIn = other; true }.values.toSet())
        assertEquals(4, asked)

        coEvery { transactions.fundSwap(any(), any(), any(), any(), captureLambda()) } coAnswers {
            signedIn = other
            assertFalse(lambda<() -> Boolean>().captured())
            Result.success(Unit)
        }
        signedIn = owner
        val funding = transport.fund(owner, send(Rate.oneToOne), fundingId, { asked++; true }) { true }
        assertTrue(funding.isSuccess)
        assertEquals(4, asked)
    }

    @Test
    fun `an answer that never comes signs nothing`() = runTest {
        var asked = 0
        val answers = mutableListOf<Boolean>()
        coEvery { transactions.fundSwap(any(), any(), any(), any(), captureLambda()) } coAnswers {
            answers += lambda<() -> Boolean>().captured()
            Result.success(Unit)
        }
        paying()
        val funding = transport.fund(owner, send(Rate.oneToOne), fundingId, { asked++; awaitCancellation() }) { true }
        assertTrue(funding.isSuccess)
        assertEquals(1, asked)
        assertEquals(listOf(false), answers)
    }

    /** Approved while [owner] was signed in and the proofs were new, so only the dispatch is left to refuse them. */
    private suspend fun paying(
        rate: Rate = Rate.oneToOne,
        mayFund: suspend () -> Boolean = { true },
    ): Map<String, suspend () -> Result<Unit>> {
        val sell = approvedSell(rate)
        val send = send(rate)
        return mapOf(
            "sell" to { transport.sell(owner, sell, swapId, fundingId, mayFund) { true } },
            "send" to { transport.withdraw(owner, send, destination, destinationOwner, swapId, fundingId, mayFund) },
            "funding a sell" to { transport.fund(owner, sell, fundingId, mayFund) { true } },
            "funding a send" to { transport.fund(owner, send, fundingId, mayFund) { error("asked to keep a send") } },
        )
    }

    private suspend fun approvedSell(rate: Rate = Rate.oneToOne): ApprovedSell {
        saveRate(rate.currency, rate.fx)
        saveReserve()
        val priced = transport.priceSell(moony, SOLD, rate).getOrThrow()
        val sell = AuthorizedSell(moony, SOLD, priced.netUsdMicros, priced.market.feeBps, priced.soldUsdMicros)
        return ApprovedSell.next(listOf(sell), rate = rate, feeUsdMicros = 500_000L)!!
    }

    /** $5.00 of Dollars, $0.50 of it the fee, entered in [rate]'s currency. */
    private fun send(rate: Rate): ApprovedSend {
        val amount = WithdrawalPricing.displayMicros(5_000_000L, Rational.fromRate(rate.fx)!!)
        return ApprovedSend(5_000_000L, amount, 500_000L, rate)
    }

    private fun acceptEverything() {
        coEvery { transactions.sell(any(), any(), any(), any(), any(), any()) } returns Result.success(swapId)
        coEvery { transactions.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any()) } returns Result.success(swapId)
        coEvery { transactions.fundSwap(any(), any(), any(), any(), any()) } returns Result.success(Unit)
    }

    /** The reason a dispatch was stopped before it reached the server. */
    private suspend fun stopped(what: String, dispatch: suspend () -> Result<Unit>): Throwable =
        assertIs<WithdrawalTransportError.NotDispatched>(dispatch().exceptionOrNull(), what).cause

    private fun verifyNothingMoved() {
        coVerify(exactly = 0) { transactions.sell(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { transactions.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { transactions.fundSwap(any(), any(), any(), any(), any()) }
    }

    // endregion

    // region the last check before the money moves

    @Test
    fun `an account that changes during the last check dispatches nothing`() = runTest {
        for ((what, dispatch) in paying()) {
            signedIn = owner
            onFee = { now += 14.minutes }
            // The proof is the last read, and the switch lands while it is fetched.
            onFetch = {
                saveRate(CurrencyCode.USD, 1.0)
                saveReserve()
                signedIn = other
            }
            assertIs<WithdrawalTransportError.AccountChanged>(dispatch().exceptionOrNull(), what)
        }
        verifyNothingMoved()
    }

    @Test
    fun `a proof that expires during the last check is replaced or nothing is sent`() = runTest {
        val rate = Rate(1.40, CurrencyCode.CAD)
        for (at in listOf(600_000L, 600_001L)) {
            for ((what, dispatch) in paying(rate)) {
                val approved = now
                onFee = { now = approved + at.milliseconds }
                acceptEverything()
                if (at == 600_000L) {
                    assertTrue(dispatch().isSuccess, "$what at $at")
                } else {
                    assertIs<ComputeVerifiedFiatError.StaleRate>(stopped("$what at $at", dispatch))
                }
                now = approved
            }
            // Two starts and two fundings, all from the first round.
            coVerify(exactly = 1) { transactions.sell(any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 1) { transactions.withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any()) }
            coVerify(exactly = 2) { transactions.fundSwap(any(), any(), any(), any(), any()) }
        }
    }

    @Test
    fun `a rate that moves during the last check sends nothing at the old one`() = runTest {
        for ((what, dispatch) in paying(Rate(1.40, CurrencyCode.CAD))) {
            saveRate(CurrencyCode.CAD, 1.40)
            onFee = { saveRate(CurrencyCode.CAD, 1.45) }
            assertIs<ComputeVerifiedFiatError.StaleRate>(stopped(what, dispatch))
        }
        verifyNothingMoved()
    }

    @Test
    fun `a flat fee that changes or goes missing before dispatch sends nothing`() = runTest {
        for ((what, dispatch) in paying()) {
            fee = Result.success(600_000L)
            assertIs<WithdrawalError.FeeChanged>(stopped(what, dispatch))
            fee = Result.success(null)
            assertIs<WithdrawalError.FeeUnavailable>(stopped(what, dispatch))
            fee = Result.failure(IllegalStateException("offline"))
            assertIs<WithdrawalError.FeeUnavailable>(stopped(what, dispatch))
        }
        verifyNothingMoved()
    }

    @Test
    fun `a pool fee that changes or goes missing before dispatch sells and funds nothing`() = runTest {
        for ((what, dispatch) in paying().filterKeys { it.endsWith("sell") }) {
            metadata = Result.success(listOf(launchpadToken(moony, feeBps = 100)))
            val changed = assertIs<WithdrawalError.SellChanged>(stopped(what, dispatch))
            assertEquals(0 to 100, changed.reviewedFeeBps to changed.currentFeeBps)
            metadata = Result.success(emptyList())
            assertIs<WithdrawalTransportError.UnknownCurrency>(stopped(what, dispatch))
            metadata = Result.failure(IllegalStateException("offline"))
            assertIs<IllegalStateException>(stopped(what, dispatch))
        }
        verifyNothingMoved()
    }

    @Test
    fun `a sell with no recorded pool fee is never dispatched or funded`() = runTest {
        val sell = approvedSell().let { it.copy(sell = it.sell.copy(sellFeeBps = null)) }

        assertIs<WithdrawalError.SellChanged>(stopped("sell") { transport.sell(owner, sell, swapId, fundingId, { true }) { true } })
        assertIs<WithdrawalError.SellChanged>(stopped("funding") { transport.fund(owner, sell, fundingId, { true }) { true } })

        verifyNothingMoved()
    }

    @Test
    fun `a reserve that falls during the last check signs its own proof, for the same quantity`() = runTest {
        val sell = approvedSell()
        val fallen = SUPPLY / 10 * 9
        val signed = slot<VerifiedFiat>()
        coEvery { transactions.sell(any(), capture(signed), any(), any(), any(), any()) } returns Result.success(swapId)
        onMetadata = { saveReserve(fallen) }

        transport.sell(owner, sell, swapId, fundingId, { true }) { true }.getOrThrow()

        // Whether the move is worth a swipe is for WithdrawalApproval; the transport signs what it proved.
        assertEquals(fallen, signed.captured.verifiedState?.reserveSupplyFromBonding)
        assertEquals(SOLD, signed.captured.localFiat.underlyingTokenAmount.quarks)
        assertEquals(SellMarket(fallen, 10, 0).soldUsdMicros(SOLD)!!, signed.captured.localFiat.nativeAmount.quarks)
    }

    @Test
    fun `a reserve that rises during the last check signs its own proof, for the same quantity`() = runTest {
        val sell = approvedSell()
        // The most the reserve can rise by, in hundredths of a token, with the sale still shown at the same cents.
        fun cents(supply: Long) = (SellMarket(supply, 10, 0).soldUsdMicros(SOLD)!! + 5_000) / 10_000
        val risen = generateSequence(SUPPLY) { it + TOKEN / 100 }.takeWhile { cents(it) == cents(SUPPLY) }.last()
        assertTrue(risen > SUPPLY)
        val signed = slot<VerifiedFiat>()
        coEvery { transactions.sell(any(), capture(signed), any(), any(), any(), any()) } returns Result.success(swapId)
        onMetadata = {
            now += 1.minutes
            saveReserve(risen)
        }

        transport.sell(owner, sell, swapId, fundingId, { true }) { true }.getOrThrow()

        assertEquals(risen, signed.captured.verifiedState?.reserveSupplyFromBonding)
        assertEquals(SOLD, signed.captured.localFiat.underlyingTokenAmount.quarks)
        val worth = SellMarket(risen, 10, 0).soldUsdMicros(SOLD)!!
        assertTrue(worth > sell.sell.soldUsdMicros!!)
        assertEquals(worth, signed.captured.localFiat.nativeAmount.quarks)
    }

    /** A sale reviewed at CA$5.21 and 1% on a supply of 500000000000000, in CAD at 1.2. */
    private suspend fun approvedAtFiveTwentyOne(): ApprovedSell {
        metadata = Result.success(listOf(launchpadToken(moony, feeBps = 100)))
        saveRate(CAD_1_20.currency, CAD_1_20.fx)
        saveReserve(500_000_000_000_000L)
        val priced = transport.priceSell(moony, REVIEWED_QUARKS, CAD_1_20).getOrThrow()
        assertEquals(4_345_832L to 4_302_373L, priced.soldUsdMicros to priced.netUsdMicros)
        return ApprovedSell.next(
            sells = listOf(AuthorizedSell(moony, REVIEWED_QUARKS, priced.netUsdMicros, 100, priced.soldUsdMicros)),
            rate = CAD_1_20,
            feeUsdMicros = 500_000L,
        )!!
    }

    /**
     * [approvedAtFiveTwentyOne] as it goes out on [supply]: a new sell, and the funding of a CREATED one. Each
     * is checked for the ids, quantity and proofs it was given, and its amount is returned.
     */
    private suspend fun signedAt(supply: Long, sell: ApprovedSell): Map<String, VerifiedFiat> {
        saveReserve(supply)
        val sold = slot<VerifiedFiat>()
        val funded = slot<VerifiedFiat>()
        coEvery { transactions.sell(any(), capture(sold), any(), any(), any(), any()) } returns Result.success(swapId)
        coEvery { transactions.fundSwap(any(), any(), capture(funded), any(), any()) } returns Result.success(Unit)

        transport.sell(owner, sell, swapId, fundingId, { true }) { true }.getOrThrow()
        transport.fund(owner, sell, fundingId, { true }) { true }.getOrThrow()

        coVerify(exactly = 1) {
            transactions.sell(
                owner, sold.captured, match { it.address == moony }, swapId, SwapFundingSource.SubmitIntent(fundingId),
                any(),
            )
        }
        coVerify(exactly = 1) {
            transactions.fundSwap(owner, match { it.address == moony }, funded.captured, fundingId, any())
        }
        return mapOf("sell" to sold.captured, "funding" to funded.captured).onEach { (what, signed) ->
            assertEquals(REVIEWED_QUARKS, signed.localFiat.underlyingTokenAmount.quarks, what)
            assertEquals(supply, signed.verifiedState?.reserveSupplyFromBonding, what)
            assertEquals(1.2, signed.verifiedState?.exchangeRate, what)
            assertEquals(CurrencyCode.CAD, signed.localFiat.nativeAmount.currencyCode, what)
        }
    }

    @Test
    fun `a refreshed worth that reads 5_21 either way goes out, for a new sell and a CREATED one`() = runTest {
        val sell = approvedAtFiveTwentyOne()
        saveReserve(MATCHING_SUPPLY)
        val sold = transport.priceSell(moony, REVIEWED_QUARKS, CAD_1_20).getOrThrow().soldUsdMicros
        assertEquals(4_345_832L, sold)
        assertEquals(521L, WithdrawalPricing.minorUnits(sold, Rational.fromRate(CAD_1_20.fx)!!, 2))

        val signed = signedAt(MATCHING_SUPPLY, sell)

        assertEquals(signed.getValue("sell").localFiat, signed.getValue("funding").localFiat)
        assertEquals(521L, WithdrawalPricing.minorUnits(signed.getValue("sell").localFiat.nativeAmount.quarks, 2))
    }

    /**
     * The sale is checked at CA$5.2149996, which reads CA$5.21. A [Fiat] counts whole millionths, so it would be
     * signed as 5.215, which reads CA$5.22.
     */
    @Test
    fun `a worth of 5_2149996 would be signed as 5_22, so neither a new sell nor a CREATED one goes out`() = runTest {
        val rate = Rational.fromRate(CAD_1_20.fx)!!
        acceptEverything()
        // Gross 4345833 and 4345833.4 USDF quarks, so both are checked at 4345833.
        for ((supply, net) in mapOf(500_002_182_684_788L to 4_302_374L, 500_003_055_759_122L to 4_302_375L)) {
            val sell = approvedAtFiveTwentyOne()
            saveReserve(supply)
            val priced = transport.priceSell(moony, REVIEWED_QUARKS, CAD_1_20).getOrThrow()
            assertEquals(4_345_833L to net, priced.soldUsdMicros to priced.netUsdMicros)
            assertEquals(521L, WithdrawalPricing.minorUnits(priced.soldUsdMicros, rate, 2))
            assertEquals(5_215_000L, priced.amount.localFiat.nativeAmount.quarks)

            for ((what, dispatch) in sent(sell)) {
                val misstated = assertIs<WithdrawalError.SellMisstated>(stopped("$what at $supply", dispatch))
                assertEquals(521L to 522L, misstated.checkedUnits to misstated.signedUnits, what)
            }
        }
        verifyNothingMoved()
    }

    @Test
    fun `a sale signed as another figure is stopped in currencies with no decimals and with three`() = runTest {
        // Each is worth under half a millionth less than a half unit, which the signed amount rounds up to.
        val rates = listOf(Rate(157.25, CurrencyCode.JPY), Rate(0.3125, CurrencyCode.KWD))
        acceptEverything()
        for (rate in rates) {
            val usdRate = Rational.fromRate(rate.fx)!!
            val digits = rate.currency.fractionDigits
            fun checked(sold: Long) = WithdrawalPricing.minorUnits(sold, usdRate, digits)
            fun signed(sold: Long) = WithdrawalPricing.minorUnits(WithdrawalPricing.displayMicros(sold, usdRate), digits)
            val crossing = (4_000_000L..9_000_000L).first { signed(it) != checked(it) }
            assertEquals(checked(crossing) + 1, signed(crossing), rate.currency.name)

            val market = SellMarket(SUPPLY, 10, 0)
            val quarks = quarksWorth(crossing, market)
            // Reviewed a little under it, at the same figure.
            val before = generateSequence(SUPPLY) { it - TOKEN / 100 }
                .first { SellMarket(it, 10, 0).soldUsdMicros(quarks)!! < crossing }
            saveRate(rate.currency, rate.fx)
            saveReserve(before)
            val reviewed = transport.priceSell(moony, quarks, rate).getOrThrow()
            assertEquals(checked(crossing), checked(reviewed.soldUsdMicros))
            assertEquals(checked(crossing), signed(reviewed.soldUsdMicros))
            val sell = ApprovedSell.next(
                listOf(AuthorizedSell(moony, quarks, reviewed.netUsdMicros, 0, reviewed.soldUsdMicros)),
                rate = rate,
                feeUsdMicros = 500_000L,
            )!!

            // As reviewed it goes out, so only the crossing stops it.
            for ((what, dispatch) in sent(sell)) assertTrue(dispatch().isSuccess, "$what in ${rate.currency}")
            saveReserve(SUPPLY)
            for ((what, dispatch) in sent(sell)) {
                assertIs<WithdrawalError.SellMisstated>(stopped("$what in ${rate.currency}", dispatch))
            }
        }
        coVerify(exactly = rates.size) { transactions.sell(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = rates.size) { transactions.fundSwap(any(), any(), any(), any(), any()) }
    }

    /** The fewest quarks worth [soldUsdMicros] on [market]. */
    private fun quarksWorth(soldUsdMicros: Long, market: SellMarket): Long {
        var low = 1L
        var high = market.supplyQuarks
        while (low < high) {
            val mid = low + (high - low) / 2
            if (market.soldUsdMicros(mid)!! >= soldUsdMicros) high = mid else low = mid + 1
        }
        check(market.soldUsdMicros(low) == soldUsdMicros)
        return low
    }

    @Test
    fun `the refreshed 5_21 sale goes out on proofs 600 seconds old and not at 601`() = runTest {
        acceptEverything()
        for (age in listOf(600, 601)) {
            val sell = approvedAtFiveTwentyOne()
            saveReserve(MATCHING_SUPPLY)
            val checked = now
            now += age.seconds
            for ((what, dispatch) in sent(sell)) {
                if (age == 600) {
                    assertTrue(dispatch().isSuccess, what)
                } else {
                    assertIs<ComputeVerifiedFiatError.StaleRate>(stopped(what, dispatch))
                }
            }
            now = checked + 60.minutes
        }
        coVerify(exactly = 1) { transactions.sell(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { transactions.fundSwap(any(), any(), any(), any(), any()) }
    }

    private fun sent(sell: ApprovedSell): Map<String, suspend () -> Result<Unit>> = mapOf(
        "sell" to { transport.sell(owner, sell, swapId, fundingId, { true }) { true } },
        "funding a sell" to { transport.fund(owner, sell, fundingId, { true }) { true } },
    )

    @Test
    fun `a send signs the amount that was entered, over the same Dollars and proof`() = runTest {
        data class Case(val currency: CurrencyCode, val fx: Double, val gross: Long, val amount: Long, val fee: Long)
        val cases = listOf(
            Case(CurrencyCode.USD, 1.0, 2_010_000L, 2_010_000L, 500_000L),
            Case(CurrencyCode.CAD, 1.2, 258_333L, 310_000L, 300_000L),
            Case(CurrencyCode.CAD, 1.4, 7_142_857L, 10_000_000L, 350_000L),
            Case(CurrencyCode.CAD, 1.28, 789_063L, 1_010_000L, 320_000L),
        )
        for ((currency, fx, gross, amount, nativeFee) in cases) {
            clearMocks(transactions)
            val rate = Rate(fx, currency)
            saveRate(currency, fx)
            // $0.25 a time, and $0.50 for the USD row.
            val feeMicros = if (currency == CurrencyCode.USD) 500_000L else 250_000L
            fee = Result.success(feeMicros)
            val sent = slot<VerifiedFiat>()
            val sentFee = slot<LocalFiat>()
            val funded = slot<VerifiedFiat>()
            coEvery {
                transactions.withdrawUsdf(capture(sent), any(), any(), any(), capture(sentFee), any(), any(), any())
            } returns Result.success(swapId)
            coEvery { transactions.fundSwap(any(), any(), capture(funded), any(), any()) } returns Result.success(Unit)
            val send = ApprovedSend(gross, amount, feeMicros, rate)

            transport.withdraw(owner, send, destination, destinationOwner, swapId, fundingId) { true }.getOrThrow()
            transport.fund(owner, send, fundingId, { true }) { error("asked to keep a send") }.getOrThrow()

            for (signed in listOf(sent.captured, funded.captured)) {
                assertEquals(gross, signed.localFiat.underlyingTokenAmount.quarks)
                assertEquals(Fiat(amount, currency), signed.localFiat.nativeAmount)
                assertEquals(fx, signed.verifiedState?.exchangeRate)
            }
            assertEquals(feeMicros, sentFee.captured.underlyingTokenAmount.quarks)
            assertEquals(Fiat(nativeFee, currency), sentFee.captured.nativeAmount)
        }
    }

    /** Rounding it to a cent first, or cutting it off, would sign another amount for at least one of these. */
    @Test
    fun `the flat fee of a send is rounded once, half up`() = runTest {
        val rate = Rate(1.01, CurrencyCode.CAD)
        saveRate(rate.currency, rate.fx)
        val usdRate = Rational.fromRate(rate.fx)!!
        // Exact, then .49, .5 and .51 of a millionth over.
        val fees = mapOf(
            500_000L to 505_000L,
            500_049L to 505_049L,
            500_050L to 505_051L,
            500_051L to 505_052L,
        )
        for ((feeMicros, native) in fees) {
            assertEquals(native, WithdrawalPricing.displayMicros(feeMicros, usdRate))
            val priced = transport.priceWithdrawal(ApprovedSend(5_000_000L, 5_050_000L, feeMicros, rate)).getOrThrow()
            assertEquals(Fiat(native, CurrencyCode.CAD), priced.fee.nativeAmount)
            assertEquals(feeMicros, priced.fee.underlyingTokenAmount.quarks)
        }
    }

    @Test
    fun `a price that can't be kept is not sent`() = runTest {
        val sell = approvedSell()
        acceptEverything()

        for (error in listOf(
            transport.sell(owner, sell, swapId, fundingId, { true }) { false }.exceptionOrNull(),
            transport.fund(owner, sell, fundingId, { true }) { false }.exceptionOrNull(),
        )) {
            assertIs<WithdrawalTransportError.NotKept>(error)
        }

        verifyNothingMoved()
    }

    @Test
    fun `keeping the price can't outlast its proofs or the account`() = runTest {
        val rate = Rate(1.40, CurrencyCode.CAD)
        val asks = mapOf<String, suspend (ApprovedSell, suspend (PricedSell) -> Boolean) -> Result<Unit>>(
            "sell" to { sell, keep -> transport.sell(owner, sell, swapId, fundingId, { true }, keep) },
            "funding" to { sell, keep -> transport.fund(owner, sell, fundingId, { true }, keep) },
        )
        acceptEverything()
        for ((what, ask) in asks) {
            val sell = approvedSell(rate)
            val approved = now
            var kept: PricedSell? = null
            assertTrue(ask(sell) { kept = it; now = approved + 600.seconds; true }.isSuccess, what)
            assertEquals(sell.sell.soldUsdMicros, kept?.soldUsdMicros, what)

            now = approved
            val late = ask(sell) { now = approved + 601.seconds; true }.exceptionOrNull()
            assertIs<ComputeVerifiedFiatError.StaleRate>(assertIs<WithdrawalTransportError.NotDispatched>(late, what).cause)

            now = approved
            val switched = ask(sell) { signedIn = other; true }.exceptionOrNull()
            assertIs<WithdrawalTransportError.AccountChanged>(switched, what)
            signedIn = owner
        }
        coVerify(exactly = 1) { transactions.sell(any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { transactions.fundSwap(any(), any(), any(), any(), any()) }
    }

    /** The server takes each proof for ten minutes, three fewer than the cache keeps them. */
    @Test
    fun `neither proof is signed past ten minutes, however fresh the other is`() = runTest {
        val rate = Rate(1.40, CurrencyCode.CAD)
        for (old in listOf("rate", "reserve")) {
            for ((what, dispatch) in paying(rate).filterKeys { it.endsWith("sell") }) {
                val approved = now
                saveRate(CurrencyCode.CAD, 1.40)
                saveReserve()
                onFee = {
                    now = approved + 10.minutes + 1.milliseconds
                    if (old == "rate") saveReserve() else saveRate(CurrencyCode.CAD, 1.40)
                }
                assertIs<ComputeVerifiedFiatError.StaleRate>(stopped("$what with an old $old", dispatch))
                now = approved
            }
        }
        verifyNothingMoved()
    }

    // endregion

    // region 6: the amount and its proof are at one rate

    @Test
    fun `an expired 1_40 is neither read nor signed, and a fresh 1_45 proof never carries a 1_40 amount`() = runTest {
        val reviewed = Rate(1.40, CurrencyCode.CAD)
        saveRate(CurrencyCode.CAD, 1.40)
        saveReserve()
        assertEquals(reviewed, transport.rate(CurrencyCode.CAD))
        assertTrue(transport.priceWithdrawal(send(reviewed)).isSuccess)
        assertTrue(transport.priceSell(moony, SOLD, reviewed).isSuccess)

        now += 14.minutes
        // What the review used to read: the cache still shows a rate its proof can't back.
        assertEquals(reviewed, proofs.rateFor(CurrencyCode.CAD))
        onFetch = {
            saveRate(CurrencyCode.CAD, 1.45)
            saveReserve()
        }

        assertIs<ComputeVerifiedFiatError.StaleRate>(
            transport.priceWithdrawal(send(reviewed)).exceptionOrNull(),
        )
        assertIs<ComputeVerifiedFiatError.StaleRate>(transport.priceSell(moony, SOLD, reviewed).exceptionOrNull())
        val current = assertNotNull(transport.rate(CurrencyCode.CAD))
        assertEquals(Rate(1.45, CurrencyCode.CAD), current)
        val sent = transport.priceWithdrawal(send(current)).getOrThrow().amount
        assertEquals(7_250_000L, sent.localFiat.nativeAmount.quarks)
        assertEquals(1.45, sent.verifiedState?.exchangeRate)
    }

    @Test
    fun `an expired proof nothing replaces has no rate and signs nothing`() = runTest {
        val reviewed = Rate(1.40, CurrencyCode.CAD)
        saveRate(CurrencyCode.CAD, 1.40)
        saveReserve()
        now += 14.minutes

        assertNull(transport.rate(CurrencyCode.CAD))
        assertIs<ComputeVerifiedFiatError.StaleRate>(
            transport.priceWithdrawal(send(reviewed)).exceptionOrNull(),
        )
        assertIs<ComputeVerifiedFiatError.StaleRate>(transport.priceSell(moony, SOLD, reviewed).exceptionOrNull())
    }

    @Test
    fun `a currency with no proof has no rate, and par stands only on a USD proof`() = runTest {
        saveRate(CurrencyCode.CAD, 1.40)

        assertNull(transport.rate(CurrencyCode.EUR))
        assertNull(transport.rate(CurrencyCode.USD))
        assertIs<ComputeVerifiedFiatError.StaleRate>(
            transport.priceWithdrawal(send(Rate.oneToOne)).exceptionOrNull(),
        )

        saveRate(CurrencyCode.USD, 1.0)
        assertEquals(Rate.oneToOne, transport.rate(CurrencyCode.USD))
        assertTrue(transport.priceWithdrawal(send(Rate.oneToOne)).isSuccess)
    }

    @Test
    fun `a sell with no signed reserve is not priced at the cached supply`() = runTest {
        saveRate(CurrencyCode.USD, 1.0)

        assertIs<ComputeVerifiedFiatError.StaleRate>(transport.priceSell(moony, SOLD, Rate.oneToOne).exceptionOrNull())
    }

    // endregion

    private fun account(mint: Mint, balance: Long) = AccountInfo(
        address = PublicKey(List(32) { 50 }),
        owner = accountKey,
        authority = accountKey,
        accountType = AccountType.Primary,
        index = 0,
        balanceSource = AccountInfo.BalanceSource.Blockchain,
        balance = balance,
        managementState = AccountInfo.ManagementState.Locked,
        blockchainState = AccountInfo.BlockchainState.Exists,
        claimState = AccountInfo.ClaimState.Unknown,
        originalExchangeData = mockk(),
        mint = mint,
        createdAt = null,
        isGiftCardIssuer = false,
        usdCostBasis = 0.0,
    )

    private companion object {
        /** 500 tokens. */
        const val SOLD = 5_000_000_000_000L
        const val TOKEN = 10_000_000_000L

        val CAD_1_20 = Rate(1.2, CurrencyCode.CAD)
        const val REVIEWED_QUARKS = 4_160_295_888_778L

        /** Enough over 500000000000000 to change the reserve proof, and [REVIEWED_QUARKS] still sells for 4345832. */
        const val MATCHING_SUPPLY = 500_001_000_000_000L
    }
}

// Both are internal to :services:opencode; what is tested here is that the transport holds up over them.
internal fun proofCache(clock: Clock): VerifiedProtoManager =
    VerifiedProtoManager::class.java.getDeclaredConstructor(Clock::class.java).newInstance(clock)

/** It resolves on Dispatchers.IO, or in [resolving] when a test needs that on its own clock. */
internal fun calculator(
    proofs: VerifiedProtoManager,
    currencies: CurrencyController,
    resolving: CoroutineScope? = null,
): VerifiedFiatCalculator {
    val real = Class.forName("com.getcode.opencode.internal.exchange.RealVerifiedFiatCalculator")
    val calculator = real.getDeclaredConstructor(VerifiedProtoManager::class.java, CurrencyController::class.java)
        .newInstance(proofs, currencies)
    if (resolving != null) {
        real.getDeclaredField("resolveScope").apply { isAccessible = true }.set(calculator, resolving)
    }
    return calculator as VerifiedFiatCalculator
}
