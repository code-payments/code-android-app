package com.flipcash.app.messenger.internal.screens.profile

import androidx.lifecycle.ViewModel
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.services.controllers.BlocklistController
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.opencode.model.core.ID
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import javax.inject.Inject

/** Whether the viewer already has a DM with the tray's member. */
internal sealed interface TrayDm {
    /** Not answered yet for this member, or the answer could not be read. Not "no DM". */
    data object Unknown : TrayDm

    data object None : TrayDm

    data class Exists(val chatId: ChatId) : TrayDm
}

/**
 * What the tray knows about its member's block and DM state, for that member only: [memberId] is
 * the person every answer was read for, so an answer for anyone else is never mistaken for it. A
 * `null` [blocked] and an [TrayDm.Unknown] DM are unknown, and the capsule stays View Profile until
 * both are answered. [viewerId] is the account the answers were read for, `null` for an answer not
 * tied to one; the capsule uses an answer only for the viewer that read it.
 */
internal data class TrayMemberLookup(
    val memberId: ID,
    val blocked: Boolean? = null,
    val dm: TrayDm = TrayDm.Unknown,
    val viewerId: ID? = null,
) {
    companion object {
        /** Nothing read yet for [memberId]. */
        fun unknown(memberId: ID) = TrayMemberLookup(memberId)
    }
}

/**
 * The block and DM answers for [memberId], each read for that member alone and re-emitted when
 * either changes. Starts as [TrayMemberLookup.unknown]; a source that has not emitted stays unknown,
 * and a DM id that cannot be derived ([generateChatId] returns null) stays [TrayDm.Unknown] rather
 * than becoming "no DM". Nothing here is shared with another member's lookup, so a slow answer for
 * a member the tray has moved on from is dropped with its collector rather than landing on the
 * next one.
 *
 * The block answer needs both reads. [isBlockedLocally] is the cached blocklist: it holds only the
 * pages the blocklist screen has loaded and answers `false` before it has loaded anything, so its
 * `false` never shows the member is not blocked, but its `true` always counts, including one that
 * lands after the remote read. [isBlockedRemotely] is the server's answer for this member alone,
 * `null` when it is pending or failed. `false` needs a remote `false` and a local answer that is not
 * `true`; anything else is `true` or unknown.
 */
internal fun trayMemberLookup(
    memberId: ID,
    isBlockedLocally: (ID) -> Flow<Boolean>,
    isBlockedRemotely: suspend (ID) -> Boolean?,
    generateChatId: suspend (ID) -> ChatId?,
    dmExists: (ChatId) -> Flow<Boolean>,
): Flow<TrayMemberLookup> {
    val local: Flow<Boolean?> = isBlockedLocally(memberId).map<Boolean, Boolean?> { it }.onStart { emit(null) }
    val remote: Flow<Boolean?> = flow {
        val answer = try {
            isBlockedRemotely(memberId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        emit(answer)
    }.onStart { emit(null) }
    val blocked: Flow<Boolean?> = combine(local, remote) { cached, server ->
        when {
            cached == true || server == true -> true
            cached == false && server == false -> false
            else -> null
        }
    }
    val dm: Flow<TrayDm> = flow {
        val chatId = generateChatId(memberId) ?: return@flow
        emitAll(dmExists(chatId).map { exists -> if (exists) TrayDm.Exists(chatId) else TrayDm.None })
    }.onStart { emit(TrayDm.Unknown) }
    return combine(blocked, dm) { isBlockedNow, dmNow ->
        TrayMemberLookup(memberId = memberId, blocked = isBlockedNow, dm = dmNow)
    }.distinctUntilChanged()
}

/**
 * [trayMemberLookup] for the signed-in account in [accountId]. The lookup restarts, unknown, when the
 * account changes, and stays unknown while there is none, so nothing read for one account is shown
 * for the next. [readBlocked] reads the server for the account that is signed in when it runs, so
 * the answer is kept only if [currentAccount] is still [accountId]'s value both before and after it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun trayMemberLookupForAccount(
    accountId: Flow<ID?>,
    currentAccount: () -> ID?,
    memberId: ID,
    isBlockedLocally: (ID) -> Flow<Boolean>,
    readBlocked: suspend (ID) -> Result<Boolean>,
    generateChatId: suspend (ID) -> ChatId?,
    dmExists: (ChatId) -> Flow<Boolean>,
): Flow<TrayMemberLookup> = accountId.distinctUntilChanged().flatMapLatest { owner ->
    if (owner == null) {
        flowOf(TrayMemberLookup.unknown(memberId))
    } else {
        trayMemberLookup(
            memberId = memberId,
            isBlockedLocally = isBlockedLocally,
            isBlockedRemotely = { id ->
                if (currentAccount() != owner) {
                    null
                } else {
                    readBlocked(id).getOrNull()?.takeIf { currentAccount() == owner }
                }
            },
            generateChatId = generateChatId,
            dmExists = dmExists,
        ).map { it.copy(viewerId = owner) }
    }
}

/** The account the tray may read and act as now: signed in with access to authenticated APIs. */
internal fun UserManager.trayViewerId(): ID? =
    accountId?.takeIf { authState.canAccessAuthenticatedApis }

/**
 * The tray's own block and DM reads. [ChatProfileViewModel] is not used for these: it starts a new
 * participant at `isBlocked = false, dmExists = false` and fills them in later, with no member on
 * the answer, so the tray could not tell "not blocked" from "not read yet". The cached blocklist is
 * not enough on its own either (see [trayMemberLookup]), so the server is read for this member.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class TrayLookupViewModel @Inject constructor(
    private val blocklist: BlocklistCoordinator,
    private val blocklistController: BlocklistController,
    private val chatCoordinator: ChatCoordinator,
    private val userManager: UserManager,
) : ViewModel() {

    fun lookup(memberId: ID): Flow<TrayMemberLookup> = trayMemberLookupForAccount(
        accountId = userManager.state.map { state ->
            state.accountId?.takeIf { state.authState.canAccessAuthenticatedApis && it.isNotEmpty() }
        },
        currentAccount = userManager::trayViewerId,
        memberId = memberId,
        isBlockedLocally = blocklist::observeIsBlocked,
        readBlocked = blocklistController::isBlocked,
        generateChatId = { chatCoordinator.generateChatId(it).getOrNull() },
        dmExists = { chatId -> chatCoordinator.observeMembers(chatId).map { it.isNotEmpty() } },
    )
}
