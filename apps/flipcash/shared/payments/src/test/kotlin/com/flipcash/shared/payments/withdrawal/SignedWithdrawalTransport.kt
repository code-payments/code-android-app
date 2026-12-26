package com.flipcash.shared.payments.withdrawal

import com.codeinc.opencode.gen.common.v1.solanaAccountId
import com.codeinc.opencode.gen.currency.v1.coreMintFiatExchangeRate
import com.codeinc.opencode.gen.currency.v1.launchpadCurrencyReserveState
import com.codeinc.opencode.gen.currency.v1.verifiedCoreMintFiatExchangeRate
import com.codeinc.opencode.gen.currency.v1.verifiedLaunchpadCurrencyReserveState
import com.flipcash.app.core.time.TimeProvider
import com.flipcash.app.tokens.TokenCoordinator
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.services.controllers.AccountController
import com.flipcash.services.models.UserFlags
import com.flipcash.services.user.UserManager
import com.getcode.opencode.controllers.CurrencyController
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.controllers.TransactionOperations
import com.getcode.opencode.exchange.VerifiedFiat
import com.getcode.opencode.internal.solana.model.SwapId
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.opencode.model.accounts.AccountType
import com.getcode.opencode.model.core.errors.SubmitIntentError
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Rate
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * [fake]'s server behind the shipped [OpenCodeWithdrawalTransport]: every rate, price and amount signed comes
 * from the production transport, verified calculator and proof cache, fed with proofs of [fake]'s pools. What
 * would have gone over the network is kept in [signedSells], [signedSends] and [signedFundings], and only then
 * does [fake] settle it.
 *
 * With [network], a sell, send or funding goes there instead, whatever is behind it moves [fake]'s swaps, and
 * nothing is kept here. Balances are then read as the shipped transport reads them, the wallet's reload included.
 * [session] is who is signed in, and [resolving] where the calculator fetches proofs, which is otherwise a real
 * thread. With [polls], a settlement is waited for on [network] too, one look at a time.
 */
class SignedWithdrawalTransport(
    val fake: FakeWithdrawalTransport,
    owner: AccountCluster,
    private val network: TransactionOperations? = null,
    session: () -> AccountCluster? = { owner.takeIf { fake.account == it.withdrawalAccount } },
    resolving: CoroutineScope? = null,
    private val polls: Boolean = false,
) : WithdrawalTransport by fake {

    val signedSells = mutableListOf<VerifiedFiat>()
    val signedSends = mutableListOf<VerifiedFiat>()
    val signedFundings = mutableListOf<VerifiedFiat>()

    /** Runs as a sell, send or funding reaches the shipped transport, before it reads anything. */
    var onDispatch: suspend () -> Unit = {}

    /** Every read this transport started, in order, and what runs before each one is answered. */
    val reads = mutableListOf<String>()
    var onRead: suspend (String) -> Unit = {}

    private suspend fun read(what: String) {
        reads += what
        onRead(what)
    }

    /** The ids each funding was signed under, in step with [signedFundings]. */
    val fundingIntents = mutableListOf<List<Byte>>()

    /** The server's answer to a signed funding. A failure here leaves the swap as [fake] has it. */
    var onFund: suspend () -> Result<Unit> = { Result.success(Unit) }

    var now: Instant = Instant.fromEpochSeconds(1_800_000_000)
    private val proofs = proofCache(object : Clock {
        override fun now(): Instant = this@SignedWithdrawalTransport.now
    })

    private val transactions = mockk<TransactionOperations> {
        coEvery { sell(any(), any(), any(), any(), any(), any()) } coAnswers {
            signedIfAllowed(arg(5)) {
                signedSells += secondArg<VerifiedFiat>()
                Result.success(arg(3))
            }
        }
        coEvery { withdrawUsdf(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            signedIfAllowed(arg(7)) {
                signedSends += firstArg<VerifiedFiat>()
                Result.success(arg(5))
            }
        }
        coEvery { fundSwap(any(), any(), any(), any(), any()) } coAnswers {
            signedIfAllowed(arg(4)) {
                signedFundings += thirdArg<VerifiedFiat>()
                fundingIntents += arg<List<Byte>>(3)
                onFund()
            }
        }
    }

    /** [sign]s once [mayFund] says so, as the network client does. */
    private suspend fun <T> signedIfAllowed(mayFund: () -> Boolean, sign: suspend () -> Result<T>): Result<T> =
        if (mayFund()) sign() else Result.failure(SubmitIntentError.Withheld())

    private val shipped = OpenCodeWithdrawalTransport(
        transactions = network ?: transactions,
        swaps = mockk(),
        tokenCoordinator = mockk<TokenCoordinator> {
            coEvery { refresh() } coAnswers {
                read(WALLET_RELOAD)
                true
            }
        },
        verifiedFiatCalculator = calculator(
            proofs,
            mockk<CurrencyController> { coEvery { getLiveMintData(any(), any(), any()) } returns Result.success(Unit) },
            resolving,
        ),
        tokenController = mockk<TokenController> {
            coEvery { getTokenMetadata(any<List<Mint>>()) } coAnswers {
                read("sell fees")
                Result.success(firstArg<List<Mint>>().mapNotNull { fake.pools[it]?.token })
            }
            coEvery { fetchPrimaryAccounts(any()) } coAnswers {
                read("balances")
                val holder = firstArg<AccountCluster>()
                fake.holdings(holder).map { held -> held.quarks.map { (mint, quarks) -> account(holder, mint, quarks) } }
            }
        },
        accounts = mockk<AccountController> {
            coEvery { getUserFlags() } coAnswers {
                read("fee")
                Result.success(mockk<UserFlags>())
            }
        },
        userFlags = mockk<UserFlagsCoordinator> {
            coEvery { withdrawalFeeFor(any()) } answers { fake.fee?.let { Fiat(it, CurrencyCode.USD) } }
        },
        userManager = mockk<UserManager> {
            every { accountCluster } answers { session() }
        },
        time = object : TimeProvider {
            override fun now(): Instant = this@SignedWithdrawalTransport.now
        },
    )

    /** Streams a proof of the rate and of every pool as they are on the server now. */
    private fun stream() {
        val at = Timestamp.newBuilder().setSeconds(now.epochSeconds).build()
        fake.verifiedRate?.let { rate ->
            proofs.saveRates(
                listOf(
                    verifiedCoreMintFiatExchangeRate {
                        exchangeRate = coreMintFiatExchangeRate {
                            currencyCode = rate.currency.name
                            exchangeRate = rate.fx
                            timestamp = at
                        }
                    },
                ),
            )
        }
        proofs.saveReserveStates(
            fake.pools.values.map { pool ->
                verifiedLaunchpadCurrencyReserveState {
                    reserveState = launchpadCurrencyReserveState {
                        mint = solanaAccountId { value = ByteString.copyFrom(pool.mint.bytes.toByteArray()) }
                        supplyFromBonding = pool.supply
                        timestamp = at
                    }
                }
            },
        )
    }

    override fun activeAccount(): String? = shipped.activeAccount()

    override fun isSignedIn(owner: AccountCluster): Boolean = shipped.isSignedIn(owner)

    override suspend fun rate(currency: CurrencyCode): Rate? {
        read("rate")
        stream()
        return shipped.rate(currency)
    }

    override suspend fun feeUsdMicros(): Long? = shipped.feeUsdMicros()

    override suspend fun holdings(owner: AccountCluster): Result<WithdrawalHoldings> =
        if (network == null) fake.holdings(owner) else shipped.holdings(owner)

    override suspend fun vaults(
        owner: AccountCluster,
        mints: Set<Mint>,
        readOnly: Boolean,
    ): Result<Map<Mint, Long>> {
        read("vaults")
        return fake.vaults(owner, mints, readOnly)
    }

    override suspend fun swap(owner: AccountCluster, swapId: SwapId): Result<SwapView> {
        read("swap")
        return fake.swap(owner, swapId)
    }

    override suspend fun pendingSwaps(owner: AccountCluster): Result<List<SwapView>> {
        read("pending swaps")
        return fake.pendingSwaps(owner)
    }

    override suspend fun awaitFinalized(owner: AccountCluster, swapId: SwapId): Result<SwapView> {
        read("settlement")
        return if (polls) shipped.awaitFinalized(owner, swapId) else fake.awaitFinalized(owner, swapId)
    }

    override suspend fun priceSell(from: Mint, quarks: Long, rate: Rate): Result<PricedSell> {
        stream()
        return shipped.priceSell(from, quarks, rate)
    }

    override suspend fun priceSells(quarks: Map<Mint, Long>, rate: Rate): Map<Mint, Result<PricedSell>> {
        stream()
        return shipped.priceSells(quarks, rate)
    }

    override suspend fun priceWithdrawal(send: ApprovedSend): Result<PricedWithdrawal> {
        stream()
        return shipped.priceWithdrawal(send)
    }

    override suspend fun sell(
        owner: AccountCluster,
        sell: ApprovedSell,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit> {
        onDispatch()
        stream()
        shipped.sell(owner, sell, swapId, fundingIntentId, mayFund, willSign).onFailure { return Result.failure(it) }
        if (network != null) return Result.success(Unit)
        return fake.sell(owner, sell, swapId, fundingIntentId, mayFund) { true }
    }

    override suspend fun withdraw(
        owner: AccountCluster,
        send: ApprovedSend,
        destination: PublicKey,
        destinationOwner: PublicKey,
        swapId: SwapId,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
    ): Result<Unit> {
        onDispatch()
        stream()
        shipped.withdraw(owner, send, destination, destinationOwner, swapId, fundingIntentId, mayFund)
            .onFailure { return Result.failure(it) }
        if (network != null) return Result.success(Unit)
        return fake.withdraw(owner, send, destination, destinationOwner, swapId, fundingIntentId, mayFund)
    }

    override suspend fun fund(
        owner: AccountCluster,
        debit: ApprovedDebit,
        fundingIntentId: List<Byte>,
        mayFund: suspend () -> Boolean,
        willSign: suspend (PricedSell) -> Boolean,
    ): Result<Unit> {
        onDispatch()
        stream()
        shipped.fund(owner, debit, fundingIntentId, mayFund, willSign).onFailure { return Result.failure(it) }
        if (network != null) return Result.success(Unit)
        return fake.fund(owner, debit, fundingIntentId, mayFund) { true }
    }

    private fun account(owner: AccountCluster, mint: Mint, quarks: Long) = AccountInfo(
        address = PublicKey(List(32) { 50 }),
        owner = owner.authorityPublicKey,
        authority = owner.authorityPublicKey,
        accountType = AccountType.Primary,
        index = 0,
        balanceSource = AccountInfo.BalanceSource.Blockchain,
        balance = quarks,
        managementState = AccountInfo.ManagementState.Locked,
        blockchainState = AccountInfo.BlockchainState.Exists,
        claimState = AccountInfo.ClaimState.Unknown,
        originalExchangeData = mockk(),
        mint = mint,
        createdAt = null,
        isGiftCardIssuer = false,
        usdCostBasis = 0.0,
    )

    companion object {
        const val WALLET_RELOAD = "wallet reload"
    }
}
