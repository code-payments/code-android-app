package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.core.backup.FirstMessagePushAsk
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.core.util.Linkify
import com.flipcash.app.messenger.internal.payment.StartChattingPayer
import com.flipcash.app.messenger.internal.request.CoordinatorDmStarting
import com.flipcash.app.persistence.sources.ChatMetadataDataSource
import com.flipcash.app.persistence.sources.mediator.readFolder
import com.flipcash.services.controllers.ChatController
import com.flipcash.services.models.GetChatError
import com.flipcash.services.models.PagingToken
import com.flipcash.services.models.QueryOptions
import com.flipcash.services.models.chat.ChatFolder
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.IdempotencyKey
import com.flipcash.services.models.chat.RosterSummary
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.chat.GroupRosters
import com.flipcash.shared.chat.HostInvites
import com.flipcash.shared.chat.InviteCreation
import com.flipcash.shared.chat.NoDmChatInitializedException
import com.flipcash.shared.chat.models.LinkCard
import com.flipcash.shared.payments.TipPaymentDelegate
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import com.flipcash.core.R as CoreR

private val DM_POLL = 250.milliseconds

/** Errors a roster read answers with, which are [Throwable]s but not [Exception]s. */
private class RosterReadFailed(cause: Throwable) : Exception(cause.message, cause)

internal class DefaultMentionInviteServices(
    private val userManager: UserManager,
    private val chatController: ChatController,
    private val chatCoordinator: ChatCoordinator,
    private val groupRosters: GroupRosters,
    private val hostInvites: HostInvites,
    private val blocklist: BlocklistCoordinator,
    private val tipPaymentDelegate: TipPaymentDelegate,
    private val payer: StartChattingPayer,
    private val pushAsk: FirstMessagePushAsk,
    private val resources: ResourceHelper,
    private val metadata: ChatMetadataDataSource,
    private val lookUpUser: suspend (LinkCard.User.Identity) -> Result<LinkCard.User.State.Resolved>,
    private val onAddMoney: () -> Unit,
    private val worker: CoroutineContext,
) : MentionInviteServices {

    class Factory @Inject constructor(
        private val userManager: UserManager,
        private val chatController: ChatController,
        private val chatCoordinator: ChatCoordinator,
        private val groupRosters: GroupRosters,
        private val hostInvites: HostInvites,
        private val blocklist: BlocklistCoordinator,
        private val tipPaymentDelegate: TipPaymentDelegate,
        private val payer: StartChattingPayer,
        private val pushAsk: FirstMessagePushAsk,
        private val resources: ResourceHelper,
        private val metadata: ChatMetadataDataSource,
    ) {
        fun create(
            lookUpUser: suspend (LinkCard.User.Identity) -> Result<LinkCard.User.State.Resolved>,
            onAddMoney: () -> Unit,
            worker: CoroutineContext,
        ): MentionInviteServices = DefaultMentionInviteServices(
            userManager, chatController, chatCoordinator, groupRosters, hostInvites, blocklist,
            tipPaymentDelegate, payer, pushAsk, resources, metadata, lookUpUser, onAddMoney, worker,
        )
    }

    override val owner: ID? get() = userManager.accountId

    override suspend fun person(username: String): MentionInvitePerson? =
        lookUpUser(LinkCard.User.Identity.ByUsername(username)).getOrNull()?.let {
            MentionInvitePerson(userId = it.userId, profile = it.profile, isOwn = it.isOwn)
        }

    override suspend fun membership(user: ID, chat: MentionInviteChat): Membership {
        if (!chat.isPrivate) return Membership.Unknown
        // GroupRosters.load replaces local state and could overwrite a concurrent join.
        val roster = try {
            MentionInviteRules.withinBudget(MentionInviteRules.SEARCH_BUDGET) {
                withContext(worker) { readRoster(chat.id) }
            }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
        // The cached roster can confirm a concurrent join but cannot prove absence.
        val held = withContext(worker) {
            groupRosters.state.value[chat.id].orEmpty().any { it.userId == user }
        }
        return when {
            held || roster?.members?.contains(user) == true -> Membership.Member
            roster?.isWhole == true -> Membership.NotMember
            else -> Membership.Unknown
        }
    }

    override suspend fun isBlocked(user: ID): Boolean = blocklist.observeIsBlocked(user).first()

    override suspend fun existingDm(user: ID): DmLookup {
        val stored = storedDm(user)
        return if (stored == DmLookup.Absent) askServerForDm(user) else stored
    }

    private suspend fun storedDm(user: ID): DmLookup = chatCoordinator.getChatId(user).fold(
        onSuccess = { DmLookup.Found(it) },
        // Only "asked, and there is none" counts as none.
        onFailure = { if (it is NoDmChatInitializedException) DmLookup.Absent else DmLookup.Unavailable },
    )

    // A missing local feed is inconclusive. Only a server NotFound permits payment.
    private suspend fun askServerForDm(user: ID): DmLookup {
        val id = chatCoordinator.generateChatId(user).getOrNull() ?: return DmLookup.Unavailable
        val answer = withTimeoutOrNull(MentionInviteRules.SEARCH_BUDGET) { chatController.getChat(id) }
            ?: return DmLookup.Unavailable
        return answer.fold(
            onSuccess = {
                // There is one the store lacks: fetch it, and a later mention finds it.
                chatCoordinator.refreshFeed()
                DmLookup.Unavailable
            },
            onFailure = {
                if (it is CancellationException) throw it
                if (it is GetChatError.NotFound) DmLookup.Absent else DmLookup.Unavailable
            },
        )
    }

    override suspend fun sharedGroup(user: ID, excluding: ChatId): ChatId? =
        // One budget over the group list and the rosters: both are reads the sender waits on.
        MentionInviteRules.withinBudget(MentionInviteRules.SEARCH_BUDGET) {
            withContext(worker) {
                // Read inbox again to catch chats moved during the archive read.
                val mark = metadata.archiveMark()
                val groups = readGroups(ChatFolder.INBOX) + readGroups(ChatFolder.ARCHIVED) +
                    readGroups(ChatFolder.INBOX)
                val shared = MentionInviteRules.sharedGroup(
                    person = user,
                    candidates = MentionInviteRules.candidates(groups, current = excluding),
                    read = ::readRoster,
                )
                // A second move can hide a group from all three reads.
                check(shared != null || metadata.archiveUnsettledSince(mark).isEmpty()) {
                    "Chats moved between folders during the group search"
                }
                shared
            }
        }

    private suspend fun readGroups(folder: ChatFolder): List<MentionInviteRules.Chat> {
        val chats = checkNotNull(chatController.readFolder(ChatType.GROUP, folder)) {
            "Group list read failed ($folder)"
        }
        return chats.map { MentionInviteRules.Chat(it.chatId, it.type == ChatType.GROUP, it.isPrivate, it.lastActivity) }
    }

    private suspend fun readRoster(chatId: ChatId): MentionInviteRules.RosterRead {
        val members = mutableSetOf<ID>()
        var options = QueryOptions()
        var summary: RosterSummary? = null
        var changed = false
        val asked = mutableSetOf<PagingToken?>()
        while (true) {
            currentCoroutineContext().ensureActive()
            asked += options.token
            val page = chatController.getRoster(chatId, options).getOrElse {
                // Cancellation and fatal errors go on as they are.
                if (it is CancellationException || it is Error) throw it
                throw RosterReadFailed(it)
            }
            page.members.forEach { members += it.userId }
            // A roster that moved between pages can have shifted someone past the reader.
            if (summary != null && summary != page.rosterSummary) changed = true
            summary = page.rosterSummary
            val next = page.pagingToken.takeIf { page.hasMore }
            // More to come with no token, or with one already asked for, ends the read unfinished.
            if (next == null || next in asked) {
                // Count distinct users so a repeated row cannot stand in for a missing one.
                return MentionInviteRules.RosterRead(
                    members, members.size, page.rosterSummary.memberCount, coherent = !changed && !page.hasMore,
                )
            }
            options = options.copy(token = next)
        }
    }

    override suspend fun inviteLink(group: ChatId, canInvite: Boolean): String? {
        if (!canInvite) return Linkify.groupChatInvite(group)
        val session = userManager.accountId ?: return null
        // Loaded first, so a link that already exists is reused instead of a second one minted.
        // Both calls wait on a lock and the network, and the link is signed by whoever is signed in
        // as the request is built, so each is held to the account that asked.
        hostInvites.load(group, onlyAs = session).onFailure { return null }
        // The load suspended: an invite is not minted for whoever signed in meanwhile.
        if (userManager.accountId != session) return null
        return (hostInvites.currentOrCreate(group, onlyAs = session) as? InviteCreation.Created)?.invite?.url
    }

    override suspend fun startDm(recipient: ID, rosterProof: ChatId, idempotencyKey: IdempotencyKey): ChatId? =
        CoordinatorDmStarting(chatCoordinator)
            .startDm(recipient, rosterProof, idempotencyKey)
            .onFailure { trace("failed to start a DM for a mention invite - ${it.message}") }
            .getOrNull()

    override suspend fun post(text: String, to: ChatId, messageId: ClientMessageId): Boolean =
        chatCoordinator.postOnce(to, text, messageId)

    override suspend fun waitForDm(user: ID, timeout: Duration): ChatId? {
        // The payment opened the DM on the server; the feed sync is what brings it here.
        val session = userManager.accountId
        chatCoordinator.refreshFeed()
        return withTimeoutOrNull(timeout) {
            var dm: ChatId? = null
            while (dm == null && userManager.accountId == session) {
                // A lookup that fails here is looked up again: the payment is already made.
                dm = try {
                    (storedDm(user) as? DmLookup.Found)?.chatId
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    null
                }
                if (dm == null) delay(DM_POLL)
            }
            dm
        }
    }

    override fun fee(person: MentionInvitePerson): Flow<Fiat?> =
        tipPaymentDelegate.startChattingFee(person.profile)

    override fun paymentToken(): Flow<Token> = payer.observeSelectedToken()

    override suspend fun pay(person: MentionInvitePerson, quote: PaymentQuote, stillOffered: () -> Boolean) = payer.pay(
        person.userId, quote.fee, ProfileOrigin.Chat, onAddMoney, ::presentShortfall,
        consent = StartChattingPayer.Consent(
            owner = quote.owner,
            mint = quote.mint,
            priceHolds = fee(person).filterNotNull().map { it == quote.fee },
            priceHoldsNow = { tipPaymentDelegate.startChattingFeeNow(person.profile) == quote.fee },
            stillOffered = stillOffered,
        ),
    )

    private fun presentShortfall(shortfall: Fiat) {
        BottomBarManager.showInfo(
            title = resources.getString(CoreR.string.title_collectionShortBy, shortfall.formatted()),
            message = resources.getString(CoreR.string.description_addMoreCashToSendInvite),
            actions = listOf(
                BottomBarAction(text = resources.getString(CoreR.string.action_addMoreCash)) { onAddMoney() },
            ),
            showCancel = true,
        )
    }

    override fun holdPushAsk(owner: Any, held: Boolean) = pushAsk.setHeld(owner, held)
}
