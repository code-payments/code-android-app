package com.flipcash.app.auth

import com.flipcash.app.core.backup.AccessKeyFunding
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.services.user.UserManager
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.accounts.AccountInfo
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.base58
import com.getcode.utils.base58
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Item 4 through the injected wiring: the end-of-hold balances are the server's raw quarks, fetched
 * per check. The wiring this replaced read the token list the app builds from those accounts, which
 * drops an account whose mint metadata can't be resolved and values the rest in fiat.
 */
class ServerAccessKeyHoldSourceWiringTest {

    private val accountId = List(32) { 7.toByte() }
    private val owner = accountId.base58
    private val cluster = mockk<AccountCluster>()

    private val userManager = mockk<UserManager> {
        every { accountId } returns this@ServerAccessKeyHoldSourceWiringTest.accountId
        every { accountCluster } returns cluster
    }

    private val tokens = mockk<TokenController> {
        // As the real build does for a mint whose metadata it can't resolve: the account is dropped.
        coEvery { buildTokenBalances(any(), any()) } returns emptyList()
    }

    private val flags = mockk<FeatureFlagController> {
        every { observe(FeatureFlag.TreatAccessKeyBackupAsFunded) } returns MutableStateFlow(false)
    }

    private val source = ServerAccessKeyHoldSource(
        userManager = userManager,
        feed = mockk(),
        requests = mockk(),
        tokens = tokens,
        flags = flags,
    )

    private fun account(quarks: Long, mint: Mint = Mint.usdf) =
        mockk<AccountInfo> { every { balance } returns quarks; every { this@mockk.mint } returns mint }

    @Test
    fun `item 4 - one quark of a token with no metadata counts as funded`() = runTest {
        coEvery { tokens.fetchPrimaryAccounts(cluster) } returns Result.success(listOf(account(0), account(1)))

        val balances = source.balances(owner)

        assertEquals(listOf(0uL, 1uL), balances!!.map { it.quarks })
        assertTrue(AccessKeyFunding.isFunded(balances.map { it.quarks }))
    }

    @Test
    fun `each holding carries its mint, so the end-of-hold check can tell Dollars from another token`() = runTest {
        val other = Mint("EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v")
        coEvery { tokens.fetchPrimaryAccounts(cluster) } returns
            Result.success(listOf(account(7, Mint.usdf), account(9, other)))

        assertEquals(
            listOf(
                AccessKeyFunding.Holding(Mint.usdf.base58(), 7uL),
                AccessKeyFunding.Holding(other.base58(), 9uL),
            ),
            source.balances(owner),
        )
    }

    @Test
    fun `item 4 - each check fetches the server's balances again`() = runTest {
        coEvery { tokens.fetchPrimaryAccounts(cluster) } returnsMany listOf(
            Result.success(listOf(account(0))),
            Result.success(listOf(account(5))),
        )

        assertEquals(listOf(0uL), source.balances(owner)!!.map { it.quarks })
        assertEquals(listOf(5uL), source.balances(owner)!!.map { it.quarks })
        coVerify(exactly = 2) { tokens.fetchPrimaryAccounts(cluster) }
    }

    @Test
    fun `item 4 - a failed server fetch is null`() = runTest {
        coEvery { tokens.fetchPrimaryAccounts(cluster) } returns Result.failure(IllegalStateException("offline"))

        assertNull(source.balances(owner))
    }

    @Test
    fun `item 4 - an account with no cluster yet is not read`() = runTest {
        every { userManager.accountCluster } returns null

        assertNull(source.balances(owner))
        coVerify(exactly = 0) { tokens.fetchPrimaryAccounts(any()) }
    }
}
