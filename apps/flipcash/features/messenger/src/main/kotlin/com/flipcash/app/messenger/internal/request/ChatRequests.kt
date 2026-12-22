package com.flipcash.app.messenger.internal.request

import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.services.models.UserProfile
import com.flipcash.shared.common.ui.profile.chatterName
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ChatType
import com.flipcash.services.models.paymentrequest.PaymentRequest
import com.flipcash.shared.chat.ui.request.PaymentRequestCards
import com.getcode.opencode.model.core.ID
import com.getcode.utils.hexEncodedString
import kotlin.time.Instant

/**
 * The chat whose request widgets draw as cards: a group, a tip DM, or a chat whose kind is still
 * unknown with no feed row to give it, as one opened from a notification before the feed loads. That one draws as
 * a group until Room says what it is, as iOS draws it, so a stored card is filled on the first frame
 * instead of unsupported until GROUP lands. A chat in the feed has its kind at open, except a
 * contact DM, which waits on the contact lookup and draws no cards meanwhile or after.
 */
internal fun requestCardsChatId(state: ChatViewModel.State): ChatId? =
    state.chatId?.takeIf {
        // A tip DM draws its request cards too: it carries Request/Send requests, whatever the
        // Group Money flag says. A contact DM (end of life) draws none, as before.
        state.chatType == ChatType.GROUP || state.chatType == ChatType.TIP_DM ||
            (state.chatType == ChatType.UNKNOWN && state.feedType == null)
    }

/**
 * The transcript's payment request cards for the chat [requestCardsChatId] names, and the poll that
 * keeps them current while the chat is on screen with the app in the foreground. Null [chatId] (a
 * contact DM, resolving or not) polls nothing and draws request widgets as unsupported.
 */
@Composable
internal fun rememberPaymentRequestCards(
    viewModel: ChatRequestsViewModel,
    chatId: ChatId?,
    onOpen: (ChatId, ID) -> Unit,
    profileOf: (ID) -> UserProfile? = { null },
    onPay: ((ChatId, ID) -> Unit)? = null,
): PaymentRequestCards? {
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(chatId, lifecycleOwner) {
        chatId ?: return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.poll(chatId) }
    }
    chatId ?: return null
    val held by viewModel.held.collectAsStateWithLifecycle()
    val missing by viewModel.missing.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val payers by viewModel.payers.collectAsStateWithLifecycle()
    val viewers by viewModel.ticketViewers.collectAsStateWithLifecycle()
    val open by rememberUpdatedState(onOpen)
    val pay by rememberUpdatedState(onPay)
    val collections = LocalNavBarShell.current == NavBarShell.GroupMoney
    return remember(chatId, held, missing, now, collections, payers, viewers, profileOf) {
        PaymentRequestCards(
            chatId = chatId,
            viewerId = viewModel.viewerId,
            requests = held,
            missing = missing,
            now = now,
            onNeeded = { viewModel.fetchIfAbsent(it, chatId) },
            onOpen = { open(chatId, it) },
            collections = collections,
            payers = payers,
            viewers = viewers,
            onPayersNeeded = viewModel::loadTicketPayers,
            requesterName = { ticketFirstName(profileOf(it)) },
            profileOf = profileOf,
            // A ticket's Pay opens the Pay tray over the chat, whatever the Group Money flag says: a
            // tip DM's ticket ships to every user, and a group collection draws as a ticket only
            // under the flag (see requestCardState), so a flag-off Pay has no group ticket to open.
            onPay = { id -> pay?.invoke(chatId, id) ?: open(chatId, id) },
        )
    }
}

/**
 * Public groups have no private roster, and a private one can arrive after the transcript.
 * The transcript's sender index covers all stored profiles, including payers who have never posted.
 */
internal fun ticketProfiles(
    state: ChatViewModel.State,
    senderProfiles: Map<String, UserProfile>,
): (ID) -> UserProfile? {
    val counterpart = state.participant as? ChatParticipant.TipUser
    if (state.chatType == ChatType.TIP_DM || counterpart != null) {
        return { id -> counterpart?.takeIf { it.userId == id }?.profile }
    }

    fun UserProfile.hasName() = displayName.isNotBlank() || !username.isNullOrBlank()
    val members = buildMap {
        state.knownMembers.forEach { put(it.userId, it.userProfile) }
        state.members.forEach {
            // An incomplete roster entry must not hide a name the transcript already has.
            if (it.userProfile.hasName()) put(it.userId, it.userProfile)
            else putIfAbsent(it.userId, it.userProfile)
        }
    }
    return { id ->
        val member = members[id]
        if (member?.hasName() == true) member else senderProfiles[id.hexEncodedString()] ?: member
    }
}

/** The ticket's "From" name: the first word of [profile]'s display name or handle, else null. */
internal fun ticketFirstName(profile: UserProfile?): String? =
    profile?.let { chatterName(it.displayName, it.username, "") }
        ?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() }

/** What the request deck under a group chat's title draws: [cards] front first, at [now]. */
internal class RequestDeck(
    val cards: List<PaymentRequest>,
    val now: Instant,
    val expanded: Boolean,
)

/**
 * The deck for [chatId], pointed at the chat before it is read so requests already held are there
 * on the first frame. Null with Group Money on, where a collection is reached only from its bubble:
 * the chat then attaches and collects nothing, and nothing draws under its title.
 */
@Composable
internal fun rememberRequestDeck(viewModel: ChatRequestsViewModel, chatId: ChatId?): RequestDeck? {
    if (LocalNavBarShell.current == NavBarShell.GroupMoney) return null
    remember(chatId) { chatId?.also(viewModel::attach) }
    val deck by viewModel.deck.collectAsStateWithLifecycle()
    val expanded by viewModel.expanded.collectAsStateWithLifecycle()
    val now by viewModel.now.collectAsStateWithLifecycle()
    val cards = remember(deck) { deck.filter { it.deckTitle != null } }
    return RequestDeck(cards = cards, now = now, expanded = expanded)
}
