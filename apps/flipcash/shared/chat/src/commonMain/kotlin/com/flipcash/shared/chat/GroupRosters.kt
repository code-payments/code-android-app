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
    /**
     * Takes the changes in before it returns, without waiting on anything: what they make wrong is
     * wrong for the next reader. True when the roster held for [chatId] must be read again, which
     * the caller starts with [refresh] on its own scope, off the stream that delivered the changes.
     */
    fun apply(chatId: ChatId, changes: List<RosterChange>): Boolean

    /** The read [apply] asked for. Slow, and cancelled with the scope that runs it. */
    suspend fun refresh(chatId: ChatId) = Unit

    /** Drops everything held. For logout: the rosters belong to the account. */
    fun clear() = Unit

    object None : RosterUpdateSink {
        override fun apply(chatId: ChatId, changes: List<RosterChange>): Boolean = false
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
 * Each chat also holds the highest [RosterSummary.version] it has seen, from a read or from a
 * change, and a change whose version is not above it is dropped before it touches the roster or its
 * confirmation: delivery order is not guaranteed, so a join from before a removal's refresh would
 * otherwise put the removed member back. Versions are per chat and never compared across chats.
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
        /** The highest roster version seen for this chat; null until a read or a change names one. */
        val version: Long? = null,
        val epoch: Int = 0,
        val issued: Int = 0,
        val applied: Int = 0,
    )

    private val slots = MutableStateFlow<Map<ChatId, Slot>>(emptyMap())

    /** Moves on [clear]. A read begun under an earlier value stops instead of retrying into the next account. */
    private val generation = MutableStateFlow(0)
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
        val account = generation.value
        repeat(MAX_READS) {
            if (generation.value != account) return Result.failure(RosterChangedWhileLoading())
            val before = slots.getAndUpdateAndPublish { all ->
                val slot = all[chatId] ?: Slot()
                all + (chatId to slot.copy(issued = slot.issued + 1))
            }[chatId] ?: Slot()
            val ticket = before.issued + 1
            val read = readRoster(chatId).getOrElse { return Result.failure(it) }
            if (commit(chatId, before.epoch, ticket, read, account)) return Result.success(read.members)
        }
        return Result.failure(RosterChangedWhileLoading())
    }

    /** A finished read: [version] is the one every page agreed on, or null when the pages disagreed. */
    private class Read(val members: List<ChatMember>, val version: Long?)

    private suspend fun readRoster(chatId: ChatId): Result<Read> = runCatching {
        val members = mutableListOf<ChatMember>()
        val versions = mutableSetOf<Long>()
        var options = QueryOptions()
        do {
            val page = chatController.getRoster(chatId, options).getOrThrow()
            members += page.members
            versions += page.rosterSummary.version
            options = options.copy(token = page.pagingToken)
        } while (page.hasMore && page.pagingToken != null)
        // Pages read at different versions do not describe one roster, so none of it is proof.
        Read(newestFirst(members.fold(emptyList(), ::merge)), versions.singleOrNull())
    }

    /**
     * Stores a finished read unless a change overtook it, or it describes a roster older than one
     * already seen. Returns false when it was overtaken.
     */
    private fun commit(chatId: ChatId, epoch: Int, ticket: Int, read: Read, account: Int): Boolean {
        var overtaken = false
        val readVersion = read.version
        update { all ->
            val slot = all[chatId] ?: Slot()
            val seen = slot.version
            overtaken = slot.epoch != epoch || generation.value != account || readVersion == null ||
                (seen != null && readVersion < seen)
            when {
                overtaken || readVersion == null -> all
                // A read begun after this one has already landed: keep it.
                ticket < slot.applied -> all
                else -> all + (
                    chatId to slot.copy(
                        members = read.members,
                        confirmed = true,
                        applied = ticket,
                        version = maxOf(seen ?: readVersion, readVersion),
                    )
                )
            }
        }
        return !overtaken
    }

    /**
     * Applies changes to a roster already loaded: a partial one would read as complete. A chat not
     * loaded yet is not edited (it holds no list) and asks for no read, but it keeps the highest
     * version the changes named until [clear], so a first read older than that is refused. One whose
     * first read is in flight is overtaken as well, so its pages, which may predate the change, are
     * never stored.
     *
     * Changes are taken oldest version first, and one whose version is not above the highest seen
     * for the chat is dropped whole: it changes no member, does not unconfirm the chat and does not
     * overtake a read. A removal reaches the members who stay as [RosterChange.MembershipChanged],
     * which names no one (see its contract), and a join or leave that skips a version has missed
     * something between; neither can say who to drop. Either leaves the chat out of [confirmed] in
     * this same step, and the returned true asks for a read to put it back; the list stays in
     * [state] meanwhile. A failed read leaves it out of [confirmed].
     *
     * Never suspends: the caller runs [refresh] elsewhere, so a slow read for one chat does not hold
     * the next chat's change behind it.
     */
    override fun apply(chatId: ChatId, changes: List<RosterChange>): Boolean {
        if (changes.isEmpty()) return false
        var reread = false
        update { all ->
            reread = false
            // A chat nobody has read yet gets a slot that holds only the version: no list, nothing
            // to draw or prove, and no read is asked for. It is there so a later first read, or a
            // delayed change, is judged against what this chat has already shown. A chat whose
            // first read is still running has a slot, so the change overtakes that read too.
            val slot = all[chatId] ?: Slot()
            var members = slot.members
            var version = slot.version
            var confirmed = slot.confirmed
            var accepted = false
            for (change in changes.sortedBy { it.rosterSummary.version }) {
                val incoming = change.rosterSummary.version
                if (version != null && incoming <= version) continue
                accepted = true
                val skipped = version != null && incoming > version + 1
                if (change is RosterChange.MembershipChanged || skipped) {
                    confirmed = false
                    reread = true
                }
                members = members?.let { edit(it, change) }
                version = incoming
            }
            if (!accepted) return@update all
            all + (
                chatId to slot.copy(
                    members = members?.let(::newestFirst),
                    confirmed = confirmed,
                    version = version,
                    epoch = slot.epoch + 1,
                )
            )
        }
        return reread && slots.value[chatId]?.members != null
    }

    /** Reads [chatId]'s roster again if one is held, for the change [apply] flagged. */
    override suspend fun refresh(chatId: ChatId) {
        if (slots.value[chatId]?.members != null) load(chatId)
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
        generation.value += 1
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
