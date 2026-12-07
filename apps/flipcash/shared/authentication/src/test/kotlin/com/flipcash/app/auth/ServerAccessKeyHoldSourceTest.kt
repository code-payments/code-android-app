package com.flipcash.app.auth

import com.flipcash.app.auth.ServerAccessKeyHoldSource.RequestRecord
import com.flipcash.app.core.backup.AccessKeyFunding
import com.flipcash.app.core.backup.AccessKeyFunding.FeedKind
import com.flipcash.app.core.backup.AccessKeyFunding.FeedState
import com.flipcash.app.core.backup.AccessKeyFunding.IntentStatus
import com.flipcash.app.core.backup.AccessKeyFunding.RequestState
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.models.GetActivityFeedMessagesError
import com.flipcash.services.models.GetPaymentIntentIdError
import com.flipcash.services.models.GetPaymentRequestError
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.NotificationState
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.getcode.opencode.model.core.ID
import com.getcode.utils.base58
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ServerAccessKeyHoldSourceTest {

    private val owner = "owner"
    private val requestHex = "0a0b0c"

    private var signedIn: String? = owner
    private val feedCalls = mutableListOf<QueryOptions>()
    private var feed: (QueryOptions) -> Result<List<ActivityFeedNotification>> = { Result.success(emptyList()) }
    private var intent: Result<*> = Result.success(Unit)
    private var request: Result<RequestRecord> = Result.success(RequestRecord(PaymentRequestStatus.Open, callerPaid = false))
    private var requestCalls = 0
    private var quarks: Result<List<Long>> = Result.success(emptyList())
    private var treatAsFunded = false

    private fun source() = ServerAccessKeyHoldSource(
        signedInOwner = { signedIn },
        queryFeed = { options -> feedCalls += options; feed(options) },
        intentStatus = { intent },
        requestStatus = { requestCalls++; request },
        primaryHoldings = { quarks.map { list -> list.map { "mint" to it } } },
        treatAsFunded = { treatAsFunded },
    )

    private fun id(vararg bytes: Int): ID = bytes.map { it.toByte() }

    private fun notification(
        id: ID,
        metadata: NotificationMetadata? = NotificationMetadata.ReceivedCrypto(),
        state: NotificationState = NotificationState.COMPLETED,
        seconds: Long = 1_000,
    ) = ActivityFeedNotification(
        id = id,
        text = "",
        amount = null,
        timestamp = Instant.fromEpochSeconds(seconds),
        state = state,
        metadata = metadata,
    )

    // Item 4: the check reads raw quarks, so a holding worth less than a cent still counts.

    @Test
    fun `item 4 - one raw quark counts as funded`() = runTest {
        quarks = Result.success(listOf(0L, 1L))
        val balances = source().balances(owner)
        assertEquals(listOf(0uL, 1uL), balances!!.map { it.quarks })
        assertTrue(AccessKeyFunding.isFunded(balances.map { it.quarks }))
    }

    @Test
    fun `item 4 - empty accounts are not funded`() = runTest {
        quarks = Result.success(listOf(0L, 0L))
        assertFalse(AccessKeyFunding.isFunded(source().balances(owner)!!.map { it.quarks }))
    }

    @Test
    fun `item 4 - a failed balance fetch is null, never a cached answer`() = runTest {
        quarks = Result.failure(IllegalStateException("offline"))
        assertNull(source().balances(owner))
    }

    @Test
    fun `the funded flag adds one quark only when the fetch succeeds`() = runTest {
        treatAsFunded = true
        quarks = Result.success(listOf(0L))
        assertTrue(AccessKeyFunding.isFunded(source().balances(owner)!!.map { it.quarks }))

        quarks = Result.failure(IllegalStateException("offline"))
        assertNull(source().balances(owner))
    }

    @Test
    fun `every call fails for an account that is not signed in`() = runTest {
        signedIn = "other"
        quarks = Result.success(listOf(5L))
        feed = { Result.success(listOf(notification(id(1)))) }
        val source = source()

        assertNull(source.balances(owner))
        assertNull(source.feedCursor(owner))
        assertNull(source.feedSince(owner, null))
        assertEquals(com.flipcash.app.core.backup.RequestFacts.Unknown, source.requestFacts(owner, requestHex))
        assertTrue(feedCalls.isEmpty())
    }

    @Test
    fun `an answer that lands after the account switched is dropped`() = runTest {
        quarks = Result.success(listOf(5L))
        val source = ServerAccessKeyHoldSource(
            signedInOwner = { signedIn },
            queryFeed = { Result.success(emptyList()) },
            intentStatus = { intent },
            requestStatus = { request },
            primaryHoldings = { signedIn = "other"; quarks.map { list -> list.map { "mint" to it } } },
            treatAsFunded = { false },
        )
        assertNull(source.balances(owner))
    }

    // Request facts (spec 3: paid, not paid).

    @Test
    fun `already paid settles the request without fetching it`() = runTest {
        intent = Result.failure<Unit>(GetPaymentIntentIdError.AlreadyPaid())
        val facts = source().requestFacts(owner, requestHex)
        assertEquals(IntentStatus.AlreadyPaid, facts.intentStatus)
        assertEquals(0, requestCalls)
    }

    @Test
    fun `an open request reports its payer record`() = runTest {
        request = Result.success(RequestRecord(PaymentRequestStatus.Open, callerPaid = true))
        val facts = source().requestFacts(owner, requestHex)
        assertEquals(IntentStatus.Ok, facts.intentStatus)
        assertTrue(facts.payerRecordPaid)
        assertEquals(RequestState.Open, facts.requestState)
    }

    @Test
    fun `a request the server no longer returns is missing`() {
        val facts = ServerAccessKeyHoldSource.requestFacts(
            intent = Result.failure<Unit>(GetPaymentIntentIdError.NotOpen()),
            request = Result.failure(GetPaymentRequestError.NotFound()),
        )
        assertEquals(RequestState.Missing, facts.requestState)
        assertNull(facts.intentStatus)
    }

    @Test
    fun `failed calls leave the request unknown`() {
        val facts = ServerAccessKeyHoldSource.requestFacts(
            intent = Result.failure<Unit>(GetPaymentIntentIdError.Other()),
            request = Result.failure(GetPaymentRequestError.Other()),
        )
        assertEquals(com.flipcash.app.core.backup.RequestFacts.Unknown, facts)
    }

    @Test
    fun `an expired request maps to expired`() {
        val facts = ServerAccessKeyHoldSource.requestFacts(
            intent = Result.failure<Unit>(GetPaymentIntentIdError.NotOpen()),
            request = Result.success(RequestRecord(PaymentRequestStatus.Expired, callerPaid = false)),
        )
        assertEquals(RequestState.Expired, facts.requestState)
    }

    @Test
    fun `a request id that is not hex is unknown`() = runTest {
        assertEquals(com.flipcash.app.core.backup.RequestFacts.Unknown, source().requestFacts(owner, "not hex"))
    }

    // Feed (spec 4.1).

    @Test
    fun `the cursor is the newest notification id`() = runTest {
        feed = { Result.success(listOf(notification(id(9, 9)))) }
        assertEquals(id(9, 9).base58, source().feedCursor(owner))
        assertEquals(QueryOptions(limit = 1, descending = true), feedCalls.single())
    }

    @Test
    fun `the feed after a known cursor pages forward and skips the cursor itself`() = runTest {
        val cursor = id(1)
        val firstPage = listOf(notification(cursor)) + (2..ServerAccessKeyHoldSource.PAGE_SIZE).map { notification(id(it)) }
        val secondPage = listOf(notification(id(200), NotificationMetadata.DepositedCrypto, NotificationState.PENDING))
        feed = { options -> Result.success(if (options.token == cursor) firstPage else secondPage) }

        val page = source().feedSince(owner, cursor.base58)!!

        assertTrue(page.cursorKnown)
        assertEquals(ServerAccessKeyHoldSource.PAGE_SIZE, page.items.size)
        assertTrue(page.items.all { it.afterCursor })
        assertEquals(FeedKind.DepositedCrypto, page.items.last().kind)
        assertEquals(FeedState.Pending, page.items.last().state)
        assertEquals(listOf(cursor, firstPage.last().id), feedCalls.map { it.token })
        assertTrue(feedCalls.none { it.descending })
    }

    @Test
    fun `a feed read that stops at the page cap is truncated`() = runTest {
        val cursor = id(0)
        var next = 1
        feed = {
            Result.success(List(ServerAccessKeyHoldSource.PAGE_SIZE) { notification(id(next / 256, next++ % 256)) })
        }

        val page = source().feedSince(owner, cursor.base58)!!

        assertEquals(ServerAccessKeyHoldSource.MAX_PAGES, feedCalls.size)
        assertTrue(page.isTruncated)
    }

    @Test
    fun `a feed read that reaches a short page is not truncated`() = runTest {
        val cursor = id(1)
        val firstPage = listOf(notification(cursor)) + (2..ServerAccessKeyHoldSource.PAGE_SIZE).map { notification(id(it)) }
        feed = { options -> Result.success(if (options.token == cursor) firstPage else emptyList()) }

        val page = source().feedSince(owner, cursor.base58)!!

        assertFalse(page.isTruncated)
    }

    /** The feed's answer for a status the server sent, as the paged feed service wraps it. */
    private fun answered(code: Status.Code) = GetActivityFeedMessagesError.Other(cause = StatusException(code.toStatus()))

    /** The latest page, by timestamp, that a dead cursor falls back to. */
    private val latest = listOf(notification(id(3), NotificationMetadata.BoughtToken, seconds = 42))

    @Test
    fun `a cursor the server no longer has reads the latest page by timestamp`() = runTest {
        val cursor = id(1)
        feed = { options ->
            if (options.token != null) Result.failure(answered(Status.Code.NOT_FOUND))
            else Result.success(latest)
        }

        val page = source().feedSince(owner, cursor.base58)!!

        assertFalse(page.cursorKnown)
        val item = page.items.single()
        assertEquals(FeedKind.BoughtCrypto, item.kind)
        assertEquals(42, item.timestampSeconds)
        assertFalse(item.afterCursor)
    }

    @Test
    fun `every refusal of the cursor reads the latest page`() = runTest {
        val refusals = listOf(
            Status.Code.INVALID_ARGUMENT, Status.Code.NOT_FOUND, Status.Code.ALREADY_EXISTS, Status.Code.PERMISSION_DENIED,
            Status.Code.FAILED_PRECONDITION, Status.Code.OUT_OF_RANGE, Status.Code.UNIMPLEMENTED, Status.Code.UNAUTHENTICATED,
        )
        for (code in refusals) {
            feed = { options -> if (options.token != null) Result.failure(answered(code)) else Result.success(latest) }
            assertEquals(false, source().feedSince(owner, id(1).base58)?.cursorKnown, "$code")
        }
    }

    @Test
    fun `a cursor the server fails with INTERNAL reads the latest page`() = runTest {
        // The server fails a token naming a notification it dropped with INTERNAL rather than ignoring it.
        feed = { options -> if (options.token != null) Result.failure(answered(Status.Code.INTERNAL)) else Result.success(latest) }

        val page = source().feedSince(owner, id(1).base58)

        assertEquals(false, page?.cursorKnown)
        assertEquals(42, page?.items?.single()?.timestampSeconds)
    }

    @Test
    fun `a feed read the server never answered leaves the check owed`() = runTest {
        // No answer, or one that says nothing about the cursor: the server may still have it.
        val unanswered = listOf(
            answered(Status.Code.DEADLINE_EXCEEDED),
            answered(Status.Code.UNAVAILABLE),
            answered(Status.Code.CANCELLED),
            answered(Status.Code.UNKNOWN),
            answered(Status.Code.RESOURCE_EXHAUSTED),
            GetActivityFeedMessagesError.Other(cause = java.io.IOException("offline")),
            GetActivityFeedMessagesError.Other(cause = RuntimeException("wrapped", StatusException(Status.UNAVAILABLE))),
            GetActivityFeedMessagesError.Other(),
            GetActivityFeedMessagesError.Denied(),
            GetActivityFeedMessagesError.Unrecognized(),
        )
        for (error in unanswered) {
            feedCalls.clear()
            feed = { options -> if (options.token != null) Result.failure(error) else Result.success(latest) }
            assertNull(source().feedSince(owner, id(1).base58), "$error ${error.cause}")
            assertTrue(feedCalls.none { it.token == null }, "$error ${error.cause} read the latest page")
        }
    }

    @Test
    fun `a refusal after the first page leaves the check owed`() = runTest {
        val cursor = id(1)
        val firstPage = (2..ServerAccessKeyHoldSource.PAGE_SIZE + 1).map { notification(id(it)) }
        feed = { options ->
            when (options.token) {
                cursor -> Result.success(firstPage)
                null -> Result.success(latest)
                else -> Result.failure(answered(Status.Code.NOT_FOUND))
            }
        }

        assertNull(source().feedSince(owner, cursor.base58))
    }

    @Test
    fun `a refused cursor whose latest page fails leaves the check owed`() = runTest {
        feed = { options ->
            if (options.token != null) Result.failure(answered(Status.Code.NOT_FOUND))
            else Result.failure(answered(Status.Code.UNAVAILABLE))
        }

        assertNull(source().feedSince(owner, id(1).base58))
    }

    @Test
    fun `a feed read cut off at any page answers nothing`() = runTest {
        val cursor = id(1)
        val fullPage = Result.success((2..ServerAccessKeyHoldSource.PAGE_SIZE + 1).map { notification(id(it)) })
        val refused = Result.failure<List<ActivityFeedNotification>>(answered(Status.Code.NOT_FOUND))
        // Each case answers the reads before its last one, which never answers.
        val cases = mapOf<String, suspend (QueryOptions) -> Result<List<ActivityFeedNotification>>>(
            "the first page" to { awaitCancellation() },
            "a later page" to { if (it.token == cursor) fullPage else awaitCancellation() },
            "the latest page after a refusal" to { if (it.token != null) refused else awaitCancellation() },
        )
        for ((name, read) in cases) {
            val source = ServerAccessKeyHoldSource(
                signedInOwner = { signedIn },
                queryFeed = read,
                intentStatus = { intent },
                requestStatus = { request },
                primaryHoldings = { quarks.map { list -> list.map { "mint" to it } } },
                treatAsFunded = { false },
            )
            assertNull(withTimeoutOrNull(15.seconds) { source.feedSince(owner, cursor.base58) }, "$name answered")
        }
    }

    @Test
    fun `a failed feed fetch is null`() = runTest {
        feed = { Result.failure(GetActivityFeedMessagesError.Other()) }
        assertNull(source().feedSince(owner, id(1).base58))
        assertNull(source().feedSince(owner, null))
    }

    @Test
    fun `no cursor reads the latest page`() = runTest {
        feed = { Result.success(listOf(notification(id(4), metadata = null))) }
        val page = source().feedSince(owner, null)!!
        assertFalse(page.cursorKnown)
        assertEquals(FeedKind.Other, page.items.single().kind)
    }
}
