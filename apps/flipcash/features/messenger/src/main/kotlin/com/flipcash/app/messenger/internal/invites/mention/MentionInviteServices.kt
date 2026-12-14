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

/** The chat a message was sent in. */
internal data class MentionInviteChat(
    val id: ChatId,
    val isGroup: Boolean,
    val isPrivate: Boolean,
    /** Whether the sender may mint the group's invite link; a guest sends its plain link. */
    val canInvite: Boolean,
)

/** The person a handle resolved to. */
internal data class MentionInvitePerson(
    val userId: ID,
    val profile: UserProfile,
    val isOwn: Boolean,
)

internal enum class Membership { Member, NotMember, Unknown }

/** The answer to "is there already a DM?", keeping "no" apart from "couldn't tell". */
internal sealed interface DmLookup {
    data class Found(val chatId: ChatId) : DmLookup
    data object Absent : DmLookup
    data object Unavailable : DmLookup
}

/** What the paid tray was showing when the sender swiped. */
internal data class PaymentQuote(
    /** The account the offer was raised for. */
    val owner: ID,
    /** The token on the selector; null when none had loaded. */
    val mint: Mint?,
    val fee: Fiat,
)

/** Everything the offers controller reads and does, so its rules run without the app behind them. */
internal interface MentionInviteServices {

    /** The signed-in account, or null when there is none. */
    val owner: ID?

    /** Null when the handle resolves to nobody or the lookup fails. */
    suspend fun person(username: String): MentionInvitePerson?

    /** [Membership.Unknown] whenever the whole member set could not be read. */
    suspend fun membership(user: ID, chat: MentionInviteChat): Membership

    suspend fun isBlocked(user: ID): Boolean

    /** Whether the sender already has a DM with [user]. Only [DmLookup.Absent] may lead to a payment. */
    suspend fun existingDm(user: ID): DmLookup

    /** A private group other than [excluding] that lists [user], or null. Throws when it can't tell. */
    suspend fun sharedGroup(user: ID, excluding: ChatId): ChatId?

    /** The link to send, or null when it could not be made. */
    suspend fun inviteLink(group: ChatId, canInvite: Boolean): String?

    /** Opens a DM free through [rosterProof]; null when refused or the call failed. */
    suspend fun startDm(recipient: ID, rosterProof: ChatId, idempotencyKey: IdempotencyKey): ChatId?

    /**
     * Sends [text] once. A send that fails leaves no message behind, and a retry with the same
     * [messageId] sends nothing the server already has.
     */
    suspend fun post(text: String, to: ChatId, messageId: ClientMessageId): Boolean

    /** The DM with [user], waited for up to [timeout]; null when it never appeared. */
    suspend fun waitForDm(user: ID, timeout: Duration): ChatId?

    /** The fee to start a chat with [person], null while it is not known. */
    fun fee(person: MentionInvitePerson): Flow<Fiat?>

    /** The token a payment comes out of, which the sender may change. */
    fun paymentToken(): Flow<Token>

    /**
     * Pays to open the DM, refusing unless [quote] and [stillOffered] still hold as the money
     * leaves. Failures are read with [MentionInviteRules.classify].
     */
    suspend fun pay(
        person: MentionInvitePerson,
        quote: PaymentQuote,
        stillOffered: () -> Boolean,
    ): Result<ChatId?>

    /** Keeps the first-message push ask back while [owner] is looking up or showing a paid tray. */
    fun holdPushAsk(owner: Any, held: Boolean)
}
