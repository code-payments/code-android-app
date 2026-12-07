package com.flipcash.app.tokens

import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.HolderMetrics
import com.getcode.opencode.model.financial.MintMetadata
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.TokenWithBalance
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Access Key spec row 3h: a holding worth less than one cent still counts as money. */
class TokenStateHoldsAnyQuarksTest {

    private val mint = Mint(List(32) { 1.toByte() })

    private val dummyKey = PublicKey.fromBase58("11111111111111111111111111111111")

    private fun token(): Token = MintMetadata(
        address = mint,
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
    fun `a holding whose value rounds to zero but has quarks counts`() {
        val state = TokenCoordinator.TokenState().withAccounts(
            listOf(TokenWithBalance(token(), Fiat.Zero, Fiat.Zero, tokenQuarks = 1L)),
        )

        assertTrue(state.holdsAnyQuarks)
    }

    @Test
    fun `a holding with no quarks and no value does not count`() {
        val state = TokenCoordinator.TokenState().withAccounts(
            listOf(TokenWithBalance(token(), Fiat.Zero, Fiat.Zero, tokenQuarks = 0L)),
        )

        assertFalse(state.holdsAnyQuarks)
    }

    @Test
    fun `a value restored without quarks counts when positive`() {
        val state = TokenCoordinator.TokenState(
            holdings = mapOf(mint to TokenCoordinator.Holding(value = Fiat(quarks = 5))),
        )

        assertTrue(state.holdsAnyQuarks)
    }
}
