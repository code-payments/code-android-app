package com.flipcash.shared.payments.withdrawal

import com.codeinc.opencode.gen.common.v1.solanaAccountId
import com.codeinc.opencode.gen.currency.v1.coreMintFiatExchangeRate
import com.codeinc.opencode.gen.currency.v1.launchpadCurrencyReserveState
import com.codeinc.opencode.gen.currency.v1.verifiedCoreMintFiatExchangeRate
import com.codeinc.opencode.gen.currency.v1.verifiedLaunchpadCurrencyReserveState
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.currency.math.CurveTestInitializer
import com.flipcash.services.user.UserManager
import com.getcode.opencode.controllers.CurrencyController
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiat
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
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.repositories.SwapRepository
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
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
        every { cachedToken(moony) } returns launchpadToken(moony)
    }
    private val tokenController = mockk<TokenController>()
    private val withdrawalFee = MutableStateFlow<Fiat?>(null)
    private val transport = OpenCodeWithdrawalTransport(
        transactions = transactions,
        swaps = mockk<SwapRepository>(),
        tokenCoordinator = tokens,
        verifiedFiatCalculator = calculator(proofs, currencies),
        tokenController = tokenController,
        userFlags = mockk<UserFlagsCoordinator> { every { withdrawalFee } returns this@OpenCodeWithdrawalTransportTest.withdrawalFee },
        userManager = mockk<UserManager> { every { accountCluster } answers { signedIn } },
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
        )
        for ((why, accounts) in untrusted) {
            coEvery { tokenController.fetchPrimaryAccounts(owner) } returns Result.success(accounts)
            assertIs<WithdrawalTransportError.UnusableAccounts>(transport.holdings(owner).exceptionOrNull(), why)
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

    // region 3: a missing fee is not a zero one

    @Test
    fun `a fee that hasn't loaded is null and an explicit zero is zero`() {
        assertNull(transport.feeUsdMicros())

        withdrawalFee.value = Fiat(0L, CurrencyCode.USD)
        assertEquals(0L, transport.feeUsdMicros())

        withdrawalFee.value = Fiat(500_000L, CurrencyCode.USD)
        assertEquals(500_000L, transport.feeUsdMicros())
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
        coEvery { transactions.sell(any(), any(), any(), any(), any()) } returns Result.success(swapId)
        coEvery { transactions.withdrawUsdf(any(), any(), any(), any(), any(), any(), any()) } returns Result.success(swapId)
        coEvery { transactions.fundSwap(any(), any(), any(), any()) } returns Result.success(Unit)

        for ((what, dispatch) in paying()) assertTrue(dispatch().isSuccess, what)

        coVerify(exactly = 1) { transactions.sell(owner, any(), any(), swapId, any()) }
        coVerify(exactly = 1) { transactions.withdrawUsdf(any(), owner, destination, destinationOwner, any(), swapId, any()) }
        coVerify(exactly = 1) { transactions.fundSwap(owner, any(), any(), fundingId) }
    }

    /** Priced while [owner] was signed in, so only the dispatch is left to refuse them. */
    private suspend fun paying(): Map<String, suspend () -> Result<Unit>> {
        saveRate(CurrencyCode.USD, 1.0)
        saveReserve()
        val sell = transport.priceSell(moony, SOLD, Rate.oneToOne).getOrThrow().amount
        val send = transport.priceWithdrawal(5_000_000L, 500_000L, Rate.oneToOne).getOrThrow()
        return mapOf(
            "sell" to { transport.sell(owner, moony, sell, swapId, fundingId) },
            "send" to { transport.withdraw(owner, send, destination, destinationOwner, swapId, fundingId) },
            "funding" to { transport.fund(owner, moony, sell, fundingId) },
        )
    }

    private fun verifyNothingMoved() {
        coVerify(exactly = 0) { transactions.sell(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { transactions.withdrawUsdf(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { transactions.fundSwap(any(), any(), any(), any()) }
    }

    // endregion

    // region 6: the amount and its proof are at one rate

    @Test
    fun `an expired 1_40 is neither read nor signed, and a fresh 1_45 proof never carries a 1_40 amount`() = runTest {
        val reviewed = Rate(1.40, CurrencyCode.CAD)
        saveRate(CurrencyCode.CAD, 1.40)
        saveReserve()
        assertEquals(reviewed, transport.rate(CurrencyCode.CAD))
        assertTrue(transport.priceWithdrawal(5_000_000L, 500_000L, reviewed).isSuccess)
        assertTrue(transport.priceSell(moony, SOLD, reviewed).isSuccess)

        now += 14.minutes
        // What the review used to read: the cache still shows a rate its proof can't back.
        assertEquals(reviewed, proofs.rateFor(CurrencyCode.CAD))
        onFetch = {
            saveRate(CurrencyCode.CAD, 1.45)
            saveReserve()
        }

        assertIs<ComputeVerifiedFiatError.StaleRate>(
            transport.priceWithdrawal(5_000_000L, 500_000L, reviewed).exceptionOrNull(),
        )
        assertIs<ComputeVerifiedFiatError.StaleRate>(transport.priceSell(moony, SOLD, reviewed).exceptionOrNull())
        val current = assertNotNull(transport.rate(CurrencyCode.CAD))
        assertEquals(Rate(1.45, CurrencyCode.CAD), current)
        val sent = transport.priceWithdrawal(5_000_000L, 500_000L, current).getOrThrow().amount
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
            transport.priceWithdrawal(5_000_000L, 500_000L, reviewed).exceptionOrNull(),
        )
        assertIs<ComputeVerifiedFiatError.StaleRate>(transport.priceSell(moony, SOLD, reviewed).exceptionOrNull())
    }

    @Test
    fun `a currency with no proof has no rate, and par stands only on a USD proof`() = runTest {
        saveRate(CurrencyCode.CAD, 1.40)

        assertNull(transport.rate(CurrencyCode.EUR))
        assertNull(transport.rate(CurrencyCode.USD))
        assertIs<ComputeVerifiedFiatError.StaleRate>(
            transport.priceWithdrawal(5_000_000L, 500_000L, Rate.oneToOne).exceptionOrNull(),
        )

        saveRate(CurrencyCode.USD, 1.0)
        assertEquals(Rate.oneToOne, transport.rate(CurrencyCode.USD))
        assertTrue(transport.priceWithdrawal(5_000_000L, 500_000L, Rate.oneToOne).isSuccess)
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

        // Both are internal to :services:opencode; what is tested here is that the transport holds up over them.
        fun proofCache(clock: Clock): VerifiedProtoManager =
            VerifiedProtoManager::class.java.getDeclaredConstructor(Clock::class.java).newInstance(clock)

        fun calculator(proofs: VerifiedProtoManager, currencies: CurrencyController): VerifiedFiatCalculator =
            Class.forName("com.getcode.opencode.internal.exchange.RealVerifiedFiatCalculator")
                .getDeclaredConstructor(VerifiedProtoManager::class.java, CurrencyController::class.java)
                .newInstance(proofs, currencies) as VerifiedFiatCalculator
    }
}
