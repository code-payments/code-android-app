package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.ui.TokenIconWithName
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.SampledChatter
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.profile.chatterName
import com.getcode.theme.CodeTheme
import com.getcode.theme.bleed.BleedPalette
import com.getcode.theme.bleed.BleedTextStyle
import com.getcode.theme.bleed.bleedBlend
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.core.expandedTouchTarget
import com.getcode.ui.core.pressable
import com.getcode.util.resources.icons.CentralIcon
import kotlin.time.Instant

/** One requirement tile as the card draws it: what it is for, its amount, and its token. */
internal data class RequirementTileContent(
    val purpose: PublicGroupRequirementTile.Purpose,
    /** The amount alone, in the viewer's currency: "$100". The tile names the token beside it. */
    val amount: String,
    /** The token, once named; null for a dollar or any-holding rule. */
    val token: PublicGroupToken?,
    /** Whether the token is still being looked up, which holds a greyed chip in its place. */
    val isNamingToken: Boolean,
)

/**
 * What it takes to join and chat in a public group: one tile with the amount as its hero when
 * joining and chatting ask the same, two side by side when they differ, and the viewer's balance
 * under them; iOS's `PublicGroupRequirementsView`. Reads [BleedPalette.current].
 */
@Composable
internal fun PublicGroupRequirements(
    tiles: List<RequirementTileContent>,
    yourBalance: String?,
    onToken: (PublicGroupToken) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BleedPalette.current
    val isNaming = tiles.any { it.isNamingToken }
    // A token's name landing swaps its placeholder for the chip.
    val column = modifier
        .fillMaxWidth()
        .animateContentSize(tween(durationMillis = 200, easing = EaseOut))
        .semantics { isTraversalGroup = true }
    val single = tiles.singleOrNull()
    if (single != null) {
        Column(
            modifier = column
                .clip(PublicGroupLook.CardShape)
                .background(palette.controlTint)
                .padding(PublicGroupLook.CardPadding),
        ) {
            TileContent(single, isWide = true, onToken = onToken)
            if (yourBalance != null) {
                PublicGroupHairline(Modifier.padding(vertical = PublicGroupLook.DividerGap))
                YourBalance(yourBalance, palette.controlSecondaryStyle, isRedacted = isNaming)
            }
        }
    } else {
        Column(modifier = column, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(PublicGroupLook.CardGap)) {
                tiles.forEach { tile ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(PublicGroupLook.CardShape)
                            .background(palette.controlTint)
                            .padding(PublicGroupLook.CardPadding),
                    ) {
                        TileContent(tile, isWide = false, onToken = onToken)
                    }
                }
            }
            if (yourBalance != null) {
                YourBalance(
                    yourBalance,
                    palette.secondaryStyle,
                    isRedacted = isNaming,
                    modifier = Modifier.padding(horizontal = PublicGroupLook.CardPadding),
                )
            }
        }
    }
}

@Composable
private fun TileContent(tile: RequirementTileContent, isWide: Boolean, onToken: (PublicGroupToken) -> Unit) {
    val palette = BleedPalette.current
    val resources = LocalContext.current.resources
    val caption = PublicGroupCopy.caption(resources, tile.purpose)
    // The amount, its token and what it's for, read as one: "$100 of Jeffy to join and chat".
    val amountLabel = tile.token
        ?.let { stringResource(R.string.label_publicGroupAmountOfTokenFor, tile.amount, it.name, caption) }
        ?: stringResource(R.string.label_publicGroupAmountFor, tile.amount, caption)
    Column(modifier = Modifier.fillMaxWidth()) {
        val amount: @Composable () -> Unit = {
            TileAmount(
                text = tile.amount,
                // The box has no visible title, so its lead line is the heading.
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = amountLabel
                    heading()
                    testTag = if (tile.purpose == PublicGroupRequirementTile.Purpose.Chat) {
                        "group-profile-chat-minimum"
                    } else {
                        "group-profile-join-minimum"
                    }
                },
            )
        }
        if (isWide) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.alignByBaseline().weight(1f, fill = false)) { amount() }
                TokenChip(tile, onToken, Modifier.alignByBaseline())
            }
        } else {
            amount()
            TokenChip(tile, onToken)
        }
        BleedText(
            text = caption,
            style = palette.controlSecondaryStyle,
            textStyle = CodeTheme.typography.textSmall,
            // The amount's label already reads it.
            modifier = Modifier.clearAndSetSemantics { },
        )
    }
}

/** The hero amount: `displayMedium`, one line, shrinking to half before it would wrap. */
@Composable
private fun TileAmount(text: String, modifier: Modifier = Modifier) {
    val style = CodeTheme.typography.displayMedium
    BasicText(
        text = text,
        modifier = modifier,
        style = style.copy(color = BleedPalette.current.primaryText),
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = style.fontSize * 0.5f, maxFontSize = style.fontSize),
    )
}

/** "of ◉ Jeffy", opening the token's info page; a greyed placeholder while the name loads. */
@Composable
private fun TokenChip(tile: RequirementTileContent, onToken: (PublicGroupToken) -> Unit, modifier: Modifier = Modifier) {
    val palette = BleedPalette.current
    val token = tile.token
    when {
        token != null -> {
            val description = stringResource(R.string.label_publicGroupTokenInfo, token.name)
            Row(
                modifier = modifier
                    // Grown to a 48 dp target without moving anything.
                    .expandedTouchTarget(PaddingValues(vertical = 12.dp)) { onToken(token) }
                    .pressable(shape = RoundedCornerShape(8.dp)) { onToken(token) }
                    .semantics(mergeDescendants = true) { contentDescription = description }
                    .testTag(tokenTag(tile.purpose)),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BleedText(
                    text = stringResource(R.string.label_publicGroupOf),
                    style = palette.controlSecondaryStyle,
                    textStyle = CodeTheme.typography.textMedium,
                )
                TokenIconWithName(
                    tokenName = token.name,
                    tokenImage = token.imageUrl,
                    imageSize = 16.dp,
                    textStyle = CodeTheme.typography.textMedium,
                    textColor = palette.primaryText,
                    spacing = 6.dp,
                )
            }
        }

        tile.isNamingToken -> Row(
            modifier = modifier.clearAndSetSemantics { },
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BleedText(
                text = stringResource(R.string.label_publicGroupOf),
                style = palette.controlSecondaryStyle,
                textStyle = CodeTheme.typography.textMedium,
            )
            Redacted(stringResource(R.string.label_publicGroupTokenPlaceholder), CodeTheme.typography.textMedium)
        }
    }
}

/** A split pair's tiles each name the token, so their chips need their own tags. */
private fun tokenTag(purpose: PublicGroupRequirementTile.Purpose): String = when (purpose) {
    PublicGroupRequirementTile.Purpose.JoinAndChat -> "group-profile-token"
    PublicGroupRequirementTile.Purpose.Join -> "group-profile-token-join"
    PublicGroupRequirementTile.Purpose.Chat -> "group-profile-token-chat"
}

/** "Your Balance … $382.84 of Jeffy", greyed while a token is unnamed so "$10" never turns into "$10 of NYC" in front of the viewer. */
@Composable
private fun YourBalance(value: String, style: BleedTextStyle, isRedacted: Boolean, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.label_yourBalance)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("group-profile-your-balance")
            .semantics(mergeDescendants = true) { },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BleedText(text = label, style = style, textStyle = CodeTheme.typography.textSmall)
        Spacer(Modifier.weight(1f))
        if (isRedacted) {
            Redacted(value, CodeTheme.typography.textSmall, Modifier.clearAndSetSemantics { })
        } else {
            BleedText(text = value, style = style, textStyle = CodeTheme.typography.textSmall)
        }
    }
}

/**
 * Who has been chatting in a public group lately: a facepile that opens everyone in the sample,
 * how many people that is, when the last message was, and the host, who opens their profile;
 * iOS's `PublicGroupPulseCard`. Reads [BleedPalette.current].
 */
@Composable
internal fun PublicGroupPulseCard(
    pulse: PublicGroupPulse,
    host: SampledChatter?,
    memberCount: Long?,
    now: Instant,
    onSelect: (SampledChatter) -> Unit,
    onSeeAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BleedPalette.current
    val resources = LocalContext.current.resources
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(PublicGroupLook.CardShape)
            .background(palette.controlTint)
            .padding(PublicGroupLook.CardPadding)
            .semantics { isTraversalGroup = true }
            .testTag("group-profile-chatting"),
    ) {
        if (pulse.faces.isNotEmpty()) {
            Facepile(pulse, onSeeAll, Modifier.padding(bottom = PublicGroupLook.FacepileToHeadline))
        }
        Text(
            text = PublicGroupCopy.chatting(resources, pulse.chattingCount),
            style = CodeTheme.typography.textMedium,
            color = palette.primaryText,
            // The box has no visible title, so its lead line is the heading.
            modifier = Modifier.semantics { heading() },
        )
        PublicGroupCopy.pulseMeta(resources, pulse.lastMessageAt, memberCount, now)?.let { meta ->
            BleedText(
                text = meta,
                style = palette.controlSecondaryStyle,
                textStyle = CodeTheme.typography.caption,
                modifier = Modifier.padding(top = PublicGroupLook.HeadlineToMeta),
            )
        }
        if (host != null) {
            PublicGroupHairline(Modifier.padding(vertical = PublicGroupLook.DividerGap))
            HostRow(host, onSelect)
        }
    }
}

/** One target for the whole pile, "+N" included: the faces overlap, so a tap meant for one could land on its neighbour. */
@Composable
private fun Facepile(pulse: PublicGroupPulse, onSeeAll: () -> Unit, modifier: Modifier = Modifier) {
    val palette = BleedPalette.current
    val description = stringResource(R.string.action_publicGroupSeeChatters)
    val unknownName = stringResource(R.string.title_unnamedUser)
    Row(
        modifier = modifier
            .expandedTouchTarget(PaddingValues(vertical = (HitHeight - FaceSize) / 2), onSeeAll)
            .pressable(shape = CircleShape, onClick = onSeeAll)
            .clearAndSetSemantics {
                contentDescription = description
                testTag = "group-profile-see-chatters"
            },
        horizontalArrangement = Arrangement.spacedBy(-FaceOverlap),
    ) {
        pulse.faces.forEach { chatter ->
            ContactAvatar(
                image = chatter.userProfile.profilePicture,
                displayName = chatterName(chatter.userProfile.displayName, chatter.userProfile.username, unknownName),
                access = BlobAccessContext.profile(chatter.userProfile.userId),
                modifier = Modifier
                    .size(FaceSize)
                    .border(FaceRing, palette.controlTint, CircleShape)
                    .padding(FaceRing)
                    .clip(CircleShape),
            )
        }
        if (pulse.overflow > 0) {
            Box(
                modifier = Modifier
                    .size(FaceSize)
                    .clip(CircleShape)
                    .background(palette.hairline)
                    .border(FaceRing, palette.controlTint, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "+${pulse.overflow}",
                    style = CodeTheme.typography.textHeading,
                    color = palette.primaryText,
                    maxLines = 1,
                )
            }
        }
    }
}

/** "◉ Hosted by Ted ›", opening the host's profile. */
@Composable
private fun HostRow(host: SampledChatter, onSelect: (SampledChatter) -> Unit) {
    val palette = BleedPalette.current
    val name = chatterName(host.userProfile.displayName, host.userProfile.username, stringResource(R.string.title_unnamedUser))
    val description = stringResource(R.string.label_publicGroupHostedByName, name)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .expandedTouchTarget(PaddingValues(vertical = (HitHeight - HostSize) / 2)) { onSelect(host) }
            .pressable(shape = RoundedCornerShape(8.dp)) { onSelect(host) }
            .clearAndSetSemantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            ContactAvatar(
                image = host.userProfile.profilePicture,
                displayName = name,
                access = BlobAccessContext.profile(host.userProfile.userId),
                modifier = Modifier.size(HostSize).clip(CircleShape),
            )
            HostMark(Modifier.align(Alignment.BottomEnd).offset(x = 3.dp, y = 3.dp))
        }
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            BleedText(
                text = stringResource(R.string.label_publicGroupHostedBy),
                style = palette.controlSecondaryStyle,
                textStyle = CodeTheme.typography.textSmall,
            )
            Text(
                text = name,
                style = CodeTheme.typography.textSmall,
                color = palette.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        FlipcashIcon(
            icon = CentralIcon.chevronRightMedium,
            size = 16.dp,
            tint = palette.controlSecondaryStyle.color,
            modifier = Modifier.bleedBlend(palette.controlSecondaryStyle),
        )
    }
}

/** The hand that marks the host, on a disc of the page's colour. */
@Composable
private fun HostMark(modifier: Modifier = Modifier) {
    val palette = BleedPalette.current
    Box(
        modifier = modifier
            .size(16.dp)
            .clip(CircleShape)
            .background(palette.background)
            .border(1.5.dp, palette.controlTint, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        FlipcashIcon(icon = CentralIcon.hand5Finger, size = 9.dp, tint = palette.primaryText)
    }
}

/** A hairline in the palette's divider colour, one device pixel thick. */
@Composable
internal fun PublicGroupHairline(modifier: Modifier = Modifier) {
    HorizontalDivider(modifier = modifier, thickness = Dp.Hairline, color = BleedPalette.current.hairline)
}

/**
 * Text in a Bleed [style]: additive when the style is vibrant, so the page's colour shows through
 * it. Only straight onto the page or a box filled with the palette's control tint.
 */
@Composable
internal fun BleedText(
    text: String,
    style: BleedTextStyle,
    textStyle: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text = text,
        style = textStyle,
        color = style.color,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.bleedBlend(style),
    )
}

/** Holds [text]'s place, greyed, while what it will say loads. */
@Composable
private fun Redacted(text: String, textStyle: TextStyle, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = textStyle,
        color = Color.Transparent,
        maxLines = 1,
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(BleedPalette.current.hairline),
    )
}

private val FaceSize = 36.dp
private val FaceOverlap = 10.dp
private val FaceRing = 2.dp
private val HostSize = 28.dp
private val HitHeight = 48.dp
