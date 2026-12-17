package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.flipcash.app.core.chat.ChatParticipant
import com.flipcash.app.core.chat.ChatStep
import com.flipcash.app.core.chat.ProfileOrigin
import com.flipcash.app.messenger.internal.ChatSubject
import com.flipcash.app.messenger.internal.ChatViewModel
import com.flipcash.app.messenger.internal.MemberModerationViewModel
import com.flipcash.services.models.chat.ViewerState
import com.getcode.navigation.flow.flowSharedViewModel
import com.getcode.opencode.model.core.ID
import com.flipcash.app.messenger.internal.MentionDestination
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * What tapping a member's picture or row opens, anywhere in a chat: their tray, or for the viewer's
 * own picture the full profile. [origin] is the one View Profile pushes the profile with, so Back
 * from it returns to the surface the tap came from.
 */
internal fun memberTrayStep(
    participant: ChatParticipant.TipUser,
    origin: ProfileOrigin,
    viewerId: ID?,
): ChatStep = if (participant.userId == viewerId) {
    ChatStep.Profile(contact = participant, origin = origin)
} else {
    ChatStep.GroupAvatarTray(contact = participant, origin = origin)
}

/**
 * Where a tapped @mention lands: the tray, in a group and in a DM. A group's mention takes the
 * avatar tap's origin, so View Profile leads where the avatar's does. A DM's takes the origin the
 * lookup chose: [ProfileOrigin.Mention] for anyone else, and [ProfileOrigin.Chat] for the DM's own
 * counterpart, so the profile they lead to is the one the chat's title opens. A mention of the
 * viewer never gets here: it resolves to [MentionDestination.OwnTipCard].
 *
 * [counterpart] is the DM's counterpart as of the dispatch, not as of the lookup.
 */
internal fun mentionStep(
    destination: MentionDestination.Profile,
    inGroup: Boolean,
    viewerId: ID?,
    counterpart: ID? = null,
): ChatStep = memberTrayStep(
    participant = destination.participant,
    origin = when {
        inGroup -> ProfileOrigin.Chat
        // The lookup can run before the DM's participant has hydrated, so the origin it chose
        // may be Mention for the DM's own counterpart. Read at dispatch, the live counterpart
        // wins: Mention here would offer Message, a second chat with the person this one is with.
        counterpart != null && destination.participant.userId == counterpart -> ProfileOrigin.Chat
        else -> destination.origin
    },
    viewerId = viewerId,
)

/**
 * Opens a member step at once. In a private group with no roster held it also starts the read, so
 * the tray's host rows enable when the roster confirms the person; the tray never waits on it.
 */
@Composable
internal fun rememberMemberStepOpener(
    viewModel: ChatViewModel,
    push: (ChatStep) -> Unit,
): (ChatStep) -> Unit {
    val moderation = flowSharedViewModel<MemberModerationViewModel>()
    val scope = rememberCoroutineScope()
    val currentPush by rememberUpdatedState(push)
    return remember(viewModel, moderation, scope) {
        { step ->
            val state = viewModel.stateFlow.value
            val group = state.subject as? ChatSubject.Group
            val chatId = state.chatId
            if (step.readsMemberRoster() && group?.isPrivate == true && chatId != null &&
                moderation.cachedRoster(chatId) == null
            ) {
                scope.launch { moderation.ensureRoster(chatId) }
            }
            currentPush(step)
        }
    }
}

/**
 * Whether the viewer is a host of the group whose restrictions are worth reading: a member holding
 * either grant. The same gate the group profile puts on its Moderation rows.
 */
internal fun canModerate(subject: ChatSubject?, viewerState: ViewerState?): Boolean {
    val group = subject as? ChatSubject.Group ?: return false
    val moderation = viewerState?.permissions?.moderation
    return group.isMember == true && (moderation?.canSilence == true || moderation?.canBan == true)
}

/**
 * The current time, moved on once a minute, for the restriction countdowns. It restarts from the
 * current time whenever [key] changes, so a restriction written mid-minute isn't measured against
 * an older reading.
 */
@Composable
internal fun rememberMinuteClock(key: Any?): State<Instant> = produceState(Clock.System.now(), key) {
    value = Clock.System.now()
    while (true) {
        delay(1.minutes)
        value = Clock.System.now()
    }
}
