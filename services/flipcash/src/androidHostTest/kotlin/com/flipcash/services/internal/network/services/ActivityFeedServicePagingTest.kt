package com.flipcash.services.internal.network.services

import com.codeinc.flipcash.gen.activity.v1.ActivityFeedService as Proto
import com.flipcash.services.internal.network.api.ActivityFeedApi
import com.flipcash.services.models.ActivityFeedType
import com.flipcash.services.models.GetActivityFeedMessagesError
import com.flipcash.services.models.QueryOptions
import com.getcode.ed25519kmp.Ed25519
import io.grpc.Status
import io.grpc.StatusException
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * What the Access Key hold reads from a failed page: the error the paged call hands back has to
 * carry the server's status, or a dead cursor can't be told from a dropped channel.
 */
class ActivityFeedServicePagingTest {

    private val api = mockk<ActivityFeedApi>()
    private val service = ActivityFeedService(api)
    private val owner = mockk<Ed25519.KeyPair>(relaxed = true)
    private val options = QueryOptions(limit = 100, token = List(32) { 1 }, descending = false)

    private suspend fun pageFailingWith(error: Throwable): GetActivityFeedMessagesError {
        coEvery { api.getNotificationsPage(any(), any(), any()) } throws error
        val failure = service.getNotificationsPage(owner, ActivityFeedType.TransactionHistory, options).exceptionOrNull()
        return assertIs<GetActivityFeedMessagesError>(failure)
    }

    @Test
    fun `a page the server fails with INTERNAL rejects the paging token`() = runTest {
        // How the server answers a token naming a notification it dropped (iOS 224aaf013).
        assertTrue(pageFailingWith(StatusException(Status.INTERNAL)).rejectsPagingToken)
    }

    @Test
    fun `a page the server refuses rejects the paging token`() = runTest {
        assertTrue(pageFailingWith(StatusException(Status.NOT_FOUND)).rejectsPagingToken)
    }

    @Test
    fun `a page that never reached the server does not reject the paging token`() = runTest {
        for (status in listOf(Status.UNAVAILABLE, Status.DEADLINE_EXCEEDED, Status.CANCELLED)) {
            assertFalse(pageFailingWith(StatusException(status)).rejectsPagingToken, "$status")
        }
    }

    @Test
    fun `a page the server answered DENIED does not reject the paging token`() = runTest {
        coEvery { api.getNotificationsPage(any(), any(), any()) } returns
            Proto.GetPagedNotificationsResponse.newBuilder()
                .setResult(Proto.GetPagedNotificationsResponse.Result.DENIED)
                .build()
        val failure = service.getNotificationsPage(owner, ActivityFeedType.TransactionHistory, options).exceptionOrNull()
        assertFalse(assertIs<GetActivityFeedMessagesError>(failure).rejectsPagingToken)
    }
}
