package com.flipcash.shared.chat

import com.flipcash.services.chat.ChatKeySource
import com.flipcash.services.chat.GroupKeySource
import com.flipcash.services.chat.toEnvelope
import com.flipcash.services.chat.toInviteSecretEnvelope
import com.flipcash.services.chat.toPayload
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.CreateInviteError
import com.flipcash.services.models.GetChatInvitesError
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.RevokeInviteError
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.Invite
import com.flipcash.services.models.chat.InviteId
import com.flipcash.services.models.chat.InviteToken
import com.flipcash.services.models.chat.ViewMode
import com.flipcash.services.user.AccountChanged
import com.getcode.chatcipher.InviteCipher
import com.getcode.chatcipher.InviteLink
import com.getcode.opencode.model.core.ID
import kotlinx.coroutines.CancellationException
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/** New Invite Link's Expires presets (node 12844:334). [Never] sends no `expires_at`. */
enum class InviteExpiry(val duration: Duration?) {
    OneDay(1.days),
    SevenDays(7.days),
    ThirtyDays(30.days),
    Never(null),
    ;

    /** The next shorter preset, for a server that refuses this one's `expires_at`. */
    val shorter: InviteExpiry?
        get() = when (this) {
            Never -> ThirtyDays
            ThirtyDays -> SevenDays
            SevenDays -> OneDay
            OneDay -> null
        }
}

/** New Invite Link's Who can join presets, in the spec's order (group-invites.md). 0 is no limit. */
enum class InviteUses(val maxUses: Int) {
    One(1),
    Five(5),
    Ten(10),
    TwentyFive(25),
    NoLimit(0),
}

data class InviteSettings(val expiry: InviteExpiry, val uses: InviteUses) {
    companion object {
        /** New Invite Link's starting presets in Manage Invites: 7 days, no use limit. */
        val Default = InviteSettings(InviteExpiry.SevenDays, InviteUses.NoLimit)

        /**
         * The current link's settings when the app makes it (the host's first link, or the lazy
         * create on first share): never expires, no use limit. A revoked first link is not
         * replaced by one that lapses.
         */
        val CurrentLink = InviteSettings(InviteExpiry.Never, InviteUses.NoLimit)
    }
}

/**
 * One of the host's invites, with its link when this device can rebuild it. [url] is null when
 * the invite's `secret_envelope` is missing or won't open here: the host can still revoke it, but
 * can't share it. The link is as good as the chat key, so [toString] never prints it.
 */
class HostInvite(val invite: Invite, val url: String?) {
    val canShare: Boolean get() = url != null
    val isActive: Boolean get() = invite.status == Invite.Status.ACTIVE

    override fun toString(): String = "HostInvite(status=${invite.status}, canShare=$canShare)"
}

/** `GetChatInvites` handed out a page token it had already given, so its pages would never end. */
class RepeatedInvitePage : IllegalStateException("An invite page token came back a second time")

/** How a create attempt ended. */
sealed interface InviteCreation {
    class Created(val invite: HostInvite) : InviteCreation

    /** `TOO_MANY_INVITES`: the group holds the most ACTIVE links the server allows. */
    data object TooMany : InviteCreation

    /**
     * `DENIED`. While `CreateInvite` is staff-only, a host with `can_invite` gets this too
     * (spec Decision 10), so it is shown as invite links not being available yet.
     */
    data object NotAvailable : InviteCreation

    /** Anything else. A transport failure keeps the attempt's secret for the retry. */
    class Failed(val cause: Throwable) : InviteCreation
}

/**
 * A chat's `can_invite` as `GetChat` answered it. [version] is the viewer state's version in that
 * answer, which orders it against the viewer state the chat store holds.
 */
data class InviteAccess(val allowed: Boolean, val version: Long = 0)

/** What a held [InviteAccess] and the store's viewer state say together. */
enum class InviteVerdict {
    /** The viewer may use the invite links. */
    Granted,

    /** The viewer may not: the newest word on it is a no. */
    Denied,

    /** Nothing held, or the store has moved to a grant the server has not been asked about. */
    Unknown,
}

/**
 * Weighs this answer against the viewer state the store holds, at [viewerVersion] with
 * [viewerCanInvite]. An answer at least as new as the store stands alone. Behind the store, it
 * stands where the two agree, a grant gives way to the store's newer no, and a no the store has
 * since granted over is [InviteVerdict.Unknown] until the server is asked again.
 *
 * A grant with no version is behind any store state that has one, so that state's no ends it like
 * any other.
 */
fun InviteAccess?.verdict(viewerVersion: Long, viewerCanInvite: Boolean): InviteVerdict = when {
    this == null -> InviteVerdict.Unknown
    version >= viewerVersion -> if (allowed) InviteVerdict.Granted else InviteVerdict.Denied
    allowed == viewerCanInvite -> if (allowed) InviteVerdict.Granted else InviteVerdict.Denied
    allowed -> InviteVerdict.Denied
    else -> InviteVerdict.Unknown
}

/**
 * The invite links of the private groups this account hosts: listing them with their rebuilt
 * links, making a new one, and revoking. One copy for the invite sheet and Manage Invites, so the
 * link the sheet shares is the one Manage Invites marks Current.
 *
 * Nothing here logs a link, its secret or its token.
 */
@Singleton
class HostInvites internal constructor(
    private val chatController: ChatController,
    private val groupKeys: GroupKeySource,
    private val keys: ChatKeySource,
    private val cipher: InviteCipher,
    private val clock: Clock,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(
        chatController: ChatController,
        groupKeys: GroupKeySource,
        keys: ChatKeySource,
        cipher: InviteCipher,
    ) : this(chatController, groupKeys, keys, cipher, Clock.System, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    private val invites = MutableStateFlow<Map<ChatId, List<HostInvite>>>(emptyMap())
    private val answers = MutableStateFlow<Map<ChatId, InviteAccess>>(emptyMap())

    /**
     * Each checked chat's `can_invite`, as `GetChat` last returned it, with the viewer state's
     * version in that answer. Kept here because the answer is not written to the chat store; read
     * it against the store's viewer state with [verdict].
     */
    val access: StateFlow<Map<ChatId, InviteAccess>> = answers.asStateFlow()

    // Which answer each chat holds and when it was put there, so a request that a later one
    // overtook does not put its older answer back. Guarded by accessLock.
    private class AccessMark(val version: Long, val appliedAt: Long, val local: Boolean)

    private val accessLock = Any()
    private val accessMarks = HashMap<ChatId, AccessMark>()
    private var accessTick = 0L

    // When each chat's last `DENIED` was recorded. Kept apart from accessMarks, whose entry the
    // next answer replaces: a yes asked for before the refusal stays out whatever landed since.
    // Guarded by accessLock.
    private val refusedAt = HashMap<ChatId, Long>()

    /** Each loaded chat's invites, newest first. A chat never loaded is absent. */
    val state: StateFlow<Map<ChatId, List<HostInvite>>> = invites.asStateFlow()

    // One secret per create attempt, kept until the server answers for certain, so a retry after a
    // dropped response sends the same token and the server hands back the first invite rather
    // than making a second.
    // Concurrent because clear() can run (logout) while an attempt is in flight.
    private val pending = ConcurrentHashMap<Pair<ChatId, InviteSettings>, ByteArray>()
    private val createLock = Mutex()

    // Bumped by clear(), so a load or create that was in flight for the old account does not
    // write its answer into the next one's state.
    @Volatile
    private var epoch = 0

    /**
     * Reads [chatId]'s `can_invite` from the server into [access] and returns what is held after.
     * An answer older than one a later request already put there is dropped. A failure drops a
     * grant it could not confirm and leaves a denial as it was.
     */
    suspend fun refreshAccess(chatId: ChatId): Result<Boolean> {
        val started = epoch
        val asked = synchronized(accessLock) { ++accessTick }
        return chatController.getChat(chatId, ViewMode.FULL_OR_REDACTED)
            .map { chat ->
                val viewer = chat.viewerState
                record(
                    chatId = chatId,
                    answer = InviteAccess(viewer?.permissions?.canInvite == true, viewer?.version ?: 0),
                    asked = asked,
                    started = started,
                )
            }
            .onFailure { unconfirmed(chatId, asked, started) }
    }

    private fun record(chatId: ChatId, answer: InviteAccess, asked: Long, started: Int): Boolean {
        synchronized(accessLock) {
            if (started != epoch) return false
            // A `DENIED` is the server refusing the action itself: it wins over any yes asked for
            // before it, whatever version that yes carries and whatever answer has landed since.
            val refused = answer.allowed && refusedAt[chatId]?.let { asked < it } == true
            val mark = accessMarks[chatId]
            // Put there after this request went out, and newer than what it brought back. A
            // `DENIED` also wins at its own version.
            val overtaken = mark != null && asked < mark.appliedAt &&
                (answer.version < mark.version || (mark.local && answer.version == mark.version))
            if (refused || overtaken) return answers.value[chatId]?.allowed == true
            accessMarks[chatId] = AccessMark(answer.version, ++accessTick, local = false)
            answers.update { it + (chatId to answer) }
            return answer.allowed
        }
    }

    private fun unconfirmed(chatId: ChatId, asked: Long, started: Int) {
        synchronized(accessLock) {
            if (started != epoch) return
            // An answer that landed after this request went out is newer than its failure.
            if (accessMarks[chatId]?.let { it.appliedAt > asked } == true) return
            if (answers.value[chatId]?.allowed == true) {
                accessMarks.remove(chatId)
                answers.update { it - chatId }
            }
        }
    }

    /**
     * Records that the viewer can no longer invite to [chatId], after a `DENIED`.
     *
     * It stands at the newer of the held answer's version and [viewerVersion], the viewer state
     * the refused screen held, so a grant stored at that state does not outlast it when nothing
     * was held. A later viewer state can still grant again, once the server is asked after this.
     */
    fun revokeAccess(chatId: ChatId, viewerVersion: Long) {
        synchronized(accessLock) {
            val version = maxOf(answers.value[chatId]?.version ?: 0, viewerVersion)
            val at = ++accessTick
            accessMarks[chatId] = AccessMark(version, at, local = true)
            refusedAt[chatId] = at
            answers.update { it + (chatId to InviteAccess(allowed = false, version = version)) }
        }
    }

    /**
     * Fetches every page of [chatId]'s invites and replaces what was held for it.
     *
     * With [onlyAs], only while that account is the one signed in: each page is asked for, and the
     * list kept, only then, and a change fails the load with [AccountChanged]. The wait for the
     * lock and every page are places the account can change under a caller.
     */
    suspend fun load(chatId: ChatId, onlyAs: ID? = null): Result<List<HostInvite>> = createLock.withLock {
        // Under the create lock, so a load that opens while a create is in flight waits for it and
        // reads the invite it made, rather than writing a list without it over the new entry.
        val started = epoch
        catching { loadAll(chatId, onlyAs) }.onSuccess { list ->
            if (started == epoch) invites.update { it + (chatId to list) }
        }
    }

    /** Whether [onlyAs] names an account that is no longer the one signed in. */
    private fun gone(onlyAs: ID?) = onlyAs != null && keys.ownUserId() != onlyAs

    private suspend fun loadAll(chatId: ChatId, onlyAs: ID?): List<HostInvite> {
        val all = mutableListOf<Invite>()
        var options = QueryOptions()
        val asked = mutableSetOf<List<Byte>>()
        do {
            if (gone(onlyAs)) throw AccountChanged()
            val page = chatController.getChatInvites(chatId, options).getOrThrow()
            // Nothing suspends from this check to the caller's write of the list.
            if (gone(onlyAs)) throw AccountChanged()
            all += page.invites
            val next = page.pagingToken
            // A token handed out twice would be asked for forever. The list is not known to be
            // whole, so the load fails rather than pass a part of it off as every invite.
            if (page.hasMore && next != null && !asked.add(next)) throw RepeatedInvitePage()
            options = options.copy(token = next)
        } while (page.hasMore && next != null)
        return all.distinctBy { it.id }
            .sortedByDescending { it.createdAt }
            .map { HostInvite(it, linkFor(it)) }
    }

    /**
     * The link the sheet shares: the newest ACTIVE invite the viewer created whose link this
     * device can rebuild. Null when there is none, and tapping Share Invite Link makes one.
     */
    fun current(chatId: ChatId): HostInvite? = currentOf(invites.value[chatId].orEmpty(), keys.ownUserId())

    /**
     * The link the sheet shares, made when there is none: the tap on Share Invite Link (spec
     * Decision 9, Open 9). The new link never expires and has no use limit
     * ([InviteSettings.CurrentLink]). [load] has to have run first,
     * or a link that exists but was never fetched is not seen and a second one is made. The check
     * runs again under the create lock, so two callers waiting on it make one link between them.
     *
     * With [onlyAs], the link is read or made only while that account is the one signed in, and
     * the result is [InviteCreation.Failed] with [AccountChanged] otherwise. The check runs after
     * the wait for the lock, after the group key is read, and again in [ChatController.createInvite]
     * as the request is signed.
     */
    suspend fun currentOrCreate(chatId: ChatId, onlyAs: ID? = null): InviteCreation = createLock.withLock {
        if (gone(onlyAs)) return@withLock InviteCreation.Failed(AccountChanged())
        current(chatId)?.let { InviteCreation.Created(it) } ?: createLocked(chatId, InviteSettings.CurrentLink, onlyAs)
    }

    private val firstInviteStarted = ConcurrentHashMap.newKeySet<ChatId>()

    /**
     * Makes the host's first invite link for a group just created: [currentOrCreate], so it never
     * expires, in a scope of its own so leaving the create form does not cancel it. Once per chat
     * for the life of the process; a failure is logged and left to the lazy create on first share.
     * A caller that needs the link meanwhile waits on the same create lock and finds this one.
     */
    fun startFirstInvite(chatId: ChatId) {
        if (!firstInviteStarted.add(chatId)) return
        scope.launch {
            val result = currentOrCreate(chatId)
            if (result !is InviteCreation.Created) {
                trace(tag = "HostInvites", message = "First invite link not made: ${result::class.simpleName}", type = TraceType.Silent)
            }
        }
    }

    /**
     * Makes an invite with [settings]. If the server answers OK with an invite that is no longer
     * ACTIVE, which only a reused token can cause, the secret is dropped and one new attempt made.
     * A refused `expires_at` is retried once at the next shorter preset.
     */
    suspend fun create(chatId: ChatId, settings: InviteSettings): InviteCreation =
        createLock.withLock { createLocked(chatId, settings) }

    private suspend fun createLocked(chatId: ChatId, settings: InviteSettings, onlyAs: ID? = null): InviteCreation {
        val started = epoch
        var attempt = settings
        var clamped = false
        var renewed = false
        while (true) {
            when (val result = attemptCreate(chatId, attempt, onlyAs)) {
                is AttemptResult.Created -> {
                    val created = HostInvite(result.invite, result.url)
                    // Made, so reported, but the list held now is another account's.
                    if (started != epoch || gone(onlyAs)) return InviteCreation.Created(created)
                    invites.update { all ->
                        val others = all[chatId].orEmpty().filterNot { it.invite.id == created.invite.id }
                        all + (chatId to listOf(created) + others)
                    }
                    return InviteCreation.Created(created)
                }
                AttemptResult.NotActive -> {
                    if (renewed) return InviteCreation.Failed(IllegalStateException("Created invite is not active"))
                    renewed = true
                }
                AttemptResult.ExpiryRefused -> {
                    val shorter = attempt.expiry.shorter
                    if (clamped || shorter == null) {
                        return InviteCreation.Failed(CreateInviteError.InvalidExpiresAt())
                    }
                    clamped = true
                    attempt = attempt.copy(expiry = shorter)
                }
                is AttemptResult.Done -> return result.creation
            }
        }
    }

    /** Revokes [inviteId]. Revoking an invite already revoked is OK, so a retry is safe. */
    suspend fun revoke(chatId: ChatId, inviteId: InviteId): Result<Unit> =
        chatController.revokeInvite(chatId, inviteId).onFailure { if (it is CancellationException) throw it }.onSuccess {
            invites.update { all ->
                val list = all[chatId] ?: return@update all
                all + (chatId to list.map { item ->
                    if (item.invite.id == inviteId) {
                        HostInvite(item.invite.copy(status = Invite.Status.REVOKED), item.url)
                    } else {
                        item
                    }
                })
            }
        }

    /** Drops everything held. For logout: the invites belong to the account. */
    fun clear() {
        epoch++
        invites.value = emptyMap()
        synchronized(accessLock) {
            accessMarks.clear()
            refusedAt.clear()
            answers.value = emptyMap()
        }
        pending.clear()
        firstInviteStarted.clear()
    }

    private sealed interface AttemptResult {
        class Created(val invite: Invite, val url: String) : AttemptResult
        data object NotActive : AttemptResult
        data object ExpiryRefused : AttemptResult
        class Done(val creation: InviteCreation) : AttemptResult
    }

    private suspend fun attemptCreate(chatId: ChatId, settings: InviteSettings, onlyAs: ID?): AttemptResult {
        val changed = AttemptResult.Done(InviteCreation.Failed(AccountChanged()))
        if (gone(onlyAs)) return changed
        val own = keys.ownKeyPair()
            ?: return AttemptResult.Done(InviteCreation.Failed(IllegalStateException("No account key pair")))
        val chatKey = groupKeys.key(chatId).getOrElse {
            if (it is CancellationException) throw it
            return AttemptResult.Done(InviteCreation.Failed(it))
        }
        // The key pair above was read while onlyAs was signed in, and still is: the envelopes are
        // sealed with that account's keys or not at all.
        if (gone(onlyAs)) return changed

        val slot = chatId to settings
        val secret = pending.getOrPut(slot) { cipher.newSecret() }
        val sealed = catching {
            val inviteId = cipher.inviteId(secret)
            Triple(
                InviteToken(cipher.inviteToken(secret)),
                cipher.sealInviteKeyEnvelope(own, secret, chatId.bytes, chatKey).toEnvelope(),
                cipher.sealInviteSecretEnvelope(own, secret, chatId.bytes, inviteId).toInviteSecretEnvelope(),
            )
        }.getOrElse {
            pending.remove(slot)
            return AttemptResult.Done(InviteCreation.Failed(it))
        }
        val (token, keyEnvelope, secretEnvelope) = sealed

        val result = chatController.createInvite(
            chatId = chatId,
            token = token,
            keyEnvelope = keyEnvelope,
            secretEnvelope = secretEnvelope,
            maxUses = settings.uses.maxUses,
            expiresAt = settings.expiry.duration?.let { clock.now() + it },
            onlyAs = onlyAs,
        )
        val invite = result.getOrElse { error ->
            if (error is CancellationException) throw error
            // A request never sent leaves its secret to nobody: the slot is the next account's now.
            if (error.isAnswered() || error is AccountChanged) pending.remove(slot, secret)
            return when (error) {
                is CreateInviteError.TooManyInvites -> AttemptResult.Done(InviteCreation.TooMany)
                is CreateInviteError.Denied -> AttemptResult.Done(InviteCreation.NotAvailable)
                is CreateInviteError.InvalidExpiresAt -> AttemptResult.ExpiryRefused
                else -> AttemptResult.Done(InviteCreation.Failed(error))
            }
        }
        pending.remove(slot)
        if (invite.status != Invite.Status.ACTIVE) return AttemptResult.NotActive
        return AttemptResult.Created(invite, InviteLink.url(secret))
    }

    // runCatching that lets a cancelled caller cancel instead of reporting it as a failure.
    private inline fun <T> catching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    private fun linkFor(invite: Invite): String? {
        val own = keys.ownKeyPair() ?: return null
        val payload = invite.secretEnvelope?.toPayload() ?: return null
        return runCatching {
            val secret = cipher.openInviteSecretEnvelope(own, invite.chatId.bytes, invite.id.bytes, payload)
            // A secret for another invite would share a link that leads somewhere else.
            check(cipher.inviteId(secret).contentEquals(invite.id.bytes))
            InviteLink.url(secret)
        }.getOrNull()
    }

    companion object {
        /** How long Manage Invites keeps showing a link after it stops letting people in (spec Open 9). */
        val InactiveShownFor: Duration = 30.days

        internal fun currentOf(list: List<HostInvite>, viewer: ID?): HostInvite? =
            list.firstOrNull { it.isActive && it.canShare && it.invite.createdBy == viewer }

        /**
         * Manage Invites' sections: ACTIVE links, then the rest, each newest first. An inactive link
         * is hidden once [InactiveShownFor] has passed since it ended, which for an expired link is
         * its expiry and otherwise, since the contract records no revoke or exhaust time, its
         * creation.
         */
        fun sections(list: List<HostInvite>, now: Instant): Pair<List<HostInvite>, List<HostInvite>> {
            val (active, inactive) = list.partition { it.isActive }
            val shown = inactive.filter { item ->
                val ended = when (item.invite.status) {
                    Invite.Status.EXPIRED -> item.invite.expiresAt ?: item.invite.createdAt
                    else -> item.invite.createdAt
                }
                now - ended <= InactiveShownFor
            }
            return active to shown
        }

        /** Whether `GetChatInvites` or `RevokeInvite` failed because the viewer can no longer invite. */
        fun Throwable.isLostInviteAccess(): Boolean =
            this is GetChatInvitesError.Denied || this is RevokeInviteError.Denied

        // The server answered, so the token is spent either way and a retry needs a new secret.
        private fun Throwable.isAnswered(): Boolean = when (this) {
            is CreateInviteError.Denied,
            is CreateInviteError.NotFound,
            is CreateInviteError.InvalidExpiresAt,
            is CreateInviteError.TooManyInvites,
            is CreateInviteError.InvalidSignature -> true
            else -> false
        }
    }
}
