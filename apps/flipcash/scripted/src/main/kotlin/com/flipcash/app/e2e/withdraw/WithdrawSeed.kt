package com.flipcash.app.e2e.withdraw

import com.flipcash.app.e2e.hexBytes
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.solana.extensions.deriveVirtualMachineAccount
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.HolderMetrics
import com.getcode.opencode.model.financial.LaunchpadMetadata
import com.getcode.opencode.model.financial.Token as TokenModel
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import kotlinx.serialization.Serializable

private const val TX = "ocp.transaction.v1.Transaction"
internal const val STATEFUL_SWAP = "$TX/StatefulSwap"

/** Call-log names for the two wire methods a withdrawal moves money through. */
internal const val SALE_SWAP = "$TX/StatefulSwapSale"
internal const val SALE_FUNDING = "$TX/SubmitIntentSaleFunding"
internal const val SEND_SWAP = "$TX/StatefulSwapSend"
internal const val SEND_FUNDING = "$TX/SubmitIntentSendFunding"

/** Call-log markers for something the test did, not a call. */
internal const val SESSION_RESUME = "scripted.session/Resume"
internal const val SESSION_RELEASE = "scripted.session/Release"

/** Names the log uses that no client may call. */
internal val NOT_WIRE_METHODS =
    setOf(SALE_SWAP, SALE_FUNDING, SEND_SWAP, SEND_FUNDING, SESSION_RESUME, SESSION_RELEASE)

/** The scenarios whose run spans one real process restart. */
internal val RESTART_SCENARIOS = setOf(
    "withdraw-restart-failed",
    "withdraw-restart-failed-converted",
    "withdraw-restart-success",
    "withdraw-restart-success-converted",
)

/** Every withdrawal scenario, by exact id: only these change what the base handlers answer. */
internal val WITHDRAW_SCENARIOS = RESTART_SCENARIOS + setOf(
    "withdraw-changed-terms",
    "withdraw-dollars",
    "withdraw-flat-fee-changed",
    "withdraw-flat-fee-unavailable",
    "withdraw-mixed",
    "withdraw-pending",
    "withdraw-pool-fee-changed",
    "withdraw-two-sales",
)

private const val LOCKOUT_DAYS = 21

/** The rate the vectors price a pool at when the seed leaves its sell fee null. */
private const val HOUSE_SELL_FEE_BPS = 100

@Serializable
internal class WithdrawSeed(
    val currency: String,
    val fxRate: String,
    /** What the send is worth in [currency], fee included, at the rate the send is priced at. */
    val amount: String,
    val withdrawalFeeUsdfQuarks: Long,
    val dollarsUsdfQuarks: Long,
    val tokens: List<Token>,
    val destination: Destination,
    val sales: List<Sale>,
    val send: Send?,
    val timeline: List<Moment>,
) {
    @Serializable
    class Token(
        val id: String,
        val name: String,
        val symbol: String,
        val decimals: Int,
        val mint: String,
        val vmAuthority: String,
        val currencyConfig: String,
        val liquidityPool: String,
        val seed: String,
        val authority: String,
        val mintVault: String,
        val coreMintVault: String,
        val tokenQuarks: Long,
        val supplyQuarks: Long,
        val poolSellFeeBps: Int?,
    )

    @Serializable
    class Destination(
        val address: String,
        val accountType: String,
        val isValid: Boolean,
        val requiresInitialization: Boolean,
    )

    @Serializable
    class Sale(val source: String, val tokenQuarks: Long, val deliveredUsdfQuarks: Long)

    @Serializable
    class Send(val usdfQuarks: Long, val feeUsdfQuarks: Long)

    /** What the server starts answering at [on]: `launch`, `resume` or `release`. */
    @Serializable
    class Moment(
        val on: String,
        val sendState: String? = null,
        val fxRate: String? = null,
        val withdrawalFeeUsdfQuarks: Long? = null,
        val userFlagsResult: String? = null,
        val poolSellFeeBps: Map<String, Int>? = null,
    )
}

private fun String.key() = PublicKey(hexBytes().toList())

/** The shipping model for a seeded token, so the server derives accounts with the app's code. */
@OptIn(InternalOpenCodeApi::class)
internal fun WithdrawSeed.Token.model(): TokenModel {
    val address = Mint(mint.hexBytes().toList())
    val vmAuthority = vmAuthority.key()
    return TokenModel(
        address = address,
        decimals = decimals,
        name = name,
        symbol = symbol,
        createdAt = null,
        description = "",
        imageUrl = "",
        vmMetadata = VmMetadata(
            vm = PublicKey.deriveVirtualMachineAccount(address, vmAuthority, LOCKOUT_DAYS.toUByte()).publicKey,
            authority = vmAuthority,
            lockDurationInDays = LOCKOUT_DAYS,
        ),
        launchpadMetadata = LaunchpadMetadata(
            currencyConfig = currencyConfig.key(),
            liquidityPool = liquidityPool.key(),
            seed = seed.key(),
            authority = authority.key(),
            mintVault = mintVault.key(),
            coreMintVault = coreMintVault.key(),
            currentCirculatingSupplyQuarks = supplyQuarks,
            sellFeeBps = poolSellFeeBps ?: HOUSE_SELL_FEE_BPS,
            price = Fiat.Zero,
            marketCap = Fiat.Zero,
        ),
        billCustomizations = null,
        socialLinks = emptyList(),
        holderMetrics = HolderMetrics.None,
    )
}
