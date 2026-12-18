package com.flipcash.app.blocklist

import androidx.paging.ExperimentalPagingApi
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.map
import com.flipcash.app.core.blocklist.BlockedUserProfile
import com.flipcash.app.persistence.sources.BlockedUserDataSource
import com.flipcash.app.persistence.sources.mapper.blocklist.ResolvedBlockedUser
import com.flipcash.app.persistence.sources.mediator.BlocklistRemoteMediator
import com.flipcash.services.controllers.BlocklistController
import com.flipcash.services.controllers.ProfileController
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the offline-first blocklist stream and unblock action for the account's blocklist screen.
 *
 * Mirrors [com.flipcash.shared.transactionhistory.ActivityFeedCoordinator]: gated on an authenticated
 * session, it wires a [Pager] + [BlocklistRemoteMediator] over the Room-backed
 * [BlockedUserDataSource] and maps cached entities to display [BlockedUserProfile]s.
 */
@Singleton
class BlocklistCoordinator @Inject constructor(
    private val blocklistController: BlocklistController,
    private val profileController: ProfileController,
    private val dataSource: BlockedUserDataSource,
    private val chatCoordinator: ChatCoordinator,
    private val userManager: UserManager,
) {
    private val pagingConfig = PagingConfig(pageSize = 20)

    /** Bumped after every write this class makes to the blocklist, so a shown count recounts. */
    private val revision = MutableStateFlow(0)

    @OptIn(ExperimentalPagingApi::class, ExperimentalCoroutinesApi::class)
    val blocklist: Flow<PagingData<BlockedUserProfile>> = userManager.state
        // Dedupe the auth gate so the Pager is built ONCE. Without this, every unrelated
        // userManager.state emission re-passes the filter and flatMapLatest rebuilds the Pager —
        // each new PagingData resets the list to 0 items, flashing the empty state.
        .map { it.authState.canAccessAuthenticatedApis }
        .distinctUntilChanged()
        .filter { it }
        .flatMapLatest {
            Pager(
                config = pagingConfig,
                remoteMediator = BlocklistRemoteMediator(
                    blocklistController,
                    profileController,
                    dataSource,
                ),
            ) {
                dataSource.observe()
            }.flow.map { page -> page.map { entity -> dataSource.toProfile(entity) } }
        }
    
    /**
     * Whether [userId] is on the blocklist. Backed by the local table, which [blockUser] and
     * [unblock] write through, so it flips as soon as either succeeds.
     */
    fun observeIsBlocked(userId: ID): Flow<Boolean> =
        dataSource.observeIsBlocked(userId).distinctUntilChanged()

    /** Blocks [userId], caching the row, and hides the DM so it drops out of the Tips feed immediately. */
    suspend fun blockUser(userId: ID): Result<Unit> =
        blocklistController.blockUser(userId).onSuccess {
            dataSource.insert(userId, blockedAtEpochMs = System.currentTimeMillis())
            revision.update { it + 1 }
            // TIP_DM ids are derivable, so no network lookup is needed to find the chat to hide.
            chatCoordinator.generateChatId(userId).getOrNull()
                ?.let { chatCoordinator.setChatHidden(it, hidden = true) }
        }

    /** Unblocks [userId], removing the cached row so the list reflects it immediately. */
    suspend fun unblock(userId: ID): Result<Unit> =
        blocklistController.unblockUser(userId).onSuccess {
            dataSource.delete(userId)
            revision.update { it + 1 }
            // Inverse of the hide-on-block: restore the DM so it reappears in the Tips feed.
            chatCoordinator.generateChatId(userId).getOrNull()
                ?.let { chatCoordinator.setChatHidden(it, hidden = false) }
        }

    /**
     * Pulls the latest blocklist from the server and atomically replaces the local cache. Meant to
     * run on app launch/resume so the list stays current — including blocks/unblocks made on other
     * devices — without needing the blocklist screen to be opened.
     */
    suspend fun refresh(): Result<Unit> = runCatching {
        val page = blocklistController.getBlocklist(QueryOptions()).getOrThrow()
        // One batch for the page. A user the batch did not return (left out, or its call failed)
        // gets a null profile, which leaves their cached name and avatar as they were.
        val profiles = profileController.getProfilesForUsers(page.users.map { it.userId }).found
        dataSource.replaceAll(
            page.users.map { blocked -> ResolvedBlockedUser(blocked, profiles[blocked.userId]) }
        )
        revision.update { it + 1 }
    }

    /**
     * The signed-in account's blocked-user total for a count label: null while counting, after a
     * failure and while signed out, then the server's complete total. It recounts when the account
     * changes and after [blockUser], [unblock] or [refresh] succeed, dropping any count in flight.
     *
     * The count reads the server's pages, not the Room cache, which holds only the pages the list has
     * loaded so far.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeBlockedCount(): Flow<Int?> = combine(
        userManager.state
            .map { state -> state.accountId?.takeIf { state.authState.canAccessAuthenticatedApis && it.isNotEmpty() } }
            .distinctUntilChanged(),
        revision,
    ) { owner, _ -> owner }
        .transformLatest { owner ->
            emit(null)
            if (owner != null) emit(countBlocked(owner).getOrNull())
        }
        .distinctUntilChanged()

    /**
     * Pages the server blocklist for [owner], counting distinct user ids. It writes nothing and loads
     * no profiles. Fails, rather than returning a partial total, on a page error, a page that says
     * there is more with no new token, a token already seen, [MAX_COUNT_PAGES] pages, or a change
     * of signed-in account. Cancellation propagates.
     */
    internal suspend fun countBlocked(owner: ID): Result<Int> {
        val ids = HashSet<ID>()
        val seenTokens = HashSet<PagingToken>()
        var token: PagingToken? = null
        repeat(MAX_COUNT_PAGES) {
            if (userManager.accountId != owner) return Result.failure(AccountChanged())
            val page = blocklistController.getBlocklist(QueryOptions(limit = COUNT_PAGE_SIZE, token = token))
            currentCoroutineContext().ensureActive()
            val loaded = page.getOrElse { return Result.failure(it) }
            // The controller reads the account on each call, so a switch mid-count mixes accounts.
            if (userManager.accountId != owner) return Result.failure(AccountChanged())
            loaded.users.mapTo(ids) { it.userId }
            if (!loaded.hasMore) return Result.success(ids.size)
            val next = loaded.pagingToken?.takeIf { it.isNotEmpty() }
                ?: return Result.failure(IllegalStateException("Blocklist page has more but no token"))
            if (!seenTokens.add(next)) return Result.failure(IllegalStateException("Blocklist token repeated"))
            token = next
        }
        return Result.failure(IllegalStateException("Blocklist count passed $MAX_COUNT_PAGES pages"))
    }

    private class AccountChanged : IllegalStateException("Signed-in account changed during the count")

    internal companion object {
        const val COUNT_PAGE_SIZE = 100
        const val MAX_COUNT_PAGES = 500
    }
}
