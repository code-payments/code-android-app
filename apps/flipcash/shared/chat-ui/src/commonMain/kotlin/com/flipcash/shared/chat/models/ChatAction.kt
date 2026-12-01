package com.flipcash.shared.chat.models

import androidx.compose.runtime.staticCompositionLocalOf
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.core.ID
import com.getcode.solana.keys.Mint

sealed interface ChatAction {
    data class RetryMessage(val bubble: ChatListItem.ContentBubble) : ChatAction

    /**
     * Opens the full-screen viewer for the photo [bubble] carries.
     *
     * [set] is the photos of the card stack [bubble] fronts, oldest first, for the viewer to page
     * through; a photo that stands alone is its own set of one and shows no counter.
     */
    data class OpenPhoto(
        val bubble: ChatListItem.ContentBubble,
        val set: List<ChatListItem.ContentBubble> = listOf(bubble),
    ) : ChatAction
    data class AdvanceReadPointer(val messageId: Long) : ChatAction
    /** Opens a currency's info screen. */
    data class ViewToken(val mint: Mint) : ChatAction

    /** Opens who a group send ([ChatListItem.ContentBubble] with a multi-receiver cash) paid. */
    data class ViewGroupSend(val bubble: ChatListItem.ContentBubble) : ChatAction

    /** The receiver tapped Send Back under the opening payment in [messageId]. */
    data class SendBack(val messageId: Long) : ChatAction

    /**
     * The group gate's Buy: opens the buy screen for [mint] straight away, so the reader comes back
     * to the gate once the buy lands. The gate sends [AddCash] instead when nothing they hold can
     * pay for it.
     */
    data class BuyGateToken(val mint: Mint) : ChatAction

    /**
     * Opens the add-cash flow — the group gate's answer to a balance rule any holding satisfies,
     * or one on the reserve, where there is no other token to buy, and to a buy no single held
     * balance can pay for.
     */
    data object AddCash : ChatAction

    /** Opens the DM encryption explainer, from the transcript's Encrypted marker. */
    data object OpenEncryptionInfo : ChatAction

    /**
     * Opens the group a link card names, pushed over this chat so Back returns here. The pushed
     * screen gates itself; a card never joins or buys on the reader's behalf.
     *
     * [resolved] is whether the card has fetched the group's public record. A resolved card opens
     * the group's profile, a card still loading or unavailable opens the chat itself.
     */
    data class OpenGroup(val chatId: ChatId, val resolved: Boolean) : ChatAction

    /**
     * Opens the person a link card names: their DM, pushed over this chat so Back returns here, or
     * the reader's own tip card when [isOwn]. [profile] is carried because the DM's header renders
     * from it on the first frame. A card never pays the DM's fee on the reader's behalf; the DM's
     * own fee sheet asks for it.
     */
    data class OpenUser(val userId: ID, val profile: UserProfile, val isOwn: Boolean) : ChatAction

    /**
     * Opens the person a tapped name in a system notice names. Where [OpenUser] arrives with the
     * profile a card already resolved, a notice carries the id alone.
     */
    data class OpenUserById(val userId: ID, val isOwn: Boolean) : ChatAction

    /**
     * Opens whoever a tapped `@handle` names. Only the handle travels: nothing is looked up until
     * the tap, and the handler decides where it leads once it has.
     */
    data class OpenMention(val username: String) : ChatAction

    /**
     * Shares the profile a share-profile widget describes, from its Share button. The widget
     * carries only a handle; [userId] is the id of the profile that handle resolved to.
     */
    data class ShareProfile(
        val userId: ID,
        val username: String,
        val displayName: String?,
    ) : ChatAction
    data object ViewProfile : ChatAction

    /**
     * Opens the profile of the member who sent a bubble, from their picture in the gutter.
     *
     * Separate from [ViewProfile], which opens whoever the chat itself is with. A group is
     * with no one, so the only profile reachable from its transcript is a sender's, and the
     * id is how the handler finds them — the profile it needs is the one the transcript
     * already resolved to draw this picture.
     */
    data class ViewMemberProfile(val userId: ID) : ChatAction

    /** Joins the group this screen is showing. */
    data object JoinChat : ChatAction

    /**
     * Adds [bubble] to the selection, or removes it if it is already selected.
     *
     * The bubble travels whole rather than as an id because the selection bar needs what the
     * transcript already resolved — the capability set and the body to copy or edit — and re-reading
     * it from the paging list would mean deciding availability at the menu instead.
     */
    data class ToggleSelection(val bubble: ChatListItem.ContentBubble) : ChatAction

    /**
     * Presents only the quick reaction strip over [bubble], as a double tap does: the lift and
     * backdrop a long-press gives, with no selection bar or actions. Dismissed like a selection.
     */
    data class PresentReactionStrip(val bubble: ChatListItem.ContentBubble) : ChatAction

    /** Leaves selection mode without acting on anything. */
    data object ClearSelection : ChatAction

    /** Abandons an edit in progress, as a tap on the backdrop behind the edited message does. */
    data object CancelEdit : ChatAction

    /**
     * Scrolls the transcript to the message a quote cites. [fromMessageId] is the message the quote
     * sits in, which the jump-to-bottom button returns to.
     */
    data class JumpToMessage(val messageId: Long, val fromMessageId: Long) : ChatAction

    /** Opens the composer's reply strip for [bubble]. */
    data class ReplyTo(val bubble: ChatListItem.ContentBubble) : ChatAction

    /** Takes the reply strip back down, leaving the draft where it is. */
    data object CancelReply : ChatAction

    /**
     * The reader tapped a cash voucher.
     *
     * Not a request to claim it. The handler decides whether [url] opens at all — a non-member
     * reading a group is told to join first — and when it does, the link leaves through the URL
     * handler and comes back as a deeplink, which is what keeps the card path off the claim path.
     * [entropy] is the chat noting which link left from here, because that is the one thing lost at
     * that boundary — a claim arrives back knowing an entropy and nothing about a transcript.
     */
    data class CashLinkOpened(val entropy: String, val url: String) : ChatAction

    /**
     * Toggles the viewer's reaction with [emoji] on [messageId] — a tap on a pill, on a quick-strip
     * entry, or a pick from the full picker all resolve to this one action. [fromStrip] is true
     * only for the quick strip above a selected bubble, whose tap also exits selection mode.
     */
    data class ToggleReaction(
        val messageId: Long,
        val emoji: String,
        val fromStrip: Boolean = false,
    ) : ChatAction

    /** Opens the full emoji picker for [messageId], from the pill row's or the quick strip's "+". */
    data class OpenReactionPicker(val messageId: Long) : ChatAction

    /** Opens the Paid Reactions sheet for the viewer's own reactions on [messageId], from the pill row's "$". */
    data class OpenBoost(val messageId: Long) : ChatAction

    /** Opens who-reacted for [messageId], from a long-press on one of its pills. */
    data class OpenReactors(val messageId: Long) : ChatAction

    /**
     * Asks the coordinator to refresh reaction state for [messageIds] — the transcript's own
     * refresh-on-paging hook (see `ReactionRefreshPlanner`), not a reader gesture. The transcript
     * decides when and which ids; this only carries the request down to the viewmodel that owns
     * the coordinator. [newestWindow] marks the newest-window ask made on open and resume, which
     * the viewmodel drops once when the open loaded a newest page that already carried them.
     */
    data class RefreshReactionIds(
        val messageIds: List<Long>,
        val newestWindow: Boolean = false,
    ) : ChatAction
}

typealias ChatActionHandler = (ChatAction) -> Unit

val LocalChatActionHandler = staticCompositionLocalOf<ChatActionHandler> { {} }
