package com.flipcash.app.e2e

import com.codeinc.opencode.gen.account.v1.OcpAccountService
import com.codeinc.opencode.gen.account.v1.OcpAccountService.GetTokenAccountInfosRequest.FilterCase
import com.codeinc.opencode.gen.common.v1.Model as OcpCommonModel
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.flipcash.app.e2e.withdraw.NOT_WIRE_METHODS
import com.flipcash.app.e2e.withdraw.RESTART_SCENARIOS
import com.flipcash.app.e2e.withdraw.RecordedSwap
import com.flipcash.app.e2e.withdraw.SALE_FUNDING
import com.flipcash.app.e2e.withdraw.SALE_SWAP
import com.flipcash.app.e2e.withdraw.SEND_FUNDING
import com.flipcash.app.e2e.withdraw.SEND_SWAP
import com.flipcash.app.e2e.withdraw.SESSION_RELEASE
import com.flipcash.app.e2e.withdraw.SESSION_RESUME
import com.flipcash.app.e2e.withdraw.WITHDRAW_SCENARIOS
import com.flipcash.app.e2e.withdraw.WithdrawLedger
import com.flipcash.app.e2e.withdraw.accountId
import com.flipcash.app.e2e.withdraw.value
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.google.protobuf.ByteString
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet

private const val TX = "ocp.transaction.v1.Transaction"
internal const val LIVE_MINT_DATA = "ocp.currency.v1.Currency/StreamLiveMintData"

/**
 * One Withdraw v2 scenario. The twelve share this class because their files differ only in seed
 * and script. The money streams are answered by `WithdrawConversation`; the names they are logged
 * under are registered here so the scenario's method list matches, and are never callable.
 */
internal class WithdrawFeature(override val id: String) : ScriptedFeature {
    init {
        require(id in WITHDRAW_SCENARIOS) { "$id is not a withdrawal scenario" }
    }

    override fun ScriptedCalls.register() {
        val ledger = state.withdrawal ?: throw ScriptedViolation("$id has no withdrawal state")

        reply("$TX/CanWithdrawToAccount") {
            val asked = Transaction.CanWithdrawToAccountRequest.parseFrom(request)
            // Withdraw v2 pays out USDF only, so its address check names that mint.
            if (asked.mint.value != ledger.usdf.address.value()) throw ScriptedRefusal("the destination is checked for the wrong mint")
            ledger.canWithdrawTo(asked.account.value).toByteArray()
        }
        reply("$TX/GetPendingSwaps") {
            val parsed = Transaction.GetPendingSwapsRequest.parseFrom(request)
            admitOwner(parsed.owner.value, parsed.signature.value, parsed.toBuilder().clearSignature().build().toByteArray())
            // The service lists only swaps still waiting for their funding, not every unfinished one.
            val pending = ledger.allSwaps().filter { !it.isFunded }
            val result = if (pending.isEmpty()) {
                Transaction.GetPendingSwapsResponse.Result.NOT_FOUND
            } else {
                Transaction.GetPendingSwapsResponse.Result.OK
            }
            Transaction.GetPendingSwapsResponse.newBuilder()
                .setResult(result)
                .addAllSwaps(pending.map { ledger.metadata(it) })
                .build().toByteArray()
        }
        reply("ocp.account.v1.Account/GetTokenAccountInfos") {
            val parsed = OcpAccountService.GetTokenAccountInfosRequest.parseFrom(request)
            val owner = parsed.owner.value
            // `AccountApi` signs for both owners before it sets either signature.
            val unsigned = parsed.toBuilder().clearSignature().clearRequestingOwnerSignature().build().toByteArray()
            admitOwner(owner, parsed.signature.value, unsigned)
            if (parsed.hasRequestingOwner() || parsed.hasRequestingOwnerSignature()) {
                admitOwner(parsed.requestingOwner.value, parsed.requestingOwnerSignature.value, unsigned)
            }
            val accounts = ledger.holdings()
                .map { (token, quarks) -> accountInfo(owner, ledger.vault(owner, token), token, quarks) }
                .filter { parsed.selects(it) }
            val result = if (accounts.isEmpty()) {
                OcpAccountService.GetTokenAccountInfosResponse.Result.NOT_FOUND
            } else {
                OcpAccountService.GetTokenAccountInfosResponse.Result.OK
            }
            OcpAccountService.GetTokenAccountInfosResponse.newBuilder()
                .setResult(result)
                .putAllTokenAccountInfos(accounts.associateBy { PublicKey(it.address.value.toByteArray().toList()).base58() })
                .build().toByteArray()
        }
        reply("ocp.currency.v1.Currency/GetMints") {
            val asked = Currency.GetMintsRequest.parseFrom(request).addressesList.map { it.value }
            val response = Currency.GetMintsResponse.newBuilder().setResult(Currency.GetMintsResponse.Result.OK)
            ledger.mints().filter { asked.isEmpty() || it.address.value in asked }.forEach {
                response.putMetadataByAddress(PublicKey(it.address.value.toByteArray().toList()).base58(), it)
            }
            response.build().toByteArray()
        }
        holdAll(LIVE_MINT_DATA) { ledger.liveData() }

        if (ledger.seed.send != null) {
            reply("$TX/GetSwap") {
                val parsed = Transaction.GetSwapRequest.parseFrom(request)
                admitOwner(parsed.owner.value, parsed.signature.value, parsed.toBuilder().clearSignature().build().toByteArray())
                val swap = ledger.swap(parsed.id.value)
                Transaction.GetSwapResponse.newBuilder().apply {
                    if (swap == null) {
                        setResult(Transaction.GetSwapResponse.Result.NOT_FOUND)
                    } else {
                        setResult(Transaction.GetSwapResponse.Result.OK)
                        setSwap(ledger.metadata(swap))
                    }
                }.build().toByteArray()
            }
        }
        val names = buildSet {
            if (ledger.seed.send != null) addAll(listOf(SEND_SWAP, SEND_FUNDING))
            if (ledger.seed.sales.isNotEmpty()) addAll(listOf(SALE_SWAP, SALE_FUNDING))
            if (ledger.seed.send == null) add(SESSION_RELEASE)
            if (id in RESTART_SCENARIOS) add(SESSION_RESUME)
        }
        check(NOT_WIRE_METHODS.containsAll(names))
        names.forEach { name -> reply(name) { throw ScriptedViolation("$name is not a wire method") } }
    }
}

private fun ScriptedCalls.Call.admitOwner(owner: ByteString, signature: ByteString, unsigned: ByteArray) {
    if (state.owner == null || owner != state.owner) throw ScriptedRefusal("not the login owner")
    if (signature.size() != 64 || !Ed25519.verify(signature.toByteArray(), unsigned, owner.toByteArray())) {
        throw ScriptedRefusal("the owner's signature does not verify")
    }
}

private fun WithdrawLedger.canWithdrawTo(account: ByteString): Transaction.CanWithdrawToAccountResponse {
    val response = Transaction.CanWithdrawToAccountResponse.newBuilder()
    if (account != PublicKey(seed.destination.address).value()) return response.build()
    if (seed.destination.accountType != "owner") throw ScriptedViolation("unknown destination type")
    return response
        .setIsValidPaymentDestination(seed.destination.isValid)
        .setAccountType(Transaction.CanWithdrawToAccountResponse.AccountType.OwnerAccount)
        .setRequiresInitialization(seed.destination.requiresInitialization)
        .build()
}

private fun WithdrawLedger.metadata(swap: RecordedSwap): Transaction.SwapMetadata = Transaction.SwapMetadata.newBuilder()
    .setVerifiedMetadata(Transaction.VerifiedSwapMetadata.parseFrom(swap.metadata))
    .setState(
        when (val state = stateOf(swap)) {
            "created" -> Transaction.SwapMetadata.State.CREATED
            "submitting" -> Transaction.SwapMetadata.State.SUBMITTING
            "finalized" -> Transaction.SwapMetadata.State.FINALIZED
            "failed" -> Transaction.SwapMetadata.State.FAILED
            else -> throw ScriptedViolation("unknown swap state $state")
        },
    )
    .setSignature(OcpCommonModel.Signature.newBuilder().setValue(swap.proof))
    .build()

private fun OcpAccountService.GetTokenAccountInfosRequest.selects(account: OcpAccountService.TokenAccountInfo): Boolean =
    when (filterCase) {
        FilterCase.FILTER_BY_TOKEN_ADDRESS -> account.address == filterByTokenAddress
        FilterCase.FILTER_BY_ACCOUNT_TYPE -> account.accountType == filterByAccountType
        FilterCase.FILTER_BY_MINT_ADDRESS -> account.mint == filterByMintAddress
        FilterCase.FILTER_NOT_SET, null -> true
    }

/**
 * The owner's primary vault for [token], as the service reports an account it manages: the balance
 * comes from its own ledger, which a swap credits before the swap reads as finalized.
 */
private fun accountInfo(owner: ByteString, vault: PublicKey, token: Token, quarks: Long): OcpAccountService.TokenAccountInfo {
    val ownerId = OcpCommonModel.SolanaAccountId.newBuilder().setValue(owner).build()
    return OcpAccountService.TokenAccountInfo.newBuilder()
        .setAddress(vault.accountId())
        .setOwner(ownerId)
        .setAuthority(ownerId)
        .setMint(token.address.accountId())
        .setAccountType(OcpCommonModel.AccountType.PRIMARY)
        .setBalanceSource(OcpAccountService.TokenAccountInfo.BalanceSource.BALANCE_SOURCE_CACHE)
        .setManagementState(OcpAccountService.TokenAccountInfo.ManagementState.MANAGEMENT_STATE_LOCKED)
        .setBlockchainState(OcpAccountService.TokenAccountInfo.BlockchainState.BLOCKCHAIN_STATE_EXISTS)
        .setBalance(quarks)
        .build()
}

private fun WithdrawLedger.mints(): List<Currency.Mint> =
    listOf(mint(usdf).build()) + seed.tokens.map { seeded ->
        val token = tokens.getValue(seeded.id)
        val launchpad = token.launchpadMetadata!!
        mint(token).setLaunchpadMetadata(
            Currency.LaunchpadMetadata.newBuilder()
                .setCurrencyConfig(launchpad.currencyConfig.accountId())
                .setLiquidityPool(launchpad.liquidityPool.accountId())
                .setSeed(launchpad.seed.accountId())
                .setAuthority(launchpad.authority.accountId())
                .setMintVault(launchpad.mintVault.accountId())
                .setCoreMintVault(launchpad.coreMintVault.accountId())
                .setSupplyFromBonding(supply(token.address))
                .setSellFeeBps(sellFeeBps(seeded.id)),
        ).build()
    }

@OptIn(InternalOpenCodeApi::class)
private fun mint(token: Token): Currency.Mint.Builder = Currency.Mint.newBuilder()
    .setAddress(token.address.accountId())
    .setDecimals(token.decimals)
    .setName(token.name)
    .setSymbol(token.symbol)
    .setVmMetadata(
        Currency.VmMetadata.newBuilder()
            .setAuthority(token.vmMetadata.authority.accountId())
            .setVm(token.vmMetadata.vm.accountId())
            .setOmnibus(token.vmMetadata.omnibus.accountId())
            .setLockDurationInDays(token.vmMetadata.lockDurationInDays),
    )

@Module
@InstallIn(SingletonComponent::class)
internal object WithdrawModule {
    @Provides
    @IntoSet
    fun changedTerms(): ScriptedFeature = WithdrawFeature("withdraw-changed-terms")

    @Provides
    @IntoSet
    fun dollars(): ScriptedFeature = WithdrawFeature("withdraw-dollars")

    @Provides
    @IntoSet
    fun flatFeeChanged(): ScriptedFeature = WithdrawFeature("withdraw-flat-fee-changed")

    @Provides
    @IntoSet
    fun flatFeeUnavailable(): ScriptedFeature = WithdrawFeature("withdraw-flat-fee-unavailable")

    @Provides
    @IntoSet
    fun mixed(): ScriptedFeature = WithdrawFeature("withdraw-mixed")

    @Provides
    @IntoSet
    fun pending(): ScriptedFeature = WithdrawFeature("withdraw-pending")

    @Provides
    @IntoSet
    fun poolFeeChanged(): ScriptedFeature = WithdrawFeature("withdraw-pool-fee-changed")

    @Provides
    @IntoSet
    fun restartFailed(): ScriptedFeature = WithdrawFeature("withdraw-restart-failed")

    @Provides
    @IntoSet
    fun restartFailedConverted(): ScriptedFeature = WithdrawFeature("withdraw-restart-failed-converted")

    @Provides
    @IntoSet
    fun restartSuccess(): ScriptedFeature = WithdrawFeature("withdraw-restart-success")

    @Provides
    @IntoSet
    fun restartSuccessConverted(): ScriptedFeature = WithdrawFeature("withdraw-restart-success-converted")

    @Provides
    @IntoSet
    fun twoSales(): ScriptedFeature = WithdrawFeature("withdraw-two-sales")
}
