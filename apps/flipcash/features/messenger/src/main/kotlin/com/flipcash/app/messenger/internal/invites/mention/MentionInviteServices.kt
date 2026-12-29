package com.flipcash.app.messenger.internal.invites.mention

import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ClientMessageId
import com.flipcash.services.models.chat.IdempotencyKey
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration

internal data class MentionInviteChat(val id: ChatId, val isGroup: Boolean, val isPrivate: Boolean, val canInvite: Boolean)
internal data class MentionInvitePerson(val userId: ID, val profile: UserProfile, val isOwn: Boolean)
internal enum class Membership { Member, NotMember, Unknown }

/** The answer to "is there already a DM?", keeping "no" apart from "couldn't tell". */
internal sealed interface DmLookup {
    data class Found(val chatId: ChatId) : DmLookup
    data object Absent : DmLookup
    data object Unavailable : DmLookup
}

/** What the sender saw at swipe time. */
internal data class PaymentQuote(val owner: ID, val mint: Mint?, val fee: Fiat)

internal interface MentionInviteServices {
    val owner: ID?
    suspend fun person(username: String): MentionInvitePerson?
    suspend fun membership(user: ID, chat: MentionInviteChat): Membership
    suspend fun isBlocked(user: ID): Boolean
    suspend fun existingDm(user: ID): DmLookup

    /** A failed search throws. Only a successful search may return null and allow a paid start. */
    suspend fun sharedGroup(user: ID, excluding: ChatId): ChatId?
    suspend fun inviteLink(group: ChatId, canInvite: Boolean): String?
    suspend fun startDm(recipient: ID, rosterProof: ChatId, idempotencyKey: IdempotencyKey): ChatId?
    suspend fun post(text: String, to: ChatId, messageId: ClientMessageId): Boolean
    suspend fun waitForDm(user: ID, timeout: Duration): ChatId?

    fun fee(person: MentionInvitePerson): Flow<Fiat?>
    fun paymentToken(): Flow<Token>
    suspend fun pay(person: MentionInvitePerson, quote: PaymentQuote, stillOffered: () -> Boolean): Result<ChatId?>
    fun holdPushAsk(owner: Any, held: Boolean)
}
