package com.getcode.opencode.internal.network.services

import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.GetPendingSwapsResponse
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.internal.domain.mapping.SwapMetadataMapper
import com.getcode.opencode.internal.network.api.TransactionApi
import com.getcode.opencode.model.core.errors.GetPendingSwapsError
import com.getcode.opencode.model.transactions.Swap
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * [SwapService.getPendingSwaps] keeps the entries it can decode, for the callers that only show or fund what it
 * lists. [SwapService.getEveryPendingSwap] is the same read for a caller that treats what is not listed as not
 * pending, so an entry it can't decode fails the read.
 */
class SwapServicePendingSwapsTest {

    private val owner = mockk<Ed25519.KeyPair>(relaxed = true)
    private val api = mockk<TransactionApi>()
    private val mapper = mockk<SwapMetadataMapper>()
    private val service = SwapService(api, mapper)

    private val known = metadata(1)
    private val unknown = metadata(2)
    private val decoded = mockk<Swap>()

    private fun metadata(state: Int): OcpTransactionService.SwapMetadata =
        OcpTransactionService.SwapMetadata.newBuilder().setStateValue(state).build()

    private fun answers(result: GetPendingSwapsResponse.Result, vararg swaps: OcpTransactionService.SwapMetadata) {
        coEvery { api.getPendingSwaps(owner) } returns GetPendingSwapsResponse.newBuilder()
            .setResult(result)
            .addAllSwaps(swaps.toList())
            .build()
        every { mapper.map(known) } returns decoded
        every { mapper.map(unknown) } returns null
    }

    @Test
    fun `the plain read leaves out an entry it cannot decode`() = runTest {
        answers(GetPendingSwapsResponse.Result.OK, unknown, known)

        assertEquals(listOf(decoded), service.getPendingSwaps(owner).getOrThrow())
    }

    @Test
    fun `the strict read fails when any entry cannot be decoded, and counts them`() = runTest {
        answers(GetPendingSwapsResponse.Result.OK, known, unknown, unknown)

        val error = service.getEveryPendingSwap(owner).exceptionOrNull()

        assertIs<GetPendingSwapsError.Undecodable>(error)
        assertEquals(2, error.undecoded)
    }

    @Test
    fun `the strict read lists every entry when all of them decode, and none when none are pending`() = runTest {
        answers(GetPendingSwapsResponse.Result.OK, known, known)
        assertEquals(listOf(decoded, decoded), service.getEveryPendingSwap(owner).getOrThrow())

        answers(GetPendingSwapsResponse.Result.OK)
        assertEquals(emptyList(), service.getEveryPendingSwap(owner).getOrThrow())
    }

    @Test
    fun `the strict read keeps the plain read's other answers`() = runTest {
        answers(GetPendingSwapsResponse.Result.NOT_FOUND)
        assertIs<GetPendingSwapsError.NotFound>(service.getEveryPendingSwap(owner).exceptionOrNull())

        coEvery { api.getPendingSwaps(owner) } throws IllegalStateException("offline")
        assertTrue(service.getEveryPendingSwap(owner).isFailure)
    }
}
