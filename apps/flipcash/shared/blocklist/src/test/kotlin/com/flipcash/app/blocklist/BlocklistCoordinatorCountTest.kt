package com.flipcash.app.blocklist

import app.cash.turbine.test
import com.flipcash.app.persistence.sources.BlockedUserDataSource
import com.flipcash.services.controllers.BlocklistController
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.BlockedUser
import com.flipcash.services.models.BlocklistPage
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.user.AuthState
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class BlocklistCoordinatorCountTest {

    private val alice: List<Byte> = listOf(1)
    private val bob: List<Byte> = listOf(2)
    private val accountA: List<Byte> = listOf(10, 10)
    private val accountB: List<Byte> = listOf(20, 20)

    private val userState = MutableStateFlow(UserManager.State(authState = AuthState.Ready, accountId = accountA))
    private val userManager = mockk<UserManager> {
        every { state } returns userState
        every { accountId } answers { userState.value.accountId }
    }
    private val blocklistController = mockk<BlocklistController>()
    private val profileController = mockk<ProfileController>()
    private val dataSource = mockk<BlockedUserDataSource>()
    private val chatCoordinator = mockk<ChatCoordinator>(relaxed = true) {
        coEvery { generateChatId(any()) } returns Result.failure(IllegalStateException())
    }

    private val coordinator = BlocklistCoordinator(
        blocklistController = blocklistController,
        profileController = profileController,
        dataSource = dataSource,
        chatCoordinator = chatCoordinator,
        userManager = userManager,
    )

    private fun ids(vararg n: Int) = n.map { listOf(it.toByte()) }
    private fun page(users: List<List<Byte>>, token: PagingToken?, hasMore: Boolean) =
        Result.success(BlocklistPage(users.map { BlockedUser(it, Instant.fromEpochSeconds(1)) }, token, hasMore))

    // Kotlin forbids a vararg of the inline Result class, so the pages arrive boxed.
    @Suppress("UNCHECKED_CAST")
    private fun pages(vararg results: Any) {
        coEvery { blocklistController.getBlocklist(any()) } returnsMany results.map { it as Result<BlocklistPage> }
    }

    @Test
    fun `an empty first page with no more is a verified zero`() = runTest {
        pages(page(emptyList(), token = null, hasMore = false))
        assertEquals(0, coordinator.countBlocked(accountA).getOrThrow())
    }

    @Test
    fun `pages are summed until the server says there is no more`() = runTest {
        pages(
            page(ids(1, 2), token = listOf(7), hasMore = true),
            page(ids(3), token = listOf(8), hasMore = true),
            page(ids(4, 5), token = null, hasMore = false),
        )
        assertEquals(5, coordinator.countBlocked(accountA).getOrThrow())
        coVerify(exactly = 1) { blocklistController.getBlocklist(QueryOptions(limit = 100, token = null)) }
        coVerify(exactly = 1) { blocklistController.getBlocklist(QueryOptions(limit = 100, token = listOf(7))) }
        coVerify(exactly = 1) { blocklistController.getBlocklist(QueryOptions(limit = 100, token = listOf(8))) }
    }

    @Test
    fun `a full page that says no more is complete, not inferred from its size`() = runTest {
        pages(page(ids(*IntArray(100) { it }), token = listOf(7), hasMore = false))
        assertEquals(100, coordinator.countBlocked(accountA).getOrThrow())
        coVerify(exactly = 1) { blocklistController.getBlocklist(any()) }
    }

    @Test
    fun `an id repeated across pages counts once`() = runTest {
        pages(
            page(listOf(alice, bob), token = listOf(7), hasMore = true),
            page(listOf(bob), token = null, hasMore = false),
        )
        assertEquals(2, coordinator.countBlocked(accountA).getOrThrow())
    }

    @Test
    fun `a failed later page fails the count instead of returning the partial total`() = runTest {
        pages(page(ids(1, 2), token = listOf(7), hasMore = true), Result.failure<BlocklistPage>(IllegalStateException("offline")))
        assertTrue(coordinator.countBlocked(accountA).isFailure)
    }

    @Test
    fun `more pages with no token fails`() = runTest {
        pages(page(ids(1), token = null, hasMore = true))
        assertTrue(coordinator.countBlocked(accountA).isFailure)
        pages(page(ids(1), token = emptyList(), hasMore = true))
        assertTrue(coordinator.countBlocked(accountA).isFailure)
    }

    @Test
    fun `a repeated token fails instead of looping`() = runTest {
        pages(
            page(ids(1), token = listOf(7), hasMore = true),
            page(ids(2), token = listOf(8), hasMore = true),
            page(ids(3), token = listOf(7), hasMore = true),
        )
        assertTrue(coordinator.countBlocked(accountA).isFailure)
        coVerify(exactly = 3) { blocklistController.getBlocklist(any()) }
    }

    @Test
    fun `a server that never ends stops at the page cap and fails`() = runTest {
        var n = 0
        coEvery { blocklistController.getBlocklist(any()) } answers {
            n++
            page(emptyList(), token = listOf((n shr 8).toByte(), n.toByte()), hasMore = true)
        }
        assertTrue(coordinator.countBlocked(accountA).isFailure)
        assertEquals(BlocklistCoordinator.MAX_COUNT_PAGES, n)
    }

    @Test
    fun `an account switch between pages fails the count`() = runTest {
        coEvery { blocklistController.getBlocklist(QueryOptions(limit = 100, token = null)) } answers {
            page(ids(1), token = listOf(7), hasMore = true)
        }
        coEvery { blocklistController.getBlocklist(QueryOptions(limit = 100, token = listOf(7))) } answers {
            userState.update { it.copy(accountId = accountB) }
            page(ids(2), token = null, hasMore = false)
        }
        assertTrue(coordinator.countBlocked(accountA).isFailure)
    }

    @Test
    fun `counting reads only ids, with no profile loads or cache writes`() = runTest {
        pages(page(ids(1), token = listOf(7), hasMore = true), page(ids(2), token = null, hasMore = false))
        coordinator.countBlocked(accountA)
        confirmVerified(profileController, dataSource)
    }

    @Test
    fun `cancelling a count in flight cancels it`() = runTest {
        val gate = CompletableDeferred<Result<BlocklistPage>>()
        coEvery { blocklistController.getBlocklist(any()) } coAnswers { gate.await() }
        val count = async { coordinator.countBlocked(accountA) }
        runCurrent()
        count.cancel()
        runCurrent()
        assertTrue(count.isCancelled)
    }

    @Test
    fun `the count shows nothing while loading, then the total`() = runTest {
        val gate = CompletableDeferred<Result<BlocklistPage>>()
        coEvery { blocklistController.getBlocklist(any()) } coAnswers { gate.await() }
        coordinator.observeBlockedCount().test {
            assertNull(awaitItem())
            gate.complete(page(ids(1, 2, 3), token = null, hasMore = false))
            assertEquals(3, awaitItem())
        }
    }

    @Test
    fun `a failed count shows nothing`() = runTest {
        pages(Result.failure<BlocklistPage>(IllegalStateException("offline")))
        coordinator.observeBlockedCount().test {
            assertNull(awaitItem())
            expectNoEvents()
        }
    }

    @Test
    fun `signed out shows nothing and makes no call`() = runTest {
        userState.value = UserManager.State(authState = AuthState.LoggedOut, accountId = accountA)
        coordinator.observeBlockedCount().test {
            assertNull(awaitItem())
            expectNoEvents()
        }
        coVerify(exactly = 0) { blocklistController.getBlocklist(any()) }
    }

    @Test
    fun `an unblock blanks the count and recounts`() = runTest {
        coEvery { blocklistController.unblockUser(alice) } returns Result.success(Unit)
        coEvery { dataSource.delete(alice) } returns Unit
        pages(page(listOf(alice, bob), token = null, hasMore = false), page(listOf(bob), token = null, hasMore = false))
        coordinator.observeBlockedCount().test {
            assertNull(awaitItem())
            assertEquals(2, awaitItem())
            coordinator.unblock(alice)
            assertNull(awaitItem())
            assertEquals(1, awaitItem())
        }
    }

    @Test
    fun `a change while a count runs drops that count`() = runTest {
        val first = CompletableDeferred<Result<BlocklistPage>>()
        coEvery { blocklistController.unblockUser(alice) } returns Result.success(Unit)
        coEvery { dataSource.delete(alice) } returns Unit
        coEvery { blocklistController.getBlocklist(any()) } coAnswers { first.await() } andThen
            page(listOf(bob), token = null, hasMore = false)
        coordinator.observeBlockedCount().test {
            assertNull(awaitItem())
            coordinator.unblock(alice)
            // The stale count resolves after the change, and is never shown.
            first.complete(page(listOf(alice, bob), token = null, hasMore = false))
            assertEquals(1, awaitItem())
        }
    }

    @Test
    fun `switching accounts blanks the count and counts the new account`() = runTest {
        coEvery { blocklistController.getBlocklist(any()) } answers {
            if (userState.value.accountId == accountA) page(ids(1, 2), token = null, hasMore = false)
            else page(ids(1), token = null, hasMore = false)
        }
        coordinator.observeBlockedCount().test {
            assertNull(awaitItem())
            assertEquals(2, awaitItem())
            userState.update { it.copy(accountId = accountB) }
            assertNull(awaitItem())
            assertEquals(1, awaitItem())
        }
    }
}
