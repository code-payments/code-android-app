package com.flipcash.shared.chat.ui

import com.flipcash.core.resources.Res
import com.flipcash.core.resources.label_chat_media_photo
import com.flipcash.core.resources.label_chat_preview_cash_suffix
import com.flipcash.core.resources.label_chat_preview_receivedCash
import com.flipcash.core.resources.label_chat_preview_senderMessage
import com.getcode.opencode.model.financial.Fiat
import com.flipcash.core.resources.label_chat_preview_sentCash
import com.flipcash.core.resources.label_chat_preview_sharePaid
import com.flipcash.core.resources.label_chat_preview_sharePaid_self
import com.flipcash.core.resources.label_chat_preview_sharePaid_toViewer
import com.flipcash.core.resources.label_sharePayment
import com.flipcash.core.resources.label_sharePayment_noReceiver
import com.flipcash.core.resources.label_sharePayment_self
import com.flipcash.core.resources.label_sharePayment_toViewer
import com.flipcash.core.resources.label_chat_preview_sentCash_bySender
import com.flipcash.core.resources.label_chat_preview_sentMessage
import com.flipcash.core.resources.label_chat_preview_sentRequest
import com.flipcash.core.resources.label_requestEachAmount
import com.flipcash.core.resources.label_chat_preview_sentRequest_bySender
import com.flipcash.core.resources.label_chat_preview_sentRequest_untitled
import com.flipcash.core.resources.label_chat_preview_sentRequest_untitled_bySender
import com.flipcash.core.resources.label_chat_preview_sharedProfile
import com.flipcash.core.resources.label_chat_preview_tippedCash
import com.flipcash.core.resources.label_chat_preview_tippedCash_bySender
import com.flipcash.core.resources.label_inviteLinkPreview
import com.flipcash.core.resources.title_unnamedUser
import com.flipcash.app.core.ui.forViewer
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.services.models.chat.WidgetContent
import com.flipcash.services.models.handle
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.services.models.paymentrequest.PaymentRequestText
import com.flipcash.services.models.paymentrequest.amountEach
import com.flipcash.shared.chat.models.displayText
import com.flipcash.shared.chat.models.namedUsers
import com.flipcash.shared.chat.ChatSummary
import com.flipcash.shared.chat.media.ChatMediaText
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Token
import com.getcode.solana.keys.Mint
import com.getcode.util.resources.ResourceHelper
import com.getcode.utils.hexEncodedString

/**
 * Maps a [ChatSummary] to the presentation [ConversationReference] shared by every
 * conversation-style list (send contacts, tip DMs, …): counterparty identity, a
 * formatted last-message preview, the last-activity timestamp, unread count, and the viewer's
 * own state on the chat.
 *
 * The counterparty ([ConversationReference.displayName]/[ConversationReference.image])
 * is taken from the chat member that isn't [selfId] — used directly by rows with no
 * separate contact (e.g. tip DMs); the send flow ignores those in favour of its matched
 * device contact.
 *
 * The handle rides along with the name because a tip DM counterparty need not have a display
 * name; [ConversationReference.name] is what rows should render.
 *
 * [senderProfiles] names a group's last sender when the roster does not: the feed carries a
 * roster subset that is often only the viewer, so without it a group preview is never attributed.
 * Keyed by user-id hex, as [com.flipcash.shared.chat.ChatCoordinator.observeSenderProfiles] emits.
 *
 * [exchange] restates a payment's amount in the viewer's currency; without one the amount reads in
 * the currency it was sent in.
 *
 * [paymentRequests] supplies the per-person share for a payment request widget's preview; one the
 * device doesn't hold yet previews as nothing until it arrives.
 *
 * [collections] previews a collection by what each member pays, as under the Group Money flag;
 * off, it previews as an untitled request, as it did before.
 */
fun ChatSummary.toConversationReference(
    selfId: ID?,
    tokensByMint: Map<Mint, Token>,
    resources: ResourceHelper,
    senderProfiles: Map<String, UserProfile> = emptyMap(),
    exchange: Exchange? = null,
    paymentRequests: Map<ID, PaymentRequest> = emptyMap(),
    collections: Boolean = false,
): ConversationReference {
    val isGroup = metadata.type == ChatType.GROUP
    val other = metadata.members.firstOrNull { it.userId != selfId }
    return ConversationReference(
        chatId = metadata.chatId,
        // A group has no single counterparty, and passing one would name the row after whichever
        // member happened to be first in a truncated roster.
        userId = other?.userId.takeUnless { isGroup },
        displayName = other?.userProfile?.displayName.takeUnless { isGroup },
        handle = other?.userProfile?.handle.takeUnless { isGroup },
        image = if (isGroup) metadata.picture else other?.userProfile?.profilePicture,
        title = metadata.title,
        isGroup = isGroup,
        chatType = metadata.type,
        lastMessagePreview = formatPreview(selfId, tokensByMint, resources, senderProfiles, exchange, paymentRequests, collections),
        hasMessages = metadata.lastMessage != null,
        // The feed carries the roster size, privacy and the viewer's permissions, so the row needs no
        // fetch of its own. memberCount defaults to 0 for metadata never fetched, which is not 1.
        awaitsInvites = groupAwaitsInvites(
            isGroup = isGroup,
            rosterResolved = true,
            memberCount = metadata.rosterSummary.memberCount,
            canInvite = metadata.viewerState?.permissions?.canInvite == true,
            isPrivate = metadata.isPrivate,
        ),
        lastActivity = metadata.lastActivity,
        unreadCount = unreadCount,
        viewerState = metadata.viewerState,
        markedUnread = markedUnread,
    )
}

/**
 * The sender of a group's last message when nothing on the device can name them yet — neither the
 * roster subset nor [senderProfiles] — so the list can ask for their profile. Null for a DM, for
 * the viewer's own message, and for a sender already named.
 */
fun ChatSummary.unnamedGroupSender(selfId: ID?, senderProfiles: Map<String, UserProfile>): ID? {
    if (metadata.type != ChatType.GROUP) return null
    // A notice has no sender; the users it names are what its preview needs. One per call is
    // enough: the next is asked for when the list re-emits with the first named.
    (metadata.lastMessage?.content?.firstOrNull() as? MessageContent.System)?.let { notice ->
        return notice.namedUsers(selfId).firstOrNull { groupSenderName(it, senderProfiles) == null }
    }
    val senderId = metadata.lastMessage?.senderId ?: return null
    if (senderId == selfId) return null
    return senderId.takeIf { groupSenderName(senderId, senderProfiles) == null }
}

private fun ChatSummary.groupSenderName(senderId: ID, senderProfiles: Map<String, UserProfile>): String? {
    // A blank name counts as missing: a cached member with no profile row maps to an empty one,
    // which would otherwise read as ": gm".
    val fromRoster = metadata.members.firstOrNull { it.userId == senderId }
        ?.userProfile?.displayName?.takeIf { it.isNotBlank() }
    return fromRoster
        ?: senderProfiles[senderId.hexEncodedString()]?.displayName?.takeIf { it.isNotBlank() }
}

private fun ChatSummary.dmMemberName(
    senderId: ID,
    senderProfiles: Map<String, UserProfile>,
    resources: ResourceHelper,
): String {
    groupSenderName(senderId, senderProfiles)?.let { return it }
    val fromRoster = metadata.members.firstOrNull { it.userId == senderId }
        ?.userProfile?.handle?.takeIf { it.isNotBlank() }
    return fromRoster
        ?: senderProfiles[senderId.hexEncodedString()]?.handle?.takeIf { it.isNotBlank() }
        ?: resources.getString(Res.string.title_unnamedUser)
}

/** The payment request the row's preview names, when the last message is one; its share comes from the store. */
fun ChatSummary.previewedPaymentRequestId(): ID? = when (val content = metadata.lastMessage?.content?.firstOrNull()) {
    is MessageContent.Widget -> (content.widget as? WidgetContent.PaymentRequest)?.id
    // A share payment previews with its request's title.
    is MessageContent.Cash -> content.paymentRequestId
    else -> null
}

private fun ChatSummary.formatPreview(
    selfId: ID?,
    tokensByMint: Map<Mint, Token>,
    resources: ResourceHelper,
    senderProfiles: Map<String, UserProfile>,
    exchange: Exchange?,
    paymentRequests: Map<ID, PaymentRequest>,
    collections: Boolean,
): String? {
    val lastMsg = metadata.lastMessage ?: return null
    val isGroup = metadata.type == ChatType.GROUP
    val sentBySelf = lastMsg.senderId != null && lastMsg.senderId == selfId
    // Only a group attributes, and only someone else's message: "You:" already covers the viewer's,
    // and a DM's counterparty is the row's own name. Null when neither the roster subset nor the
    // resolved profiles have the sender yet — an unattributed body is the honest fallback until
    // the profile lands.
    val senderName = if (isGroup && !sentBySelf) {
        lastMsg.senderId?.let { groupSenderName(it, senderProfiles) }
    } else {
        null
    }
    return lastMsg.content.firstOrNull()
        ?.previewText(
            sentBySelf, senderName, isGroup, tokensByMint, resources, exchange, paymentRequests,
            selfId = selfId,
            chatId = metadata.chatId,
            senderId = lastMsg.senderId,
            nameOf = { if (isGroup) groupSenderName(it, senderProfiles) else dmMemberName(it, senderProfiles, resources) },
            collections = collections,
        ) { content ->
            content.displayText(resources, selfId) { groupSenderName(it, senderProfiles) }
        }
}

/**
 * The row's line for one piece of message content, or null when there is nothing worth previewing.
 * Also the pin bar's one-line quote, which passes no attribution.
 *
 * [depth] bounds the reply unwrap below. Nothing the app sends nests a reply inside a reply, but
 * this content arrives off the wire, so a malformed chain must not recurse forever.
 */
fun MessageContent.previewText(
    sentBySelf: Boolean,
    senderName: String?,
    isGroup: Boolean,
    tokensByMint: Map<Mint, Token>,
    resources: ResourceHelper,
    exchange: Exchange?,
    paymentRequests: Map<ID, PaymentRequest>,
    depth: Int = 0,
    /** The viewer and a member's name, for the one preview that names someone besides the sender: a share payment's receiver. */
    selfId: ID? = null,
    /** The chat this preview belongs to, used to validate payment-request ownership against spoofing. */
    chatId: ChatId? = null,
    /** The message's sender id, used in DMs (where [senderName] is null) and to validate request ownership. */
    senderId: ID? = null,
    nameOf: (ID) -> String? = { null },
    /** As on [toConversationReference]. */
    collections: Boolean = false,
    systemText: (MessageContent.System) -> String?,
): String? = when (this) {
    is MessageContent.Text -> {
        val message = text.takeIf { it.isNotEmpty() }
            ?.let { labelInviteLinks(it) { resources.getString(Res.string.label_inviteLinkPreview) } }
        when {
            message == null -> null
            sentBySelf -> resources.getString(Res.string.label_chat_preview_sentMessage, message)
            senderName != null ->
                resources.getString(Res.string.label_chat_preview_senderMessage, senderName, message)
            else -> message
        }
    }

    // A share payment reads as its row does, with "for" in place of the dot. The amount stands
    // alone: the row names no token, and the request's title says what was paid.
    is MessageContent.Cash if paymentRequestId != null -> {
        val paid = (exchange?.let { forViewer(it.preferredRate, it.rates()) } ?: amount)
            .formatted(Fiat.FormattingRule.Truncated)
        val request = paymentRequests[paymentRequestId]
            ?.takeIf { chatId == null || it.requestChatId == chatId }
        // The title shows whenever it can be read, as on iOS.
        val title = request
            ?.let { (it.split?.text as? PaymentRequestText.Plain)?.title }
            ?.takeIf { it.isNotBlank() }
        val receiverName = receiver?.let { nameOf(it) }
        // In a DM `senderName` is null so regular text/cash previews don't repeat the row title;
        // resolve the counterpart here so an incoming DM payment previews instead of blanking.
        val payerName = senderName ?: senderId?.takeUnless { isGroup }?.let(nameOf)
        when {
            sentBySelf && title != null -> resources.getString(Res.string.label_chat_preview_sharePaid_self, paid, title)
            sentBySelf -> resources.getString(Res.string.label_sharePayment_self, paid)
            payerName == null -> null
            receiver != null && receiver == selfId -> if (title != null) {
                resources.getString(Res.string.label_chat_preview_sharePaid_toViewer, payerName, paid, title)
            } else {
                resources.getString(Res.string.label_sharePayment_toViewer, payerName, paid)
            }
            receiverName == null -> resources.getString(Res.string.label_sharePayment_noReceiver, payerName, paid)
            title != null -> resources.getString(Res.string.label_chat_preview_sharePaid, payerName, receiverName, paid, title)
            else -> resources.getString(Res.string.label_sharePayment, payerName, receiverName, paid)
        }
    }

    is MessageContent.Cash -> {
        val formatted = (exchange?.let { forViewer(it.preferredRate, it.rates()) } ?: amount).formatted()
        // The reserve is branded "Dollars", so naming it reads as "$1.00 of Dollars" —
        // the amount alone already says it. Every other token still gets named.
        val name = if (mint == Mint.usdf) {
            ""
        } else {
            tokenName.ifBlank { tokensByMint[mint]?.name.orEmpty() }
        }
        val label = if (name.isNotBlank()) {
            resources.getString(Res.string.label_chat_preview_cash_suffix, formatted, name)
        } else {
            formatted
        }
        // "You received" does not carry over: in a DM the cash came to the viewer, in a group it
        // went to the group and the viewer may have got none of it. So a group message from anyone
        // but the viewer previews as the amount alone — named when the roster subset has the
        // sender, bare when it does not.
        if (senderName != null) {
            val previewRes = when (action) {
                MessageContent.Cash.Action.TIPPED -> Res.string.label_chat_preview_tippedCash_bySender
                MessageContent.Cash.Action.SENT -> Res.string.label_chat_preview_sentCash_bySender
            }
            resources.getString(previewRes, senderName, label)
        } else if (isGroup && !sentBySelf) {
            label
        } else {
            val previewRes = when (action) {
                MessageContent.Cash.Action.TIPPED ->
                    if (sentBySelf) Res.string.label_chat_preview_tippedCash else Res.string.label_chat_preview_receivedCash
                MessageContent.Cash.Action.SENT ->
                    if (sentBySelf) Res.string.label_chat_preview_sentCash else Res.string.label_chat_preview_receivedCash
            }
            resources.getString(previewRes, label)
        }
    }

    // A reply wraps what the sender actually typed, so it previews as that content would have
    // without the citation. The row has no room to say what was cited, and the reply's own body is
    // the part that changed. The "You:" prefix comes from the inner content, so it lands once
    // rather than once per layer.
    is MessageContent.Reply -> if (depth >= MAX_REPLY_UNWRAP_DEPTH) {
        null
    } else {
        content.firstOrNull()
            ?.previewText(sentBySelf, senderName, isGroup, tokensByMint, resources, exchange, paymentRequests, depth + 1, selfId, chatId, senderId, nameOf, collections, systemText)
    }

    // The feed carries the newest message that still has content, so a tombstone only
    // reaches here when every message in the chat is deleted — and then there is nothing
    // to preview.
    is MessageContent.Deleted -> null
    is MessageContent.Encrypted -> null

    // The caption, else "Photo", behind the camera emoji; prefixed like a typed message.
    is MessageContent.Media -> {
        val caption = caption?.text?.let { labelInviteLinks(it) { resources.getString(Res.string.label_inviteLinkPreview) } }
        val message = ChatMediaText.preview(caption, resources.getString(Res.string.label_chat_media_photo))
        when {
            sentBySelf -> resources.getString(Res.string.label_chat_preview_sentMessage, message)
            senderName != null ->
                resources.getString(Res.string.label_chat_preview_senderMessage, senderName, message)
            else -> message
        }
    }
    // The notice's own words, with no You: prefix and no sender name; it has no sender.
    is MessageContent.System -> systemText(this)

    // A widget this client can't draw previews as nothing, as an undecryptable message does.
    is MessageContent.Widget -> when (val widget = widget) {
        is WidgetContent.ShareProfile -> resources.getString(Res.string.label_chat_preview_sharedProfile)
        // Who sent it and its title; a title that can't be opened drops the "for" part. A
        // collection has no title, so what each member pays stands in for it.
        is WidgetContent.PaymentRequest -> paymentRequests[widget.id]?.let { request ->
            // Match the transcript's ownership rule: reject a widget referencing another chat's
            // request or a request created by someone other than this message's sender.
            if (chatId != null && request.requestChatId != chatId) return@let null
            if (senderId != null && request.creator != senderId) return@let null
            // A DM request has one payer, so it reads "$10", with no "each", and previews whatever
            // the Group Money flag says.
            val each = request.collection?.amountEach?.takeIf { collections || request.isDm }?.let { amount ->
                val shown = (exchange?.let { amount.forViewer(it.preferredRate, it.rates()) } ?: amount)
                val text = shown.formatted(Fiat.FormattingRule.Truncated)
                if (request.isDm) text else resources.getString(Res.string.label_requestEachAmount, text)
            }
            val title = each ?: (request.split?.text as? PaymentRequestText.Plain)?.title?.takeIf { it.isNotBlank() }
            val rawRequester = senderName ?: senderId?.takeUnless { isGroup }?.let(nameOf)
            val requesterName = if (request.isDm) {
                rawRequester?.trim()?.let { it.substringBefore(' ').ifEmpty { it } }
            } else {
                rawRequester
            }
            when {
                sentBySelf && title != null -> resources.getString(Res.string.label_chat_preview_sentRequest, title)
                sentBySelf -> resources.getString(Res.string.label_chat_preview_sentRequest_untitled)
                requesterName != null && title != null ->
                    resources.getString(Res.string.label_chat_preview_sentRequest_bySender, requesterName, title)
                requesterName != null ->
                    resources.getString(Res.string.label_chat_preview_sentRequest_untitled_bySender, requesterName)
                else -> null
            }
        }
        WidgetContent.Unsupported -> null
    }

    // Previews as nothing, as an unsupported widget does.
    MessageContent.Unsupported -> null
}

private const val MAX_REPLY_UNWRAP_DEPTH = 4
