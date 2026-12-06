package com.flipcash.app.messenger.internal.screens.components

import com.flipcash.shared.chat.ui.ChatStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatRuleRequirement
import com.flipcash.services.models.chat.SilenceState
import com.flipcash.app.messenger.internal.rememberSilenceDeadline
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.CodeTheme
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.blur.materials.HazeMaterials
import dev.chrisbanes.haze.rememberHazeState

/**
 * Stands where the composer does for a member the chat's speaker rules keep from speaking (node
 * 10588:1969 for the `never` copy). Mirrors iOS `ConversationGatePresentation.readOnly`.
 *
 * The surface is the composer field's own: the same shape, outline and blur over the same
 * [hazeState], so the transcript scrolling under it reads as it does under the field. Disabled,
 * with no input, attach or send button and no call to action: none of the requirements has an
 * action the viewer could take from here.
 *
 * Copy follows iOS `ConversationGatePanel`: `never` names the sender, a balance states the amount
 * as a sending requirement, staff names who may send.
 */
/** The design's fill, drawn over the blur (node 10588:1969), matching iOS's tint. `ChatColors.glassTint`. */
private val PillTint: Color
    @Composable get() = CodeTheme.colors.chat.glassTint

@Composable
internal fun SpeakerGateBar(
    /** The requirement standing in the viewer's way, or null when [silence] is what is. */
    requirement: ChatRuleRequirement? = null,
    hazeState: HazeState,
    /** The token a balance rule names, or null to state the amount alone (the reserve, or unresolved). */
    currencyName: String?,
    /** A moderator's silence on the viewer; when set it is what the pill says. */
    silence: SilenceState? = null,
    modifier: Modifier = Modifier,
    /** Off only for a Robolectric render, whose native runtime cannot compile the blur shader. */
    blurEnabled: Boolean = true,
    /** Replaces the line a [requirement] would read, for a viewer blocked for another reason. */
    textOverride: String? = null,
) {
    val shape = CodeTheme.shapes.medium
    val material = HazeMaterials.ultraThin(containerColor = CodeTheme.colors.backgroundMain)
    val text = textOverride ?: when (requirement) {
        null -> when (silence) {
            is SilenceState.Until -> stringResource(R.string.subtitle_chatGate_silencedUntil, rememberSilenceDeadline(silence.until))
            else -> stringResource(R.string.subtitle_chatGate_silencedForever)
        }
        ChatRuleRequirement.Never -> stringResource(R.string.label_chatGate_speakerNever)
        ChatRuleRequirement.Staff -> stringResource(R.string.subtitle_chatGate_speakerStaffOnly)
        ChatRuleRequirement.Creator -> stringResource(R.string.subtitle_chatGate_speakerCreatorOnly)
        ChatRuleRequirement.UnsupportedSpeakerRule -> stringResource(R.string.subtitle_chatGate_speakerUnsupported)
        is ChatRuleRequirement.MinimumBalance -> {
            val amount = requirement.amount.inDisplayCurrency().formatted()
            if (currencyName != null) {
                stringResource(R.string.subtitle_chatGate_speakerMinimumBalance, amount, currencyName)
            } else {
                stringResource(R.string.subtitle_chatGate_speakerMinimumBalance_anyToken, amount)
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = CodeTheme.dimens.grid.x6.coerceAtLeast(CodeTheme.dimens.inset))
            .padding(vertical = CodeTheme.dimens.grid.x3)
            .height(50.dp)
            .border(CodeTheme.dimens.border, CodeTheme.colors.rowSeparator, shape)
            .clip(shape)
            .then(if (blurEnabled) Modifier.hazeBlur(HazeInput.Sources(hazeState), material) else Modifier)
            .background(PillTint)
            .padding(horizontal = CodeTheme.dimens.grid.x3),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = CodeTheme.typography.textMedium,
            color = ChatStyle.ink(dark = 0.4f, light = 0.57f),
            textAlign = TextAlign.Center,
            maxLines = 2,
        )
    }
}

@Preview
@Composable
private fun SpeakerGateBarPreview() {
    FlipcashPreview(showBackground = true) {
        SpeakerGateBar(
            requirement = ChatRuleRequirement.Never,
            hazeState = rememberHazeState(),
            currencyName = null,
        )
    }
}
