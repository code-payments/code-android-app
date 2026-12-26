package com.flipcash.shared.transactionhistory

import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageState
import com.flipcash.app.core.feed.SwapState
import com.flipcash.app.core.feed.SwappedCryptoMetadata
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.user.UserManager
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.solana.keys.PublicKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * A withdrawal whose swap has not settled stays in the feed as a completed entry, so the pending
 * check has to ask for it by its settlement. Each case seeds the cache with one kind of withdrawal
 * and reads which ids go out in the single by-id request.
 */
class WithdrawalRefreshTest {

    private val asked = mutableListOf<List<ID>>()
    private var served: Result<List<ActivityFeedNotification>> = Result.success(emptyList())

    private val dataSource = mockk<com.flipcash.app.persistence.sources.MessageDataSource>(relaxed = true)
    private val controller = mockk<com.flipcash.services.controllers.ActivityFeedController> {
        coEvery { getNotificationsById(any()) } coAnswers {
            asked += firstArg<List<ID>>()
            served
        }
    }

    private val coordinator = ActivityFeedCoordinator(
        activityFeedController = controller,
        dataSource = dataSource,
        mapper = mockk(relaxed = true),
        userManager = mockk { every { state } returns MutableStateFlow(UserManager.State()) },
        tokenProvider = mockk(relaxed = true),
        transactionItemMapper = mockk(relaxed = true),
        transactionDetailsMapper = mockk(relaxed = true),
        userProfiles = mockk(relaxed = true),
        profileController = mockk(relaxed = true),
        chats = mockk(relaxed = true),
    )

    private val amount = LocalFiat(
        usdf = Fiat(20.0, CurrencyCode.USD),
        nativeAmount = Fiat(20.0, CurrencyCode.USD),
    )

    private fun swap(state: SwapState) = SwappedCryptoMetadata(
        from = amount,
        toMint = PublicKey.fromBase58("11111111111111111111111111111111"),
        toAmount = null,
        fee = Fiat(0.5, CurrencyCode.USD),
        swapState = state,
    )

    private fun entry(id: Byte, metadata: MessageMetadata, state: MessageState = MessageState.COMPLETED) =
        ActivityFeedMessage(
            id = listOf(id),
            text = "Withdrew",
            amount = amount,
            timestamp = Instant.fromEpochSeconds(1700000000L),
            state = state,
            metadata = metadata,
        )

    private fun seed(pending: List<ActivityFeedMessage>, withdrawals: List<ActivityFeedMessage>) {
        coEvery { dataSource.query(match { it.startsWith("state = 'PENDING'") }) } returns pending
        coEvery { dataSource.query(match { it.contains("WithdrewCrypto") }) } returns withdrawals
    }

    @Test
    fun `a completed withdrawal with a pending swap is asked about`() = runTest {
        seed(
            pending = emptyList(),
            withdrawals = listOf(entry(1, MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING)))),
        )

        coordinator.checkPendingMessagesForUpdates()

        assertEquals(listOf(listOf(listOf<Byte>(1))), asked)
    }

    @Test
    fun `settled, failed, unreadable and legacy withdrawals are not asked about again`() = runTest {
        seed(
            pending = emptyList(),
            withdrawals = listOf(
                entry(1, MessageMetadata.WithdrewCrypto(swap(SwapState.SUCCEEDED))),
                entry(2, MessageMetadata.WithdrewCrypto(swap(SwapState.FAILED))),
                entry(3, MessageMetadata.WithdrewCrypto(swap(SwapState.UNKNOWN))),
                entry(4, MessageMetadata.WithdrewCrypto()),
            ),
        )

        coordinator.checkPendingMessagesForUpdates()

        // Nothing is pending, so no request goes out.
        assertEquals(emptyList<List<ID>>(), asked)
    }

    @Test
    fun `a pending entry and a settling withdrawal share one request`() = runTest {
        seed(
            pending = listOf(entry(9, MessageMetadata.Unknown, MessageState.PENDING)),
            withdrawals = listOf(entry(1, MessageMetadata.WithdrewCrypto(swap(SwapState.PENDING)))),
        )

        coordinator.checkPendingMessagesForUpdates()

        assertEquals(listOf(listOf(listOf<Byte>(9), listOf<Byte>(1))), asked)
    }

    @Test
    fun `refreshEntry reads exactly the one entry`() = runTest {
        coordinator.refreshEntry(listOf<Byte>(7))

        assertEquals(listOf(listOf(listOf<Byte>(7))), asked)
    }

    @Test
    fun `refreshEntry writes what the server returned to the data source`() = runTest {
        val fetched = listOf(mockk<ActivityFeedNotification>())
        served = Result.success(fetched)

        val result = coordinator.refreshEntry(listOf<Byte>(7))

        assertTrue(result.isSuccess)
        coVerify(exactly = 1) { dataSource.upsert(fetched) }
    }

    @Test
    fun `a failed read writes nothing and reports the failure`() = runTest {
        served = Result.failure(IllegalStateException("offline"))

        val result = coordinator.refreshEntry(listOf<Byte>(7))

        assertTrue(result.isFailure)
        coVerify(exactly = 0) { dataSource.upsert(any<List<ActivityFeedNotification>>()) }
    }
}
