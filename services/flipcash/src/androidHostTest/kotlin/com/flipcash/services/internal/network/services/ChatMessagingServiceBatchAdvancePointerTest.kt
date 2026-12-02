package com.flipcash.services.internal.network.services

import com.codeinc.flipcash.gen.messaging.v1.MessagingService as RpcMessagingService
import com.flipcash.services.internal.network.api.ChatMessagingApi
import com.flipcash.services.models.AdvancePointerError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.PointerAdvance
import com.flipcash.services.models.chat.PointerType
import com.getcode.ed25519kmp.Ed25519
import io.grpc.Status
import io.grpc.StatusException
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ChatMessagingServiceBatchAdvancePointerTest {

    private val api = mockk<ChatMessagingApi>()
    private val service = ChatMessagingService(api)
    private val owner = mockk<Ed25519.KeyPair>(relaxed = true)

    private fun chat(seed: Int) = ChatId(ByteArray(32) { seed.toByte() })

    private fun advances(count: Int) = List(count) { PointerAdvance(chat(it), PointerType.READ, 10L + it) }

    private fun batchResponse(
        vararg results: Int,
        batchResult: Int = RpcMessagingService.BatchAdvancePointerResponse.Result.OK_VALUE,
    ): RpcMessagingService.BatchAdvancePointerResponse =
        RpcMessagingService.BatchAdvancePointerResponse.newBuilder()
            .setResultValue(batchResult)
            .apply { results.forEach { addResultsValue(it) } }
            .build()

    private fun singleResponse(result: Int): RpcMessagingService.AdvancePointerResponse =
        RpcMessagingService.AdvancePointerResponse.newBuilder()
            .setResultValue(result)
            .build()

    // A2: each entry maps as the single call maps the same result, unknown values included.
    @Test
    fun `batch entries map exactly as single advancePointer maps the same result`() = runTest {
        val values = listOf(
            RpcMessagingService.AdvancePointerResponse.Result.OK_VALUE,
            RpcMessagingService.AdvancePointerResponse.Result.DENIED_VALUE,
            RpcMessagingService.AdvancePointerResponse.Result.MESSAGE_NOT_FOUND_VALUE,
            99,
        )
        coEvery { api.batchAdvancePointer(any(), any()) } returns batchResponse(*values.toIntArray())

        val batch = service.batchAdvancePointer(owner, advances(values.size)).getOrThrow()

        assertEquals(values.size, batch.size)
        values.forEachIndexed { index, value ->
            coEvery { api.advancePointer(any(), any(), any(), any()) } returns singleResponse(value)
            val single = service.advancePointer(owner, chat(index), PointerType.READ, 10L + index)

            assertEquals(single.isSuccess, batch[index].isSuccess, "entry $index success")
            assertEquals(
                single.exceptionOrNull()?.let { it::class },
                batch[index].exceptionOrNull()?.let { it::class },
                "entry $index failure type",
            )
        }
        assertTrue(batch[0].isSuccess)
        assertIs<AdvancePointerError.Denied>(batch[1].exceptionOrNull())
        assertIs<AdvancePointerError.MessageNotFound>(batch[2].exceptionOrNull())
        assertIs<AdvancePointerError.Unrecognized>(batch[3].exceptionOrNull())
    }

    // A2: results is read only when result is OK.
    @Test
    fun `a batch result other than OK fails the call and ignores results`() = runTest {
        coEvery { api.batchAdvancePointer(any(), any()) } returns batchResponse(
            RpcMessagingService.AdvancePointerResponse.Result.OK_VALUE,
            batchResult = 7,
        )

        val result = service.batchAdvancePointer(owner, advances(1))

        assertIs<AdvancePointerError.Unrecognized>(result.exceptionOrNull())
    }

    @Test
    fun `a results count that does not match the advances fails the call`() = runTest {
        coEvery { api.batchAdvancePointer(any(), any()) } returns batchResponse(
            RpcMessagingService.AdvancePointerResponse.Result.OK_VALUE,
        )

        val result = service.batchAdvancePointer(owner, advances(2))

        assertIs<AdvancePointerError.Other>(result.exceptionOrNull())
    }

    // A2: a failed call maps the way a failed single call does.
    @Test
    fun `a transport failure fails the call as single advancePointer does`() = runTest {
        val cause = StatusException(Status.UNAVAILABLE)
        coEvery { api.batchAdvancePointer(any(), any()) } throws cause
        coEvery { api.advancePointer(any(), any(), any(), any()) } throws cause

        val batch = service.batchAdvancePointer(owner, advances(2))
        val single = service.advancePointer(owner, chat(0), PointerType.READ, 10L)

        val batchError = assertIs<AdvancePointerError.Other>(batch.exceptionOrNull())
        val singleError = assertIs<AdvancePointerError.Other>(single.exceptionOrNull())
        assertEquals(singleError.cause, batchError.cause)
    }

    @Test
    fun `a server without the RPC fails the call`() = runTest {
        coEvery { api.batchAdvancePointer(any(), any()) } throws StatusException(Status.UNIMPLEMENTED)

        val result = service.batchAdvancePointer(owner, advances(1))

        assertIs<AdvancePointerError.Other>(result.exceptionOrNull())
    }
}
