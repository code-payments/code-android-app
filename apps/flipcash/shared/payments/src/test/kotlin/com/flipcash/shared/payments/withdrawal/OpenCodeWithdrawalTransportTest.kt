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
import com.getcode.opencode.exchange.VerifiedFiatCalculator
import com.getcode.opencode.internal.manager.VerifiedProtoManager
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.opencode.model.accounts.AccountType
import com.getcode.opencode.model.core.errors.ComputeVerifiedFiatError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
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
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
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
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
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

    // region balances come from the owner's own response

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

    /** The server takes each proof for ten minutes, three fewer than the cache keeps them. */
    @Test
    fun `neither proof is signed past ten minutes, however fresh the other is`() = runTest {
        acceptEverything()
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
