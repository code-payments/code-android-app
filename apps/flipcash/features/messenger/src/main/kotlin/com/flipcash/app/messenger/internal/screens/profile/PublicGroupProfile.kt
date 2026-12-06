package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.min
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.SampledChatter
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.profile.ProfileCover
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.CodeTheme
import com.getcode.theme.ColorScheme
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.theme.ProvideColorScheme
import com.getcode.theme.SystemBarIcons
import com.getcode.theme.bleed.BleedFade
import com.getcode.theme.bleed.BleedPalette
import com.getcode.theme.bleed.EasedStops
import com.getcode.theme.bleed.ProvideBleedPalette
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.toast.ToastBottomClearance
import com.getcode.ui.core.bottomEdgePadding
import kotlinx.coroutines.withContext
import kotlin.time.Instant

/** Everything a public group's profile draws, as plain values. */
internal data class PublicGroupProfileContent(
    /** The group's name. */
    val title: String,
    /** How many members the group has; zero or null before it is known. */
    val memberCount: Long?,
    /** The group's bio; it can arrive after the rest, and fades in when it does. */
    val description: String?,
    /** The group's cover, drawn at the top of the page and the first choice to colour it. */
    val cover: MediaItem?,
    /** The group's avatar, which colours the page when there is no cover. */
    val avatar: MediaItem?,
    /** The surface the cover and avatar are read from, which authorizes re-minting their URLs. */
    val access: BlobAccessContext,
    /** The requirements card's tiles; empty hides the card. */
    val requirements: List<RequirementTileContent>,
    /** What the viewer holds toward the rule, for the card's footer. */
    val yourBalance: String?,
    /** The pulse card; null hides it. */
    val pulse: PublicGroupPulse?,
    /** The group's host, when the chatter sample names them. */
    val host: SampledChatter?,
)

/**
 * A public group's profile: its cover melting into a page of the cover's own colour (the Bleed
 * engine), the group's identity and actions, then a stack of boxes: what it takes to join and
 * chat, who has been chatting, and [footer] (Leave Chat). iOS's `PublicGroupProfileView`.
 *
 * The page colours itself from the best image there is ([PublicGroupBleedSource]): the cover's
 * BlurHash paints the first frame, and the loaded picture takes over with a fade. The cover runs
 * under the status bar and a transparent top app bar, which fills with the page colour once the
 * cover has scrolled under it. [pinned] floats over a fade of the page colour at the bottom.
 */
@Composable
internal fun PublicGroupProfile(
    content: PublicGroupProfileContent,
    now: Instant,
    onBack: () -> Unit,
    onSelectPerson: (SampledChatter) -> Unit,
    onSeeChatters: () -> Unit,
    onToken: (PublicGroupToken) -> Unit,
    modifier: Modifier = Modifier,
    menu: @Composable RowScope.() -> Unit = {},
    accessory: @Composable RowScope.() -> Unit = {},
    actions: @Composable RowScope.() -> Unit = {},
    footer: (@Composable ColumnScope.() -> Unit)? = null,
    pinned: (@Composable ColumnScope.() -> Unit)? = null,
    scrollState: ScrollState = rememberScrollState(),
) {
    var coverImage by remember(content.cover) { mutableStateOf<ImageBitmap?>(null) }
    var avatarImage by remember(content.avatar) { mutableStateOf<ImageBitmap?>(null) }
    val source = rememberPublicGroupBleedSource(content.cover, coverImage, content.avatar, avatarImage)

    ProvideBleedPalette(
        key = source?.key,
        image = source?.image,
        settings = PublicGroupLook.Settings,
        readNow = source?.isBlurHash == true,
    ) {
        val palette = BleedPalette.current
        val density = LocalDensity.current
        val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + TopAppBarDefaults.TopAppBarExpandedHeight
        // Where the cover ends: its full height, cut short where the name starts, so the melt has
        // reached the page colour by then and the name reads against the page whatever the cover.
        val coverBottom = min(PublicGroupLook.CoverHeight, topInset + BarsToName)
        // At most the run from the bars to the cover's bottom, so the cover shows in full behind the bars.
        val meltHeight = min(PublicGroupLook.FadeHeight, max(coverBottom - topInset, 0.dp))
        val coverScrollPx = with(density) { (coverBottom - topInset).coerceAtLeast(0.dp).toPx() }
        // Derived, so scrolling recomposes only when the cover crosses under the bar, not each pixel.
        val isPastCover by remember(scrollState, coverScrollPx) {
            derivedStateOf { scrollState.value >= coverScrollPx }
        }
        val hasCoverPhoto = content.cover != null
        var pinnedHeight by remember { mutableStateOf(0.dp) }

        // Light icons over a cover photo in either appearance; past it, and on the navigation
        // bar, the page colour's own.
        SystemBarIcons(
            lightStatusBarIcons = palette.isDark || (hasCoverPhoto && !isPastCover),
            lightNavigationBarIcons = palette.isDark,
        )

        Box(
            modifier = modifier
                .fillMaxSize()
                .background(palette.background)
                .testTag("group_profile_screen"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState),
            ) {
                Box {
                    Cover(
                        content = content,
                        height = coverBottom,
                        meltHeight = meltHeight,
                        onCoverImage = { coverImage = it },
                    )
                    Identity(
                        content = content,
                        onAvatarImage = { avatarImage = it },
                        accessory = accessory,
                        actions = actions,
                        modifier = Modifier.padding(top = topInset + PublicGroupLook.ContentOffset),
                    )
                }

                val hasCards = content.requirements.isNotEmpty() || content.pulse != null
                if (hasCards || footer != null) {
                    Column(
                        modifier = Modifier
                            .padding(horizontal = PublicGroupLook.SideMargin)
                            .padding(top = PublicGroupLook.IdentityToCards),
                        verticalArrangement = Arrangement.spacedBy(PublicGroupLook.CardGap),
                    ) {
                        if (content.requirements.isNotEmpty()) {
                            PublicGroupRequirements(
                                tiles = content.requirements,
                                yourBalance = content.yourBalance,
                                onToken = onToken,
                            )
                        }
                        content.pulse?.let { pulse ->
                            PublicGroupPulseCard(
                                pulse = pulse,
                                host = content.host,
                                memberCount = content.memberCount,
                                now = now,
                                onSelect = onSelectPerson,
                                onSeeAll = onSeeChatters,
                            )
                        }
                        if (footer != null) {
                            // The boxes' gap and the closing gap are both 12, as on iOS.
                            footer()
                        }
                    }
                }
                // With nothing pinned (opened from the chat), the scroll's end clears the system nav bar itself.
                Spacer(
                    Modifier
                        .then(if (pinned == null) Modifier.navigationBarsPadding() else Modifier)
                        .height(PublicGroupLook.BottomPadding + if (pinned != null) pinnedHeight else 0.dp),
                )
            }

            if (pinned != null) {
                ToastBottomClearance(pinnedHeight)
                val fadePx = with(density) { PublicGroupLook.PinnedFade.toPx() }
                val fade = remember(palette.background, fadePx) {
                    Brush.verticalGradient(*EasedStops.fade(palette.background), startY = 0f, endY = fadePx)
                }
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { pinnedHeight = with(density) { it.height.toDp() } }
                        .background(fade)
                        .padding(top = PublicGroupLook.PinnedFade + PublicGroupLook.PinnedTop)
                        .padding(horizontal = PublicGroupLook.PinnedSideInset)
                        .bottomEdgePadding(),
                    content = pinned,
                )
            }

            TopBar(
                fill = isPastCover,
                overCoverPhoto = hasCoverPhoto && !isPastCover,
                onBack = onBack,
                menu = menu,
            )
        }
    }
}

/** The status and app bars' run to the name: the identity's offset, the ringed avatar and the gap under it. */
private val BarsToName: Dp =
    PublicGroupLook.ContentOffset + PublicGroupLook.AvatarSize + PublicGroupLook.AvatarRing * 2 + PublicGroupLook.AvatarToName

/**
 * The cover from the top of the screen, cut at [height], with the melt into the page over its last
 * [meltHeight]. With no cover photo, a page coloured from the avatar gets a soft glow instead.
 */
@Composable
private fun Cover(
    content: PublicGroupProfileContent,
    height: Dp,
    meltHeight: Dp,
    onCoverImage: (ImageBitmap) -> Unit,
) {
    val palette = BleedPalette.current
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .testTag("profile-cover"),
    ) {
        Box(Modifier.matchParentSize().clipToBounds()) {
            if (content.cover != null) {
                // At its full height, so the crop stays put and only the part under the name is cut away.
                ProfileCover(
                    image = content.cover,
                    access = content.access,
                    height = PublicGroupLook.CoverHeight,
                    modifier = Modifier.wrapContentHeight(align = Alignment.Top, unbounded = true),
                    onImage = onCoverImage,
                )
            } else if (palette.isResolved) {
                val tint = palette.controlTint
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .wrapContentHeight(align = Alignment.Top, unbounded = true)
                        .height(PublicGroupLook.CoverHeight),
                ) {
                    val center = Offset(size.width * PublicGroupLook.GlowCenter.x, size.height * PublicGroupLook.GlowCenter.y)
                    drawRect(
                        Brush.radialGradient(
                            colors = listOf(tint, tint.copy(alpha = 0f)),
                            center = center,
                            radius = PublicGroupLook.GlowRadius.toPx(),
                        )
                    )
                }
            }
        }
        // Outside the clip, a little past the cover's bottom and sides, so no hairline of it shows at the seam.
        BleedFade(
            color = palette.background,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = SeamOverlap)
                .requiredWidth(maxWidth + SeamOverlap * 2)
                .height(meltHeight + SeamOverlap),
        )
    }
}

private val SeamOverlap = 2.dp

/** The avatar in its ring of page colour, the name, the summary, the bio and the pills. */
@Composable
private fun Identity(
    content: PublicGroupProfileContent,
    onAvatarImage: (ImageBitmap) -> Unit,
    accessory: @Composable RowScope.() -> Unit,
    actions: @Composable RowScope.() -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = BleedPalette.current
    val resources = LocalContext.current.resources
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PublicGroupLook.SideMargin),
    ) {
        Row(
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ContactAvatar(
                image = content.avatar,
                displayName = content.title,
                access = content.access,
                onImage = onAvatarImage,
                modifier = Modifier
                    .size(PublicGroupLook.AvatarSize + PublicGroupLook.AvatarRing * 2)
                    // A disc behind an inset clip, not a border over it, so the picture's
                    // antialiased edge never shows past the ring.
                    .background(palette.background, CircleShape)
                    .padding(PublicGroupLook.AvatarRing)
                    .clip(CircleShape),
            )
            accessory()
        }

        Text(
            text = content.title,
            style = CodeTheme.typography.screenTitleLarge,
            color = palette.primaryText,
            modifier = Modifier
                .padding(top = PublicGroupLook.AvatarToName)
                .testTag("profile-name"),
        )
        BleedText(
            text = PublicGroupCopy.summary(resources, content.memberCount),
            style = palette.secondaryStyle,
            textStyle = CodeTheme.typography.textSmall,
            modifier = Modifier.padding(top = PublicGroupLook.NameToMeta),
        )
        Bio(content.description)
        Row(
            modifier = Modifier.padding(top = PublicGroupLook.BioToActions),
            horizontalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap),
            content = actions,
        )
    }
}

/**
 * The bio, which can land after the rest of the page: the sections under it move down with it, and
 * it fades in. With animations off the movement snaps, but the fade keeps its length.
 */
@Composable
private fun Bio(description: String?) {
    val bio = description?.takeIf { it.isNotBlank() }
    val shownAtStart = remember { bio != null }
    var last by remember { mutableStateOf(bio) }
    if (bio != null) last = bio
    AnimatedVisibility(
        visible = bio != null,
        enter = expandVertically(tween(durationMillis = 200, easing = EaseOut), expandFrom = Alignment.Top),
        exit = shrinkVertically(tween(durationMillis = 200, easing = EaseOut), shrinkTowards = Alignment.Top),
    ) {
        val alpha = remember { Animatable(if (shownAtStart) 1f else 0f) }
        LaunchedEffect(Unit) {
            withContext(FullDurationScale) { alpha.animateTo(1f, tween(durationMillis = 200, easing = EaseOut)) }
        }
        Text(
            text = last.orEmpty(),
            style = CodeTheme.typography.textMessage,
            color = BleedPalette.current.primaryText,
            modifier = Modifier
                .padding(top = PublicGroupLook.MetaToBio)
                .graphicsLayer { this.alpha = alpha.value }
                .testTag("profile-bio"),
        )
    }
}

/**
 * The top app bar over the page: transparent over the cover, then filled with the page colour once
 * the cover's bottom edge has scrolled under it. Over a cover photo its controls stay light in either
 * appearance, as the photo is what they sit on.
 */
@Composable
private fun TopBar(
    fill: Boolean,
    overCoverPhoto: Boolean,
    onBack: () -> Unit,
    menu: @Composable RowScope.() -> Unit,
) {
    val palette = BleedPalette.current
    val fillAlpha by animateFloatAsState(
        targetValue = if (fill) 1f else 0f,
        animationSpec = tween(durationMillis = 150, easing = EaseOut),
        label = "profile bar fill",
    )
    val pageScheme = CodeTheme.colors
    val scheme = if (overCoverPhoto) LocalDarkColorScheme.current else pageScheme
    ProvideColorScheme(scheme) {
        CompositionLocalProvider(LocalPageColorScheme provides pageScheme) {
            AppBarWithTitle(
                modifier = Modifier.background(palette.background.copy(alpha = fillAlpha)),
                onBackIconClicked = onBack,
                endContent = menu,
            )
        }
    }
}

/**
 * The app's scheme under the public profile's bar, whose controls take the dark scheme over a cover
 * photo; null outside that bar.
 */
internal val LocalPageColorScheme = compositionLocalOf<ColorScheme?> { null }

/**
 * Draws [content] in the app's scheme when it is opened from the public profile's bar, so a menu
 * keeps the appearance's colours while the glyph that opened it is held light over the cover.
 */
@Composable
internal fun ProvidePageColorScheme(content: @Composable () -> Unit) {
    val page = LocalPageColorScheme.current
    if (page == null) content() else ProvideColorScheme(page, content)
}

private object FullDurationScale : MotionDurationScale {
    override val scaleFactor = 1f
}
