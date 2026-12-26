package com.flipcash.shared.transactionhistory.internal

import com.flipcash.shared.transactionhistory.generated.resources.Res
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_convert
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_receivedFrom
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_sentTo
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_sentBack
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_sentBackTo
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_tipFrom
import com.flipcash.app.core.feed.ActivityFeedMessageWithToken
import com.getcode.solana.keys.Mint
import com.flipcash.app.core.feed.MessageMetadata
import com.flipcash.app.core.feed.MessageSubstitution
import com.flipcash.services.models.BoostedReaction
import com.flipcash.services.models.RequestedPayment
import com.flipcash.services.models.ReturnedPayment
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.transactionhistory.TransactionAvatar
import com.flipcash.shared.transactionhistory.TransactionListItem
import com.flipcash.shared.transactionhistory.convertOf
import com.flipcash.shared.transactionhistory.settlement
import com.getcode.opencode.mapper.Mapper
import com.getcode.opencode.model.core.ID
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.hexEncodedString
import javax.inject.Inject
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_boostFrom
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_boostReceived
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_boosted
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_boostedFor
import com.flipcash.shared.transactionhistory.generated.resources.title_activity_boostedIn

/**
 * Maps a feed item to a presentation item, resolving the counterparty avatar and title from the
 * observed [profiles] cache (keyed by user-id hex). Pure and synchronous — no I/O — so it is safe
 * inside the paging transform; profiles arrive reactively as the cache is observed, so a
 * not-yet-cached counterparty simply resolves later when its profile lands.
 */
internal class TransactionItemMapper @Inject constructor(
    private val resources: ResourceHelper,
): Mapper<Pair<ActivityFeedMessageWithToken, Map<String, UserProfile>>, TransactionListItem> {
    override fun map(from: Pair<ActivityFeedMessageWithToken, Map<String, UserProfile>>): TransactionListItem {
        val (source, profiles) = from
        val msg = source.message
        val meta = msg.metadata
        val token = source.token

        val counterparty = userIdOf(meta)?.let { profiles[it.hexEncodedString()] }
        val convert = convertOf(meta)
        val avatar: TransactionAvatar = when {
            // A face says who, not what, so the mint rides along as a badge (see [badgeToken]).
            counterparty != null -> TransactionAvatar.Profile(counterparty, badgeToken = token)
            // A convert always draws both sides, even before both tokens have resolved.
            convert != null -> TransactionAvatar.SwapTokens(from = token, to = source.toToken)
            (hasNoCounterparty(meta) || isUnidentifiedBill(meta)) && token != null ->
                TransactionAvatar.TokenIcon(token)
            // Also person-shaped — a named counterparty whose profile hasn't landed yet — so it
            // carries the badge too, and the row gains only the face when the profile resolves.
            else -> TransactionAvatar.Generic(badgeToken = token)
        }

        val chatId = groupChatIdOf(meta)

        val prefix: String? = when {
            meta == null -> null
            meta.isOutgoing -> "-"
            else -> "+"
        }

        return TransactionListItem(
            // Full hex of the message id — NOT `id.uuid.toString()`: `ID.uuid` is null for any id
            // that isn't exactly 16 bytes (activity ids aren't), so uuid.toString() collapses EVERY
            // row to the literal key "null". Duplicate keys wedge the LazyColumn under the app's
            // SharedTransitionLayout lookahead (whole-app freeze as a duplicate-keyed row scrolls in).
            id = msg.id.hexEncodedString(),
            messageId = msg.id,
            title = convertTitle(resources, source)
                ?: boostTitle(resources, meta, counterparty, source.boostChatName)
                ?: returnTitle(resources, meta, counterparty)
                ?: resolveTitle(resources, meta, msg.text, msg.textSubstitutions, counterparty, profiles),
            timestamp = msg.timestamp,
            avatar = avatar,
            signedAmountPrefix = prefix,
            amount = msg.amount,
            fee = convert?.fee,
            settlement = (meta as? MessageMetadata.WithdrewCrypto)?.settlement(msg.state),
            leavesAsUsdc = (meta as? MessageMetadata.WithdrewCrypto)?.let { withdrawal ->
                withdrawal.swapMetadata?.let { it.toMint == Mint.usdc }
                    ?: (msg.amount?.mint.let { it == Mint.usdc || it == Mint.usdf })
            } == true,
            canCancel = (meta as? MessageMetadata.IndirectlySentCrypto)?.canCancel == true,
            returnChatId = returnedPaymentOf(meta)?.chatId,
            chatId = chatId,
            chatName = source.chatName?.takeIf { chatId != null && it.isNotBlank() },
            chatPicture = source.chatPicture
                ?.takeIf { chatId != null && !source.chatName.isNullOrBlank() },
            counterpartyName = counterparty?.displayName?.takeIf { it.isNotBlank() },
        )
    }
}

/**
 * The group chat an entry happened in: the chat a boost was sent in, or the one a request payment
 * paid into. Null for everything else, a send-back included: its chat is the DM it was paid in.
 */
internal fun groupChatIdOf(meta: MessageMetadata?): ChatId? =
    boostedReactionOf(meta)?.chatId ?: requestedPaymentOf(meta)?.chatId

/**
 * A convert spans two mints, so its row reads as the exchange itself — "USDF → Dad Cash" — rather
 * than the server's bare verb ("Converted"), which says nothing about either side.
 *
 * Returns null for anything that isn't a convert, and for a convert whose tokens haven't both
 * resolved yet: token metadata arrives reactively, so the server text shows until it lands.
 */
private fun convertTitle(
    resources: ResourceHelper,
    source: ActivityFeedMessageWithToken,
): String? {
    convertOf(source.message.metadata) ?: return null
    val from = source.token?.name?.takeIf { it.isNotBlank() } ?: return null
    val to = source.toToken?.name?.takeIf { it.isNotBlank() } ?: return null
    return resources.getString(Res.string.title_activity_convert, from, to)
}

/**
 * The title of a payment that boosted a reaction, or null when [meta] carries no boost.
 *
 * The boost wins over every other title, the tip verb and the server's substitutions included, and
 * it never falls back to the server text: while the counterparty's name is unresolved the row reads
 * the no-name form, then gains the name when the profile lands.
 *
 * A split boost has no counterparty at all, so it is named for the chat it was sent in instead.
 * [chatName] is only consulted then; a one-payee boost whose profile hasn't landed yet stays
 * nameless rather than borrowing the chat's name.
 */
internal fun boostTitle(
    resources: ResourceHelper,
    meta: MessageMetadata?,
    counterparty: UserProfile?,
    chatName: String?,
): String? {
    val boost = boostedReactionOf(meta) ?: return null
    val emoji = boost.emoji.value
    val name = counterparty?.displayName?.takeIf { it.isNotBlank() }
    val isReceived = meta is MessageMetadata.ReceivedCrypto
    val chat = chatName?.takeIf { it.isNotBlank() && isSplitBoost(meta) }
    return when {
        isReceived && name != null -> resources.getString(Res.string.title_activity_boostFrom, emoji, name)
        isReceived -> resources.getString(Res.string.title_activity_boostReceived, emoji)
        name != null -> resources.getString(Res.string.title_activity_boostedFor, emoji, name)
        chat != null -> resources.getString(Res.string.title_activity_boostedIn, emoji, chat)
        else -> resources.getString(Res.string.title_activity_boosted, emoji)
    }
}

internal fun boostedReactionOf(meta: MessageMetadata?): BoostedReaction? = when (meta) {
    is MessageMetadata.DirectlySentCrypto -> meta.boostedReaction
    is MessageMetadata.ReceivedCrypto -> meta.boostedReaction
    else -> null
}

/**
 * The title of a payment that sent back a DM's opening payment, or null when [meta] carries no
 * return or the counterparty's name is not known yet, so the row falls back to the server's title.
 */
private fun returnTitle(
    resources: ResourceHelper,
    meta: MessageMetadata?,
    counterparty: UserProfile?,
): String? {
    if (returnedPaymentOf(meta) == null) return null
    val name = counterparty?.displayName?.takeIf { it.isNotBlank() } ?: return null
    return when (meta) {
        is MessageMetadata.DirectlySentCrypto -> resources.getString(Res.string.title_activity_sentBackTo, name)
        is MessageMetadata.ReceivedCrypto -> resources.getString(Res.string.title_activity_sentBack, name)
        else -> null
    }
}

internal fun returnedPaymentOf(meta: MessageMetadata?): ReturnedPayment? = when (meta) {
    is MessageMetadata.DirectlySentCrypto -> meta.returnedPayment
    is MessageMetadata.ReceivedCrypto -> meta.returnedPayment
    else -> null
}

internal fun requestedPaymentOf(meta: MessageMetadata?): RequestedPayment? = when (meta) {
    is MessageMetadata.DirectlySentCrypto -> meta.requestedPayment
    is MessageMetadata.ReceivedCrypto -> meta.requestedPayment
    else -> null
}

/** A boost that paid both the message's sender and the group's creator names neither. */
internal fun isSplitBoost(meta: MessageMetadata?): Boolean =
    boostedReactionOf(meta) != null && userIdOf(meta) == null && when (meta) {
        is MessageMetadata.DirectlySentCrypto -> meta.phoneNumber == null
        is MessageMetadata.ReceivedCrypto -> meta.phoneNumber == null
        else -> false
    }

/**
 * Resolves the row title.
 *
 * When the server sends indexed placeholders ({0}, {1}, …) it fills them from [substitutions],
 * preferring the observed display name for `UserId` substitutions (server
 * [MessageSubstitution.fallback] otherwise).
 *
 * Otherwise the server sends a bare verb and the client completes it with the counterparty, resolved
 * reactively (the bare verb shows until it lands). The verb is what separates a tip from a plain
 * send — the server picks it from the payment's `ChatMetadata.TipDmPayment.Location`, so a tip-card
 * tip reads "Tipped" and an in-chat send reads "Sent". Peer payments are phrased from it:
 * - sent: "Tipped Sally" for a tip, "Sent to Sally" otherwise;
 * - received: "Tip from Sally" for a tip, "Received from Sally" otherwise.
 *
 * Anything else with a counterparty appends the name to the server verb.
 *
 * Buys/sells/deposits carry no counterparty, so they render the server text verbatim
 * ("Purchased", "Sold", "Added").
 */
private fun resolveTitle(
    resources: ResourceHelper,
    meta: MessageMetadata?,
    text: String,
    substitutions: List<MessageSubstitution>,
    counterparty: UserProfile?,
    profiles: Map<String, UserProfile>,
): String {
    if (substitutions.isNotEmpty()) {
        var result = text
        substitutions.forEachIndexed { index, substitution ->
            val name = when (substitution) {
                is MessageSubstitution.UserId ->
                    profiles[substitution.userId.hexEncodedString()]?.displayName?.takeIf { it.isNotBlank() }
                        ?: substitution.fallback
                is MessageSubstitution.Phone -> substitution.fallback
            }
            result = result.replace("{$index}", name)
        }
        return result
    }

    val counterpartyName = counterparty?.displayName?.takeIf { it.isNotBlank() } ?: return text
    val isTip = text.isTipVerb()
    return when (meta) {
        is MessageMetadata.ReceivedCrypto ->
            if (isTip) resources.getString(Res.string.title_activity_tipFrom, counterpartyName)
            else resources.getString(Res.string.title_activity_receivedFrom, counterpartyName)
        is MessageMetadata.DirectlySentCrypto ->
            // "Tipped" already reads as a transitive verb; "Sent" needs the preposition.
            if (isTip) "$text $counterpartyName"
            else resources.getString(Res.string.title_activity_sentTo, counterpartyName)
        else -> "$text $counterpartyName"
    }
}

/**
 * Whether the server's bare verb marks this payment as a tip ("Tip", "Tipped") rather than a plain
 * send ("Sent", "Received"). The activity feed carries no structured tip flag — `activity/v1` models
 * a peer payment only as directly-sent/received crypto — so the verb is the only signal the client
 * gets. Matching it is safe while `localized_text` is English-only; a localized feed would need the
 * distinction promoted into the notification metadata.
 */
internal fun String.isTipVerb(): Boolean = trim().startsWith("tip", ignoreCase = true)

internal fun userIdOf(meta: MessageMetadata?): ID? = when (meta) {
    is MessageMetadata.DirectlySentCrypto -> meta.userId
    is MessageMetadata.ReceivedCrypto -> meta.userId
    else -> null
}

/**
 * Whether this is a bill hand-off — a give or a grab — that names nobody.
 *
 * The two devices never exchange identities during one: the grabber's `RequestToGrabBill` carries a
 * destination token account and nothing else, so when the server also leaves the notification's
 * identifier unset there is no counterparty to resolve, now or later. The row would otherwise keep
 * the generic silhouette forever; the token's own icon at least says what moved.
 *
 * Deliberately narrow: a peer payment whose profile simply hasn't landed yet *does* carry an
 * identifier, so it stays generic and swaps in the real avatar when the profile arrives.
 */
internal fun isUnidentifiedBill(meta: MessageMetadata?): Boolean = when (meta) {
    is MessageMetadata.DirectlySentCrypto -> meta.userId == null && meta.phoneNumber == null
    is MessageMetadata.ReceivedCrypto -> meta.userId == null && meta.phoneNumber == null
    else -> false
}

internal fun hasNoCounterparty(meta: MessageMetadata?): Boolean = when (meta) {
    MessageMetadata.DepositedCrypto,
    is MessageMetadata.WithdrewCrypto,
    MessageMetadata.BoughtToken,
    is MessageMetadata.SwappedCrypto,
    // A cash link is sent to whoever opens it, so it carries a gift-card vault instead of a
    // recipient — there is never a profile to draw, only the token that moved.
    is MessageMetadata.IndirectlySentCrypto,
    MessageMetadata.SoldToken -> true
    else -> false
}

/** Whether an entry debits the user (show a "-" and, if desired, a debit treatment). */
val MessageMetadata.isOutgoing: Boolean
    get() = when (this) {
        is MessageMetadata.DirectlySentCrypto,
        is MessageMetadata.IndirectlySentCrypto,
        is MessageMetadata.WithdrewCrypto,
        MessageMetadata.SoldToken,
        // A swap debits the source mint (the `from` side), so treat it as outgoing.
        is MessageMetadata.SwappedCrypto,
        is MessageMetadata.PaidCrypto -> true
        is MessageMetadata.ReceivedCrypto,
        MessageMetadata.DepositedCrypto,
        MessageMetadata.BoughtToken,
        MessageMetadata.Unknown -> false
    }
