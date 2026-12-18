package com.flipcash.app.messenger.internal

import androidx.compose.foundation.text.input.TextFieldState
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.messenger.internal.request.PendingDmStart
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.getcode.opencode.model.core.ID

/**
 * What the ordinary conversation knows while it draws a DM that exists only on this device.
 *
 * It is state on the real conversation, not a second screen: the subject, the composer text and
 * every control come from the same place they do for a started chat. The one thing missing is a
 * chat id, so nothing that needs one runs until [startedChatId] is set, and the first send is
 * what sets it.
 */
internal data class PendingDmState(
    val recipient: ID,
    /** Where the one-time `StartChat` is. [PendingDmStart.State.Started] stays locked. */
    val phase: PendingDmStart.State = PendingDmStart.State.Idle,
    /**
     * The chat the first send started, once it has. The conversation replaces this route with
     * that chat when it is on top; while another screen is (the recipient's profile), the
     * replacement waits for it, so a send that settles meanwhile never swaps the profile out.
     */
    val startedChatId: ChatId? = null,
    /** Opened from the group avatar tray: its first send may carry cash and photos, not just text. */
    val firstContent: Boolean = false,
) {
    /** Whether a first send is running or done, so another would queue the text twice. */
    val locked: Boolean
        get() = phase == PendingDmStart.State.Starting || phase == PendingDmStart.State.Started

    val failed: Boolean get() = phase == PendingDmStart.State.Failed

    /** Whether the cash and attachment controls work: a tray-opened DM that has not sent yet. */
    val takesFirstContent: Boolean get() = firstContent && !locked
}

/** The recipient as a tip counterparty known by name alone, until their profile resolves. */
internal fun AppRoute.Messaging.PendingDm.seedParticipant(): ChatParticipant.TipUser =
    ChatParticipant.TipUser(
        userId = recipient,
        profile = UserProfile(
            displayName = recipientName,
            socialAccounts = emptyList(),
            phoneNumber = null,
            email = null,
            userId = recipient,
        ),
    )

/** The state a conversation opens with for [this], drawn like an ordinary tip DM. */
internal fun ChatViewModel.State.seededFor(dm: AppRoute.Messaging.PendingDm): ChatViewModel.State =
    copy(
        subject = ChatSubject.TipUser(dm.seedParticipant()),
        chatType = ChatType.TIP_DM,
        resolveState = ChatViewModel.ResolveState.Resolved,
        // Held by the view model, which outlives a trip to the profile, so the draft does too.
        chatInputState = TextFieldState(initialText = dm.draft),
        pending = PendingDmState(dm.recipient, firstContent = dm.fromTray),
    )
