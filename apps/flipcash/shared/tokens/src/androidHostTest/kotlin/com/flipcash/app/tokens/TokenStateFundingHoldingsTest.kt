package com.flipcash.app.tokens

import com.flipcash.app.core.backup.AccessKeyFunding
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.HolderMetrics
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import org.junit.Test
import kotlin.test.assertEquals

/** Access Key spec A2: the funding check reads raw quarks, never a fiat estimate. */
class TokenStateFundingHoldingsTest {

    private val mint = Mint(List(32) { 1.toByte() })

    private val dummyKey = PublicKey.fromBase58("11111111111111111111111111111111")

    private fun token(address: Mint = mint): Token = MintMetadata(
        address = address,
        decimals = 10,
        name = "TestCoin",
        symbol = "TEST",
        createdAt = null,
        description = "",
        imageUrl = "",
        vmMetadata = VmMetadata(vm = dummyKey, authority = dummyKey, lockDurationInDays = 21),
        launchpadMetadata = null,
        billCustomizations = null,
        socialLinks = emptyList(),
        holderMetrics = HolderMetrics.None,
    )

    @Test
    fun `a holding whose value rounds to zero reports its quarks`() {
        val state = TokenCoordinator.TokenState().withAccounts(
            listOf(TokenWithBalance(token(), Fiat.Zero, Fiat.Zero, tokenQuarks = 1L)),
        )

        assertEquals(listOf(AccessKeyFunding.Holding(mint.base58(), 1uL)), state.fundingHoldings)
    }

    @Test
    fun `a holding with no quarks reports zero`() {
        val state = TokenCoordinator.TokenState().withAccounts(
            listOf(TokenWithBalance(token(), Fiat.Zero, Fiat.Zero, tokenQuarks = 0L)),
        )

        assertEquals(listOf(AccessKeyFunding.Holding(mint.base58(), 0uL)), state.fundingHoldings)
    }

    @Test
    fun `a value restored without quarks does not stand in for another token's quarks`() {
        val state = TokenCoordinator.TokenState(
            holdings = mapOf(mint to TokenCoordinator.Holding(value = Fiat(quarks = 5))),
        )

        assertEquals(listOf(AccessKeyFunding.Holding(mint.base58(), 0uL)), state.fundingHoldings)
    }

    @Test
    fun `a Dollars value restored without quarks stands in for them`() {
        val state = TokenCoordinator.TokenState(
            holdings = mapOf(Mint.usdf to TokenCoordinator.Holding(value = Fiat(quarks = 10_000))),
        )

        assertEquals(listOf(AccessKeyFunding.Holding(Mint.usdf.base58(), 10_000uL)), state.fundingHoldings)
    }
}
