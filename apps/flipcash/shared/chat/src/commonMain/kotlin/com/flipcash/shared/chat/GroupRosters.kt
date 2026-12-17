package com.flipcash.shared.chat

import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatMember
import com.flipcash.services.models.chat.RosterChange
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import javax.inject.Inject
import javax.inject.Singleton

/** Where the event stream hands a group's roster changes, beside the list-level handling. */
fun interface RosterUpdateSink {
    suspend fun apply(chatId: ChatId, changes: List<RosterChange>)

    /** Drops everything held. For logout: the rosters belong to the account. */
    fun clear() = Unit

    object None : RosterUpdateSink {
        override suspend fun apply(chatId: ChatId, changes: List<RosterChange>) = Unit
    }
}

/**
 * Full rosters of the groups whose members are shown in full (a private group's Members grid and
 * list), most recently joined first.
 *
 * [load] reads a roster to the end; the event stream's RosterUpdates are applied on top through
 * [apply]. A join is kept per member by [ChatMember.version], the greater wins, as [RosterPage]
 * documents for merging pages.
 *
 * Two views of what is held. [state] is for drawing: it keeps the last list through a reread, so a
 * screen does not blank. [confirmed] is for deciding: it holds a roster only while it is known to
 * match the server, so a membership check, a host action or a DM's roster proof never reads a list
 * that a removal has since made wrong. A count-only [RosterChange.MembershipChanged] takes a chat out
 * of [confirmed] in the same step that receives it, and only a read that began after it puts it
 * back; a read already in flight then is dropped rather than restoring the list it began with.
 */
@Singleton
class GroupRosters @Inject constructor(
    private val chatController: ChatController,
) : RosterUpdateSink {

    /**
     * One chat's roster. [epoch] moves on every change that can make an in-flight read out of date;
     * [issued] and [applied] order overlapping reads so an older one never replaces a newer one.
     */
    private data class Slot(
        val members: List<ChatMember>? = null,
        val confirmed: Boolean = false,
        val epoch: Int = 0,
        val issued: Int = 0,
        val applied: Int = 0,
    )

    private val slots = MutableStateFlow<Map<ChatId, Slot>>(emptyMap())
    private val held = MutableStateFlow<Map<ChatId, List<ChatMember>>>(emptyMap())
    private val proven = MutableStateFlow<Map<ChatId, List<ChatMember>>>(emptyMap())

    /** Each loaded roster, most recently joined first, kept through a reread. Never loaded is absent. */
    val state: StateFlow<Map<ChatId, List<ChatMember>>> = held.asStateFlow()

    /**
     * The rosters known to match the server now: [state] minus every chat whose last change has not
     * been read back. A chat is absent until its read succeeds again.
     */
    val confirmed: StateFlow<Map<ChatId, List<ChatMember>>> = proven.asStateFlow()

    /** [chatId]'s confirmed roster right now, or null. The read for a tap or a dispatch. */
    fun confirmedRoster(chatId: ChatId): List<ChatMember>? =
        slots.value[chatId]?.takeIf { it.confirmed }?.members

    /**
     * Fetches [chatId]'s whole roster, every page, and replaces what was held for it. A read that a
     * change overtook while it ran is made again, a few times, rather than stored or returned.
     */
    suspend fun load(chatId: ChatId): Result<List<ChatMember>> {
        repeat(MAX_READS) {
            val before = slots.getAndUpdateAndPublish { all ->
                val slot = all[chatId] ?: Slot()
                all + (chatId to slot.copy(issued = slot.issued + 1))
            }[chatId] ?: Slot()
            val ticket = before.issued + 1
            val members = readRoster(chatId).getOrElse { return Result.failure(it) }
            if (commit(chatId, before.epoch, ticket, members)) return Result.success(members)
        }
        return Result.failure(RosterChangedWhileLoading())
    }

    private suspend fun readRoster(chatId: ChatId): Result<List<ChatMember>> = runCatching {
        val members = mutableListOf<ChatMember>()
        var options = QueryOptions()
        do {
            val page = chatController.getRoster(chatId, options).getOrThrow()
            members += page.members
            options = options.copy(token = page.pagingToken)
        } while (page.hasMore && page.pagingToken != null)
        newestFirst(members.fold(emptyList(), ::merge))
    }

    /** Stores a finished read unless a change overtook it. Returns false when it was overtaken. */
    private fun commit(chatId: ChatId, epoch: Int, ticket: Int, members: List<ChatMember>): Boolean {
        var overtaken = false
        update { all ->
            val slot = all[chatId] ?: Slot()
            overtaken = slot.epoch != epoch
            when {
                overtaken -> all
                // A read begun after this one has already landed: keep it.
                ticket < slot.applied -> all
                else -> all + (chatId to slot.copy(members = members, confirmed = true, applied = ticket))
            }
        }
        return !overtaken
    }

    /**
     * Applies changes to a roster already loaded: a partial one would read as complete. A chat with
     * no slot is ignored. One whose first read is in flight is not edited (it holds no list), but
     * the read is overtaken so its pages, which may predate the change, are never stored.
     *
     * A removal reaches the members who stay as [RosterChange.MembershipChanged], which names no one
     * (see its contract), so it moves the count and cannot say who to drop. The chat leaves
     * [confirmed] at once and the held list is read again, which is what keeps it matching the
     * count; the list stays in [state] meanwhile. A failed read leaves it out of [confirmed].
     */
    override suspend fun apply(chatId: ChatId, changes: List<RosterChange>) {
        if (changes.isEmpty()) return
        val countOnly = changes.any { it is RosterChange.MembershipChanged }
        update { all ->
            // A chat nobody asked for has no slot: nothing to keep right, and none is made. A chat
            // whose first read is still running has one, so the change overtakes that read too.
            val slot = all[chatId] ?: return@update all
            val next = slot.members?.let { members ->
                newestFirst(changes.fold(members) { acc, change -> edit(acc, change) })
            }
            all + (
                chatId to slot.copy(
                    members = next,
                    confirmed = slot.confirmed && !countOnly,
                    epoch = slot.epoch + 1,
                )
            )
        }
        if (countOnly && slots.value[chatId]?.members != null) load(chatId)
    }

    /**
     * Drops [userId] from a loaded roster now. The host's own Remove uses it so the list does not
     * wait on the event that follows; that event's reread then confirms it. A first read still
     * running is overtaken as well, since its pages may predate the removal.
     */
    fun remove(chatId: ChatId, userId: ID) {
        update { all ->
            val slot = all[chatId] ?: return@update all
            all + (
                chatId to slot.copy(
                    members = slot.members?.filterNot { it.userId == userId },
                    epoch = slot.epoch + 1,
                )
            )
        }
    }

    private fun edit(members: List<ChatMember>, change: RosterChange): List<ChatMember> = when (change) {
        is RosterChange.MemberJoined -> merge(members, change.member)
        is RosterChange.MemberLeft -> members.filterNot { it.userId == change.userId }
        is RosterChange.MembershipChanged -> members
    }

    /**
     * Drops everything held. Reads in flight are overtaken, so a roster read for the last account
     * does not land in the next one's.
     */
    override fun clear() {
        update { all -> all.mapValues { (_, slot) -> Slot(epoch = slot.epoch + 1, issued = slot.issued) } }
    }

    private fun update(transform: (Map<ChatId, Slot>) -> Map<ChatId, Slot>) {
        slots.getAndUpdateAndPublish(transform)
    }

    private fun MutableStateFlow<Map<ChatId, Slot>>.getAndUpdateAndPublish(
        transform: (Map<ChatId, Slot>) -> Map<ChatId, Slot>,
    ): Map<ChatId, Slot> {
        val previous = getAndUpdate(transform)
        publish()
        return previous
    }

    /** Derives the two views from [slots]; repeats if another change landed while it wrote them. */
    private fun publish() {
        do {
            val seen = slots.value
            held.value = seen.mapNotNull { (id, slot) -> slot.members?.let { id to it } }.toMap()
            proven.value = seen.mapNotNull { (id, slot) ->
                slot.members?.takeIf { slot.confirmed }?.let { id to it }
            }.toMap()
        } while (seen !== slots.value)
    }

    private fun merge(members: List<ChatMember>, member: ChatMember): List<ChatMember> {
        val held = members.firstOrNull { it.userId == member.userId }
        return when {
            held == null -> members + member
            member.version > held.version -> members.map { if (it.userId == member.userId) member else it }
            else -> members
        }
    }

    private fun newestFirst(members: List<ChatMember>) =
        members.sortedByDescending { it.joinedAt }

    private companion object {
        const val MAX_READS = 3
    }
}

/** A roster read was overtaken by a change, three times over; nothing was stored. */
class RosterChangedWhileLoading : Exception("the roster changed while it was being read")
