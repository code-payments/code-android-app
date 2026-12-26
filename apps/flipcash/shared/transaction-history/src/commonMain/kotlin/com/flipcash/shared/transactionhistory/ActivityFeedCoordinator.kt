package com.flipcash.shared.transactionhistory

import androidx.paging.ExperimentalPagingApi
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.filter
import androidx.paging.map
import com.flipcash.app.core.feed.ActivityFeedMessage
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.MessageDataSource
import com.flipcash.app.persistence.sources.UserProfileDataSource
import com.flipcash.app.persistence.sources.mapper.notifications.MessageEntityToFeedMessageMapper
import com.flipcash.app.persistence.sources.mediator.FeedRemoteMediator
import com.flipcash.services.controllers.ActivityFeedController
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.controllers.ProfileFetchQueue
import com.flipcash.services.models.ActivityFeedNotification
import com.flipcash.services.models.ActivityFeedType
import com.flipcash.services.models.NotificationMetadata
import com.flipcash.services.models.NotificationState
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.user.UserManager
import com.flipcash.shared.transactionhistory.internal.TransactionDetailsMapper
import com.flipcash.shared.transactionhistory.internal.boostedReactionOf
import com.flipcash.shared.transactionhistory.internal.groupChatIdOf
import com.flipcash.shared.transactionhistory.internal.isSplitBoost
import com.flipcash.shared.transactionhistory.internal.TransactionItemMapper
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.providers.TokenMetadataProvider
import com.getcode.solana.keys.Mint
import com.getcode.utils.TraceType
import com.getcode.utils.hexEncodedString
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * How far the activity feed has got in reconciling itself with the server for the signed-in user.
 *
 * Surfaces exist that must distinguish "this account has no activity" from "we haven't looked yet":
 * the local feed is a cache that starts empty on every fresh install and login, so treating an empty
 * cache as an empty account greets an established user with new-user onboarding.
 */
enum class FeedSyncState {
    /** No fetch has completed yet this session — whatever is on screen is cache-only. */
    Unknown,

    /** A fetch succeeded: the local feed reflects the server, and an empty feed really is empty. */
    Synced,

    /** A fetch completed without success. Callers should stop waiting; the poller will retry. */
    Unavailable,
}

@Singleton
class ActivityFeedCoordinator @Inject internal constructor(
    private val activityFeedController: ActivityFeedController,
    private val dataSource: MessageDataSource,
    private val mapper: MessageEntityToFeedMessageMapper,
    private val userManager: UserManager,
    private val tokenProvider: TokenMetadataProvider,
    private val transactionItemMapper: TransactionItemMapper,
    private val transactionDetailsMapper: TransactionDetailsMapper,
    private val userProfiles: UserProfileDataSource,
    private val profileController: ProfileController,
    private val chats: ChatMetadataDataSource,
) {
    private val pagingConfig = PagingConfig(pageSize = 20)

    // App-lifetime scope for caching the recent-transactions pages (see recentTransactions).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Counterparty user-ids (hex) currently being resolved over the network, so concurrent misses
    // for the same user collapse to a single fetch.
    private val resolvingProfiles = ConcurrentHashMap.newKeySet<String>()

    // Gathers the counterparties rows ask for one at a time into one GetProfiles batch.
    private val profileQueue = ProfileFetchQueue(scope, fetch = ::fetchProfiles)

    // Same, for badge mints (see [ensureBadgeToken]).
    private val resolvingMints = ConcurrentHashMap.newKeySet<Mint>()

    /**
     * Token metadata for mints the held-token cache will never carry, memoized for the lifetime of
     * the process.
     *
     * [TokenMetadataProvider.observeTokenCache] only ever holds mints the user has an account for,
     * but a person-shaped row badges the mint it moved in — and a tip commonly arrives in a creator
     * coin the recipient holds nothing of. Without this those rows would sit un-badged forever.
     */
    private val badgeTokens = MutableStateFlow<Map<Mint, Token>>(emptyMap())

    private val _syncState = MutableStateFlow(FeedSyncState.Unknown)

    /**
     * Whether the feed has been reconciled with the server this session. See [FeedSyncState].
     * Maintained by [fetchSinceLatest], which every refresh path funnels through.
     */
    val syncState: StateFlow<FeedSyncState> = _syncState.asStateFlow()

    init {
        // Losing API access ends the sync's validity: the next account starts from Unknown so its
        // wallet waits for a real fetch instead of rendering the previous session's verdict.
        userManager.state
            .map { it.authState.canAccessAuthenticatedApis }
            .distinctUntilChanged()
            .filter { !it }
            .onEach {
                _syncState.value = FeedSyncState.Unknown
                badgeTokens.value = emptyMap()
            }
            .launchIn(scope)
    }

    @OptIn(ExperimentalPagingApi::class, ExperimentalCoroutinesApi::class)
    val messages: Flow<PagingData<ActivityFeedMessage>> = userManager.state
        // Dedupe the auth gate so the Pager is built ONCE. Without distinctUntilChanged, every
        // unrelated userManager.state emission (balance polls, etc.) re-passes the filter and
        // flatMapLatest rebuilds the Pager → a REFRESH loop that constantly resets the list and
        // locks the UI. (Same guard as BlocklistCoordinator.) The previous nested
        // state→flatMapLatest→state→flatMapLatest wrapping doubled the churn; collapsed to one.
        .map { it.authState.canAccessAuthenticatedApis }
        .distinctUntilChanged()
        .filter { it }
        .flatMapLatest {
            Pager(
                config = pagingConfig,
                remoteMediator = FeedRemoteMediator(
                    activityFeedController,
                    dataSource,
                    // Resolve-on-fetch: back-fill counterparty profiles as each page lands.
                    onFetched = { notifications ->
                        ensureProfiles(notifications.mapNotNull { counterpartyOf(it.metadata) })
                    },
                )
            ) {
                dataSource.observe()
            }.flow.map { page -> page.map { entity -> mapper.map(entity) } }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun transactions(mint: Mint): Flow<PagingData<ActivityFeedMessageWithToken>> = messages.map { page ->
            page.filter { message ->
                // Converts span two mints and belong on both token histories (see [involves]).
                message.involves(mint)
            }.map { msg ->
                val result = msg.amount?.mint?.let { tokenProvider.getTokenMetadata(it) }?.getOrNull()
                val destination = convertOf(msg.metadata)?.toMint
                    ?.let { tokenProvider.getTokenMetadata(Mint(it.bytes)) }?.getOrNull()
                ActivityFeedMessageWithToken(msg, result?.token, destination?.token)
            }
        }

    /**
     * The withdrawal row for [item], or null for any other entry. For lists that draw their own
     * layout but must read a withdrawal as every other surface does (see [withdrawalTitle]).
     */
    fun withdrawalRowOf(item: ActivityFeedMessageWithToken): TransactionListItem? =
        if (item.message.metadata is MessageMetadata.WithdrewCrypto) {
            transactionItemMapper.map(item to emptyMap())
        } else {
            null
        }

    /**
     * Presentation-ready recent activity across every token, newest first.
     *
     * Raw message pages are cached in [scope] (so they survive config changes and re-subscription),
     * then combined with the observed profile **and** token caches so each row's avatar, title, and
     * (for deposits/withdrawals) token icon resolve **synchronously from memory** — no per-item I/O
     * in the paging transform. Because the caches are applied *after* [cachedIn], a profile or token
     * landing in cache re-maps the visible rows **without reloading** the list.
     *
     * This is a deliberate replacement for a previous design that called
     * `tokenProvider.getTokenMetadata(mint)` per item *inside* the transform. That path hit the
     * network for any mint the user held no account for (e.g. a tip in a creator coin) — and since
     * such mints are never cached, every page emission re-fetched them, so the wallet feed churned
     * network calls and never settled ("locks up when a tip comes into view"). Resolving tokens
     * cache-only here removes the churn entirely; a not-yet-cached counterparty/token simply resolves
     * later when it lands. An unheld mint the row needs for its avatar badge is fetched exactly once
     * and memoized — see [ensureBadgeToken], which is what keeps that fix from regressing.
     *
     * NB: we intentionally do NOT `.filter` the PagingData — filtering pages makes the presenter keep
     * requesting more pages to fill the viewport (a runaway-load stall). Unresolved rows render with a
     * generic avatar + their server-fallback title instead of being dropped.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun recentTransactions(): Flow<PagingData<TransactionListItem>> =
        messages
            .cachedIn(scope)
            .combine(resolvers) { paging, resolved ->
                paging.map { msg -> resolveRow(msg, resolved) }
            }

    /**
     * Maps one feed message to a presentation row against the observed [profiles] and [tokens]
     * caches, and kicks off resolve-on-miss for whatever the row still needs.
     *
     * Both lookups are pure map reads, so this stays safe inside a paging transform; the fetches it
     * triggers are fire-and-forget and de-duplicated, and when one lands the corresponding cache
     * re-emits and the visible rows re-map in place (no reload).
     */
    private fun resolveRow(
        msg: ActivityFeedMessage,
        resolved: Resolvers,
    ): TransactionListItem {
        val (profiles, tokens, chatNames) = resolved
        val counterparty = counterpartyOf(msg.metadata)
        counterparty
            ?.takeUnless { profiles.containsKey(it.hexEncodedString()) }
            ?.let(::ensureProfile)

        val mint = msg.amount?.mint
        val token = mint?.let { tokens[it] }
        // A row with a counterparty draws that person's face, so the mint only appears as the
        // avatar's badge — worth a fetch even for a mint the user holds nothing of.
        if (counterparty != null && mint != null && token == null) ensureBadgeToken(mint)

        return transactionItemMapper.map(
            ActivityFeedMessageWithToken(
                message = msg,
                token = token,
                toToken = destinationTokenOf(msg.metadata, tokens),
                boostChatName = boostChatNameOf(msg.metadata, chatNames),
                chatName = groupChatIdOf(msg.metadata)?.let { chatNames[chats.chatIdHex(it)] },
                chatPicture = groupChatIdOf(msg.metadata)
                    ?.let { resolved.chatPictures[chats.chatIdHex(it)] },
            ) to profiles
        )
    }

    /**
     * Ensures [badgeTokens] holds metadata for [mint], fetching it once over the network.
     *
     * This is the one place the feed goes to the network for token metadata, and it is deliberately
     * narrow. An earlier design called [TokenMetadataProvider.getTokenMetadata] per item *inside*
     * the paging transform, with no de-duplication and nowhere to put the answer for an unheld mint:
     * every page emission re-fetched the same mints, so the wallet churned network calls and never
     * settled. Here the in-flight set collapses concurrent misses and [badgeTokens] keeps the
     * result, so a mint costs at most one request. A failed fetch leaves the mint unresolved and is
     * retried on a later emission — same policy as [ensureProfile].
     */
    private fun ensureBadgeToken(mint: Mint) {
        if (!resolvingMints.add(mint)) return
        scope.launch {
            try {
                val token = tokenProvider.getTokenMetadata(mint).getOrNull()?.token ?: return@launch
                badgeTokens.update { it + (mint to token) }
            } finally {
                resolvingMints.remove(mint)
            }
        }
    }

    /**
     * Ensures a cached [UserProfile] exists for each of [userIds], a page the feed just fetched,
     * resolving the misses in one [fetchProfiles] batch. A user already being resolved is not asked
     * for again. Fire-and-forget on [scope]; a failed batch or a user the server leaves out is left
     * for the next trigger.
     *
     * Returns the launched job, or null when every id is already being resolved; internal so tests
     * can wait on it.
     */
    internal fun ensureProfiles(userIds: Collection<ID>): Job? {
        val claimed = userIds.distinct().filter { resolvingProfiles.add(it.hexEncodedString()) }
        if (claimed.isEmpty()) return null
        return scope.launch { fetchProfiles(claimed) }
    }

    /**
     * [ensureProfiles] for one row's counterparty. Rows map one at a time inside a paging transform,
     * so [profileQueue] gathers the ids a page of rows asks for into one [fetchProfiles] batch.
     * Internal so tests can drive it.
     */
    internal fun ensureProfile(userId: ID) {
        if (resolvingProfiles.add(userId.hexEncodedString())) profileQueue.enqueue(userId)
    }

    /**
     * Fetches the uncached users among [claimed] in one `GetProfiles` batch and stores them in one
     * transaction, so [UserProfileDataSource.observeProfiles] re-emits once. The batch carries only
     * the name, username and avatar, which is all the feed's rows read and all
     * [UserProfileDataSource.storeAll] writes. Releases every claim when it ends.
     */
    private suspend fun fetchProfiles(claimed: List<ID>) {
        try {
            val misses = claimed.filter { userProfiles.getCachedProfile(it) == null }
            if (misses.isEmpty()) return
            userProfiles.storeAll(profileController.getProfilesForUsers(misses).found)
        } finally {
            claimed.forEach { resolvingProfiles.remove(it.hexEncodedString()) }
        }
    }

    private fun counterpartyOf(meta: MessageMetadata?): ID? = when (meta) {
        is MessageMetadata.DirectlySentCrypto -> meta.userId
        is MessageMetadata.ReceivedCrypto -> meta.userId
        else -> null
    }

    /**
     * The destination token of a convert, cache-only (null for everything else, and for a mint whose
     * metadata hasn't landed yet — the row re-maps when it does). Re-keyed as a [Mint] because the
     * persisted destination is a plain `PublicKey` and `KeyType.equals` is javaClass-sensitive.
     */
    private fun destinationTokenOf(meta: MessageMetadata?, tokens: Map<Mint, Token>): Token? =
        convertOf(meta)?.toMint?.let { tokens[Mint(it.bytes)] }

    /** A split boost's chat name, read from the local chat store only — never fetched. */
    private fun boostChatNameOf(meta: MessageMetadata?, chatNames: Map<String, String>): String? {
        if (!isSplitBoost(meta)) return null
        val chatId = boostedReactionOf(meta)?.chatId ?: return null
        return chatNames[chats.chatIdHex(chatId)]
    }

    private fun counterpartyOf(meta: NotificationMetadata?): ID? = when (meta) {
        is NotificationMetadata.DirectlySentCrypto -> meta.userId
        is NotificationMetadata.ReceivedCrypto -> meta.userId
        else -> null
    }

    /**
     * A **preview** of the [limit] most recent transactions (newest first), presentation-ready. Unlike
     * [recentTransactions] this is a bounded, non-paged list for surfaces that show only a glimpse of
     * activity (e.g. the wallet screen); the full paged history uses [recentTransactions]. Same live
     * resolution as the paged flow: token/profile caches fill avatars, titles, and icons reactively,
     * and an uncached counterparty triggers a background fetch (see [ensureProfile]).
     */
    fun recentTransactions(limit: Int): Flow<List<TransactionListItem>> =
        combine(dataSource.observeRecent(limit), resolvers) { messages, resolved ->
            messages.map { msg -> resolveRow(msg, resolved) }
        }

    /**
     * A **preview** of the [limit] most recent transactions for a single [mint] (newest first),
     * presentation-ready — the token info screen's per-token activity glimpse. Bounded and non-paged
     * like [recentTransactions]; the full paged per-token history uses [transactions]. Same live
     * token/profile resolution.
     */
    fun recentTransactions(mint: Mint, limit: Int): Flow<List<TransactionListItem>> =
        combine(dataSource.observeRecent(mint, limit), resolvers) { messages, resolved ->
            messages.map { msg -> resolveRow(msg, resolved) }
        }

    /**
     * One entry, resolved for the details screen, and kept resolved.
     *
     * Observed rather than read once because the screen outlives the state it opened on: cancelling
     * a cash link from its own app bar lands as a feed update, and the screen has to redraw from
     * that rather than from what was tapped. Null while the id isn't cached — the same thing the
     * screen shows before the first read lands.
     */
    fun transactionDetails(id: ID): Flow<ResolvedTransaction?> =
        combine(dataSource.observeById(id), resolvers) { message, resolved ->
            message?.let { resolveDetails(it, resolved) }
        }

    /**
     * [resolveRow]'s work for a single entry, with the resolve-on-miss opened up.
     *
     * A row badges the mint only on a person-shaped avatar, so it fetches unheld metadata only
     * there. The details screen names the mint on every kind — under the amount, and again as the
     * token quantity on the receipt — so an unheld mint is worth the one memoized fetch whatever
     * the entry was, and a convert's destination mint is worth it too.
     */
    private fun resolveDetails(
        msg: ActivityFeedMessage,
        resolved: Resolvers,
    ): ResolvedTransaction {
        val (profiles, tokens, chatNames) = resolved
        val counterparty = counterpartyOf(msg.metadata)
        counterparty
            ?.takeUnless { profiles.containsKey(it.hexEncodedString()) }
            ?.let(::ensureProfile)

        val mint = msg.amount?.mint
        val token = mint?.let { tokens[it] }
        if (mint != null && token == null) ensureBadgeToken(mint)

        val destinationMint = convertOf(msg.metadata)?.toMint?.let { Mint(it.bytes) }
        val destinationToken = destinationMint?.let { tokens[it] }
        if (destinationMint != null && destinationToken == null) ensureBadgeToken(destinationMint)

        return ResolvedTransaction(
            details = transactionDetailsMapper.map(
                ActivityFeedMessageWithToken(
                    message = msg,
                    token = token,
                    toToken = destinationToken,
                    // Any boost, not only a split one: the receipt's Chat row names the chat of a
                    // DM boost too. Local store only, never fetched.
                    boostChatName = boostedReactionOf(msg.metadata)?.chatId
                        ?.let { chatNames[chats.chatIdHex(it)] },
                ) to profiles
            ),
            message = msg,
            counterpartyId = counterparty,
            counterparty = counterparty?.let { profiles[it.hexEncodedString()] },
        )
    }

    /**
     * Titles of the chats the viewer is still a member of, keyed by chat-id hex. Only a split boost
     * reads it, to name the row after its chat. A chat the viewer has left, or one that hasn't
     * synced, is simply absent, and the row falls back to the nameless title.
     *
     * Starts empty so rows render before the chat store answers.
     */
    private val chatNames: Flow<Map<String, String>> = chats.observeMemberTitles()
        .onStart { emit(emptyMap()) }

    /** Group pictures for the Money tab's rows, from the same store as [chatNames]. */
    private val chatPictures: Flow<Map<String, MediaItem>> = chats.observeMemberPictures()
        .onStart { emit(emptyMap()) }

    /**
     * Observed profile + token caches, paired for a single [combine] against the cached pages. All
     * three are network-free reads that re-emit as they hydrate, so rows resolve reactively from
     * memory. Started eagerly-cold: it only collects while [recentTransactions] is subscribed.
     *
     * Held-token metadata is laid over [badgeTokens] rather than under it: the held cache is
     * refreshed on every balance update, the badge memo is fetched once and never again.
     */
    private val resolvers: Flow<Resolvers> =
        combine(
            userProfiles.observeProfiles(),
            tokenProvider.observeTokenCache(),
            badgeTokens,
            chatNames,
            chatPictures,
        ) { profiles, tokens, badges, chatNames, chatPictures ->
            Resolvers(profiles, badges + tokens, chatNames, chatPictures)
        }

    /** What a row resolves against, all read from memory; see [resolvers]. */
    private data class Resolvers(
        val profiles: Map<String, UserProfile>,
        val tokens: Map<Mint, Token>,
        val chatNames: Map<String, String>,
        val chatPictures: Map<String, MediaItem> = emptyMap(),
    )

    /**
     * Reactive "has money ever come in" — any completed incoming entry in the feed: an on-ramp buy,
     * a deposit, or a tip received. `null` while the answer cannot be believed; see
     * [resolveHasReceivedMoney].
     */
    fun hasEverReceivedMoney(): Flow<Boolean?> =
        resolveHasReceivedMoney(syncState, dataSource::hasEverReceivedMoney)

    /**
     * Re-reads one entry by id and writes it to the cache, which redraws any screen observing it.
     *
     * The poll for a withdrawal that is still settling: its outer entry is already completed, so
     * [checkPendingMessagesForUpdates] has no reason to look at it, while the swap behind it is
     * not final. A failed read leaves the cache as it was.
     */
    suspend fun refreshEntry(id: ID): Result<Unit> =
        activityFeedController.getNotificationsById(listOf(id))
            .mapCatching { dataSource.upsert(it) }

    suspend fun checkPendingMessagesForUpdates(): Result<Int> {
        // A withdrawal whose swap has not settled stays in the feed as a completed entry with a
        // pending swap, so the outer state alone would never ask about it again. Read it by its
        // settlement, not by amount or time.
        val settling = dataSource.query(
            whereClause = "state != '${NotificationState.PENDING.name}' AND metadata LIKE '%WithdrewCrypto%'"
        ).filter {
            (it.metadata as? MessageMetadata.WithdrewCrypto)?.settlement(it.state) == WithdrawalSettlement.Pending
        }
        val pendingMessages = dataSource.query(whereClause = "state = '${NotificationState.PENDING.name}'") + settling

        if (pendingMessages.isEmpty()) {
            trace(
                tag = "ActivityFeedCoordinator",
                message = "No pending messages found",
                type = TraceType.Silent
            )
            return Result.success(0)
        }

        return activityFeedController.getNotificationsById(pendingMessages.map { it.id })
            .mapCatching { notifications ->
                val completedCount = notifications.count { it.state == NotificationState.COMPLETED }

                trace(
                    tag = "ActivityFeedCoordinator",
                    message = "$completedCount notifications completed from batch",
                    type = TraceType.Silent
                )

                dataSource.upsert(notifications)
                completedCount
            }
    }

    suspend fun fetchSinceLatest(count: Int = 20): Result<Unit> {
        val latest = dataSource.getMostRecent()
        return activityFeedController.queryNotificationsFor(
            type = ActivityFeedType.TransactionHistory,
            queryOptions = QueryOptions(
                limit = count,
                token = latest?.id,
                descending = latest == null,
            )
        )
            // Caching is part of the fetch, so a write that fails fails the whole refresh: this
            // only ever pages *forward* from the newest cached id, so a page that doesn't land is
            // never asked for again.
            .mapCatching { dataSource.upsert(it) }
            .onSuccess {
                _syncState.value = FeedSyncState.Synced
            }
            // Don't downgrade a sync that already succeeded — a later failure just means this
            // refresh missed, not that the cache is unknown again.
            .onFailure {
                _syncState.update { current ->
                    if (current == FeedSyncState.Unknown) FeedSyncState.Unavailable else current
                }
            }
    }
}

/**
 * Folds the feed's sync state into "has money ever come in".
 *
 * A cold cache reports every account as never having received money until its history has been
 * fetched, so absence only counts once the feed has left [FeedSyncState.Unknown]. Until then the
 * answer is `null`, which a caller can tell apart from `false`.
 *
 * [received] is re-subscribed on every sync-state change so the first value after a sync is a
 * fresh read. `combine`-ing the two flows instead would race: the emission carrying `Synced` would
 * carry the *pre-sync* answer, and the caller would act on `false` a beat before Room's
 * invalidation published `true`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun resolveHasReceivedMoney(
    syncState: Flow<FeedSyncState>,
    received: () -> Flow<Boolean>,
): Flow<Boolean?> =
    syncState
        .distinctUntilChanged()
        .flatMapLatest { state ->
            received().map { hasReceived ->
                when {
                    // A cached incoming entry is proof regardless of sync state.
                    hasReceived -> true
                    state == FeedSyncState.Unknown -> null
                    else -> false
                }
            }
        }
        // The re-subscribe repeats the current answer whenever sync state moves.
        .distinctUntilChanged()
