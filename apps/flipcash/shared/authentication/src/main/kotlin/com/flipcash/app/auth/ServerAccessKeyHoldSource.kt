package com.flipcash.app.auth

import com.flipcash.app.core.backup.AccessKeyFunding.FeedItem
import com.flipcash.app.core.backup.AccessKeyFunding.FeedKind
import com.flipcash.app.core.backup.AccessKeyFunding.FeedState
import com.flipcash.app.core.backup.AccessKeyFunding.Holding
import com.flipcash.app.core.backup.AccessKeyFunding.IntentStatus
import com.flipcash.app.core.backup.AccessKeyFunding.RequestState
import com.flipcash.app.core.backup.AccessKeyHoldSource
import com.flipcash.app.core.backup.FeedPage
import com.flipcash.app.core.backup.RequestFacts
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.services.controllers.ActivityFeedController
import com.flipcash.services.controllers.PaymentRequestController
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.models.ActivityFeedType
import com.flipcash.services.models.GetActivityFeedMessagesError
import com.flipcash.services.models.GetPaymentIntentIdError
import com.flipcash.services.models.GetPaymentRequestError
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.NotificationState
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.paymentrequest.PaymentRequestStatus
import com.flipcash.services.user.UserManager
import com.getcode.opencode.controllers.TokenController
import com.getcode.opencode.model.core.ID
import com.getcode.solana.keys.base58
import com.getcode.utils.base58
import com.getcode.utils.decodeBase58
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock

/**
 * Answers the Access Key hold's server questions (spec, "Pass-through payments") from the activity
 * feed, the payment request and the account's primary token accounts. Every answer is for the
 * signed-in account only: asked about any other, it fails.
 *
 * Request ids are the hex the pending top-up store keys them by; feed cursors are notification ids
 * in base58.
 */
@Singleton
class ServerAccessKeyHoldSource internal constructor(
    private val signedInOwner: () -> String?,
    private val queryFeed: suspend (QueryOptions) -> Result<List<ActivityFeedNotification>>,
    private val intentStatus: suspend (ID) -> Result<*>,
    private val requestStatus: suspend (ID) -> Result<RequestRecord>,
    private val primaryHoldings: suspend () -> Result<List<Pair<String, Long>>>,
    private val treatAsFunded: () -> Boolean,
) : AccessKeyHoldSource {

    @Inject
    constructor(
        userManager: UserManager,
        feed: ActivityFeedController,
        requests: PaymentRequestController,
        tokens: TokenController,
        flags: FeatureFlagController,
    ) : this(
        signedInOwner = { userManager.accountId?.base58 },
        queryFeed = { feed.queryNotificationsFor(ActivityFeedType.TransactionHistory, it) },
        intentStatus = { requests.getPaymentIntentId(it) },
        requestStatus = { id ->
            requests.getPaymentRequest(id).map { details ->
                RequestRecord(
                    status = details.paymentRequest.resolvedStatus(Clock.System.now()),
                    callerPaid = details.callerPayer?.isPaid == true,
                )
            }
        },
        primaryHoldings = {
            val cluster = userManager.accountCluster
            if (cluster == null) Result.failure(IllegalStateException("No account cluster"))
            else tokens.fetchPrimaryAccounts(cluster).map { accounts -> accounts.map { it.mint.base58() to it.balance } }
        },
        treatAsFunded = { flags.observe(FeatureFlag.TreatAccessKeyBackupAsFunded).value },
    )

    /** What the request fetch says: its status as of now, and whether the caller's payer record is paid. */
    internal data class RequestRecord(val status: PaymentRequestStatus, val callerPaid: Boolean)

    private fun signedIn(owner: String) = signedInOwner() == owner

    override suspend fun feedCursor(owner: String): String? {
        if (!signedIn(owner)) return null
        val newest = queryFeed(QueryOptions(limit = 1, descending = true)).getOrNull() ?: return null
        if (!signedIn(owner)) return null
        return newest.firstOrNull()?.id?.base58
    }

    @OptIn(ExperimentalStdlibApi::class)
    override suspend fun requestFacts(owner: String, requestId: String): RequestFacts {
        if (!signedIn(owner)) return RequestFacts.Unknown
        val id = runCatching { requestId.hexToByteArray().toList() }.getOrNull() ?: return RequestFacts.Unknown
        val intent = intentStatus(id)
        val request = if (intent.exceptionOrNull() is GetPaymentIntentIdError.AlreadyPaid) null else requestStatus(id)
        if (!signedIn(owner)) return RequestFacts.Unknown
        return requestFacts(intent, request)
    }

    override suspend fun feedSince(owner: String, cursor: String?): FeedPage? {
        if (!signedIn(owner)) return null
        val cursorId = cursor?.let { runCatching { it.decodeBase58().toList() }.getOrNull() }
        val page = if (cursorId == null) {
            latestPage()
        } else {
            when (val after = itemsAfter(cursorId)) {
                is FeedRead.Items -> FeedPage(cursorKnown = true, items = after.items, isTruncated = after.isTruncated)
                FeedRead.CursorUnknown -> latestPage()
                FeedRead.Failed -> null
            }
        }
        return page?.takeIf { signedIn(owner) }
    }

    override suspend fun balances(owner: String): List<Holding>? {
        if (!signedIn(owner)) return null
        val held = primaryHoldings().getOrNull() ?: return null
        if (!signedIn(owner)) return null
        val holdings = held.map { (mint, balance) -> Holding(mint, rawQuarks(balance)) }
        // The debug flag stands in for one quark; the fetch still has to succeed.
        return if (treatAsFunded()) holdings + Holding(DEBUG_MINT, 1uL) else holdings
    }

    private sealed interface FeedRead {
        data class Items(val items: List<FeedItem>, val isTruncated: Boolean = false) : FeedRead
        data object CursorUnknown : FeedRead
        data object Failed : FeedRead
    }

    /**
     * Pages forward from [cursorId] until a short page, so nothing after it is missed. The feed
     * answers no has-more flag or next cursor (`GetPagedNotificationsResponse` carries only the
     * notifications), so a page shorter than [PAGE_SIZE] is the only sign of the end.
     */
    private suspend fun itemsAfter(cursorId: ID): FeedRead {
        val items = mutableListOf<FeedItem>()
        var token = cursorId
        repeat(MAX_PAGES) { pageIndex ->
            val result = queryFeed(QueryOptions(limit = PAGE_SIZE, token = token, descending = false))
            val page = result.getOrElse { error ->
                // A server that rejects the stored cursor no longer has it (spec 4.1). A later page
                // names an id the server just sent, and an unanswered read says nothing either way.
                return if (pageIndex == 0 && error is GetActivityFeedMessagesError && error.rejectsPagingToken) {
                    FeedRead.CursorUnknown
                } else {
                    FeedRead.Failed
                }
            }
            page.filterNot { it.id == cursorId }.mapTo(items) { feedItem(it, afterCursor = true) }
            if (page.size < PAGE_SIZE) return FeedRead.Items(items)
            token = page.last().id
        }
        // Still full after MAX_PAGES pages: the feed goes on, and the check has to say so.
        return FeedRead.Items(items, isTruncated = true)
    }

    private suspend fun latestPage(): FeedPage? =
        queryFeed(QueryOptions(limit = PAGE_SIZE, descending = true)).getOrNull()
            ?.let { page -> FeedPage(cursorKnown = false, items = page.map { feedItem(it, afterCursor = false) }) }

    internal companion object {
        const val PAGE_SIZE = 100

        /** The mint the debug funded flag's one quark is held under; no real token has it. */
        const val DEBUG_MINT = "debug-treat-as-funded"
        const val MAX_PAGES = 10

        fun rawQuarks(balance: Long): ULong = balance.coerceAtLeast(0).toULong()

        fun feedItem(notification: ActivityFeedNotification, afterCursor: Boolean) = FeedItem(
            kind = when (notification.metadata) {
                is NotificationMetadata.ReceivedCrypto -> FeedKind.ReceivedCrypto
                NotificationMetadata.DepositedCrypto -> FeedKind.DepositedCrypto
                NotificationMetadata.BoughtToken -> FeedKind.BoughtCrypto
                else -> FeedKind.Other
            },
            state = when (notification.state) {
                NotificationState.COMPLETED -> FeedState.Completed
                NotificationState.PENDING -> FeedState.Pending
                NotificationState.UNKNOWN -> FeedState.Unknown
            },
            timestampSeconds = notification.timestamp.epochSeconds,
            afterCursor = afterCursor,
        )

        /**
         * Maps the two request calls to [RequestFacts]. NotFound from either is a request the
         * server no longer returns to the caller (Missing); any other failure leaves it Unknown.
         * [request] is null when the intent call already answered AlreadyPaid.
         */
        fun requestFacts(intent: Result<*>, request: Result<RequestRecord>?): RequestFacts {
            val intentError = intent.exceptionOrNull()
            val intentStatus = when {
                intent.isSuccess -> IntentStatus.Ok
                intentError is GetPaymentIntentIdError.AlreadyPaid -> IntentStatus.AlreadyPaid
                else -> null
            }
            val record = request?.getOrNull()
            val requestState = when {
                record != null -> when (record.status) {
                    PaymentRequestStatus.Open -> RequestState.Open
                    PaymentRequestStatus.Completed -> RequestState.Completed
                    PaymentRequestStatus.Closed -> RequestState.Closed
                    PaymentRequestStatus.Expired -> RequestState.Expired
                    PaymentRequestStatus.Unknown -> RequestState.Unknown
                }
                request?.exceptionOrNull() is GetPaymentRequestError.NotFound -> RequestState.Missing
                intentError is GetPaymentIntentIdError.NotFound -> RequestState.Missing
                else -> RequestState.Unknown
            }
            return RequestFacts(
                intentStatus = intentStatus,
                payerRecordPaid = record?.callerPaid == true,
                requestState = requestState,
            )
        }
    }
}
