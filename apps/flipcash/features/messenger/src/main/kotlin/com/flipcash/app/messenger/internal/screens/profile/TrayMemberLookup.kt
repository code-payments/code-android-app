package com.flipcash.app.messenger.internal.screens.profile

import androidx.lifecycle.ViewModel
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ChatCoordinator
import com.getcode.opencode.model.core.ID
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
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
 * both are answered.
 */
internal data class TrayMemberLookup(
    val memberId: ID,
    val blocked: Boolean? = null,
    val dm: TrayDm = TrayDm.Unknown,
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
 */
internal fun trayMemberLookup(
    memberId: ID,
    isBlocked: (ID) -> Flow<Boolean>,
    generateChatId: suspend (ID) -> ChatId?,
    dmExists: (ChatId) -> Flow<Boolean>,
): Flow<TrayMemberLookup> {
    val blocked: Flow<Boolean?> = isBlocked(memberId).map<Boolean, Boolean?> { it }.onStart { emit(null) }
    val dm: Flow<TrayDm> = flow {
        val chatId = generateChatId(memberId) ?: return@flow
        emitAll(dmExists(chatId).map { exists -> if (exists) TrayDm.Exists(chatId) else TrayDm.None })
    }.onStart { emit(TrayDm.Unknown) }
    return combine(blocked, dm) { isBlockedNow, dmNow ->
        TrayMemberLookup(memberId = memberId, blocked = isBlockedNow, dm = dmNow)
    }.distinctUntilChanged()
}

/**
 * The tray's own block and DM reads. [ChatProfileViewModel] is not used for these: it starts a new
 * participant at `isBlocked = false, dmExists = false` and fills them in later, with no member on
 * the answer, so the tray could not tell "not blocked" from "not read yet".
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class TrayLookupViewModel @Inject constructor(
    private val blocklist: BlocklistCoordinator,
    private val chatCoordinator: ChatCoordinator,
) : ViewModel() {

    fun lookup(memberId: ID): Flow<TrayMemberLookup> = trayMemberLookup(
        memberId = memberId,
        isBlocked = blocklist::observeIsBlocked,
        generateChatId = { chatCoordinator.generateChatId(it).getOrNull() },
        dmExists = { chatId -> chatCoordinator.observeMembers(chatId).map { it.isNotEmpty() } },
    )
}
