package com.flipcash.app.menu.internal

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.bills.ScannableRenderer
import com.flipcash.app.bills.components.cards.LocalTipCardBaseAlpha
import com.flipcash.app.bills.components.cards.LocalTipCardColor
import com.flipcash.app.bills.components.cards.TipCardFlattened
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.bill.Scannable
import com.flipcash.app.core.navigation.LocalTabBarPadding
import com.flipcash.app.menu.OwnProfilePhotoBadge
import com.flipcash.app.menu.OwnProfileVersionCardSlot
import com.flipcash.app.menu.OwnProfilePhotoBadgeSize
import com.flipcash.app.menu.internal.MenuScreenViewModel.Event
import com.flipcash.app.menu.internal.MenuScreenViewModel.ProfileState
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.app.theme.hairline
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.core.R as CoreR
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.shared.common.ui.ContactAvatar
import com.flipcash.shared.common.ui.settings.SettingsCategorySection
import com.getcode.theme.CodeTheme
import com.getcode.theme.ProvideColorScheme
import com.getcode.theme.SystemBarIcons
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.TopScrollEdge
import com.getcode.ui.core.verticalScrollStateGradient
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.theme.ScaffoldBarPlacement
import com.getcode.ui.utils.sheetResignmentBehavior
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurDefaults
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState

/**
 * You (s3 1.2, 1.4): the viewer's photo, name and handle, Edit Profile and Share Profile, the photo
 * card, the five Settings categories and the version card. A pushed page with Back, opened from the
 * Money avatar, a link to your own profile, or the classic shell's You tab.
 *
 * @param onBack Back's action; null draws no Back, as the classic shell's You tab does.
 */
@Composable
internal fun MenuScreenContent(
    viewModel: MenuScreenViewModel,
    onBack: (() -> Unit)?,
    versionCard: OwnProfileVersionCardSlot,
) {
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()
    OwnProfilePage(
        state = state,
        dispatch = viewModel::dispatchEvent,
        onBack = onBack,
        versionCard = versionCard,
    )
}

@Composable
private fun OwnProfilePage(
    state: MenuScreenViewModel.State,
    dispatch: (Event) -> Unit,
    onBack: (() -> Unit)?,
    versionCard: OwnProfileVersionCardSlot,
) {
    val listState = rememberLazyListState()
    val hazeState = rememberHazeState()
    val density = LocalDensity.current
    // The classic shell's tab bar is an overlay over its tab homes; a pushed You has none and keeps
    // clear of the gesture bar instead.
    val tabBar = LocalTabBarPadding.current.calculateBottomPadding()
    val navBars = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // The pinned version card sits above the tab bar, when there is one, and keeps its own gap below
    // it; while it shows, the list scrolls clear of the card rather than of the bar alone.
    var pinnedHeight by remember { mutableStateOf(0.dp) }
    val bottomInset = if (pinnedHeight > 0.dp) tabBar + pinnedHeight else max(tabBar, navBars) + PageBottomGap
    SystemBarIcons(lightStatusBarIcons = CodeTheme.colors.isDark, lightNavigationBarIcons = null)

    CodeScaffold(
        barPlacement = ScaffoldBarPlacement.Overlay,
        topBar = {
            AppBarWithTitle(
                onBackIconClicked = onBack,
                hazeState = hazeState,
                glassNavigation = true,
            )
        },
    ) { barPadding ->
        val topPadding = barPadding.calculateTopPadding()
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .hazeSource(hazeState)
                    .verticalScrollStateGradient(scrollState = listState, isLongGradient = true, showAtStart = false)
                    .sheetResignmentBehavior(listState)
                    .testTag("you-page"),
                state = listState,
                contentPadding = PaddingValues(top = topPadding, bottom = bottomInset),
            ) {
                val display = state.display
                val profile = when (val profileState = state.profileState) {
                    ProfileState.Unknown -> null
                    is ProfileState.Unclaimed -> profileState.profile
                    is ProfileState.Named -> profileState.profile
                }
                // Unresolved (D57 proposal): no header yet, so nothing flashes a wrong name; the
                // Settings rows and version card are there from the first frame.
                if (display != null) {
                    item(key = "identity") {
                        OwnProfileIdentity(
                            profile = profile,
                            showsBadge = display.showsBadge,
                            onAddPhoto = { dispatch(Event.AddPhoto) },
                        )
                    }
                    item(key = "actions") {
                        OwnProfileActions(
                            editTitle = stringResource(display.editProfileTitle),
                            onEdit = { dispatch(Event.OpenScreen(AppRoute.Menu.EditProfile)) },
                            onShare = if (display.showsShare) ({ dispatch(Event.ShareProfile) }) else null,
                        )
                    }
                    if (display.showsPhotoCard) {
                        item(key = "photo_card") {
                            OwnProfilePhotoCard(
                                onAddPhoto = { dispatch(Event.AddPhoto) },
                                onDismiss = { dispatch(Event.DismissPhotoCard) },
                                modifier = Modifier
                                    .padding(horizontal = CodeTheme.dimens.inset)
                                    .padding(top = CodeTheme.dimens.staticGrid.x3),
                            )
                        }
                    }
                    val unclaimed = state.profileState as? ProfileState.Unclaimed
                    if (display.showsNamePrompt && unclaimed != null) {
                        item(key = "claim_prompt") {
                            Spacer(Modifier.height(CodeTheme.dimens.staticGrid.x6))
                            UnclaimedTipCardPrompt(
                                placeholder = unclaimed.placeholder,
                                cardWidth = YouCardWidth,
                                onClaim = { dispatch(Event.ClaimTipCard) },
                            )
                        }
                    }
                }
                item(key = "settings") {
                    SettingsCategorySection(
                        onOpen = { dispatch(Event.OpenScreen(it.route)) },
                        modifier = Modifier.padding(
                            top = if (display == null) CodeTheme.dimens.staticGrid.x3 else CodeTheme.dimens.staticGrid.x6,
                        ),
                    )
                }
                item(key = "version_card") {
                    versionCard(false, hazeState)
                }
            }
            TopScrollEdge(hazeState = hazeState, listState = listState, height = topPadding)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(bottom = tabBar)
                    .onSizeChanged { pinnedHeight = with(density) { it.height.toDp() } },
            ) {
                versionCard(true, hazeState)
            }
        }
    }
}

/** The avatar with its camera badge, then the name and handle, centred (s3 1.2, 1.4). */
@Composable
private fun OwnProfileIdentity(
    profile: UserProfile?,
    showsBadge: Boolean,
    onAddPhoto: () -> Unit,
) {
    val name = profile?.displayName?.takeIf { it.isNotEmpty() }
    val handle = profile?.username?.takeIf { it.isNotEmpty() }?.let { "@$it" }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = CodeTheme.dimens.inset),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(modifier = Modifier.size(AvatarSize)) {
            // A photo avatar takes no tap (D51); with no photo the badge is the way in.
            ContactAvatar(
                image = profile?.profilePicture,
                displayName = profile?.displayName.orEmpty(),
                access = BlobAccessContext.Owned,
                modifier = Modifier
                    .size(AvatarSize)
                    .clip(CircleShape),
            )
            if (showsBadge) {
                val description = stringResource(CoreR.string.action_addProfilePhoto)
                // A 44dp target round the 36dp badge, which sits 2dp past the avatar's edge.
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .offset(x = BadgeOverhang + BadgeTargetSlack, y = BadgeOverhang + BadgeTargetSlack)
                        .size(BadgeTarget)
                        .clip(CircleShape)
                        .clickable(role = Role.Button, onClick = onAddPhoto)
                        .semantics { contentDescription = description },
                    contentAlignment = Alignment.Center,
                ) {
                    OwnProfilePhotoBadge(OwnProfilePhotoBadgeSize.You)
                }
            }
        }
        if (name != null) {
            Text(
                modifier = Modifier.padding(top = NameGap),
                text = name,
                // s3 1.2 sets the name at 28; displayCompact (30) is the nearest step. It wraps
                // rather than truncating, so a long name stays whole at large text sizes.
                style = CodeTheme.typography.displayCompact,
                color = CodeTheme.colors.textMain,
                textAlign = TextAlign.Center,
            )
        }
        if (handle != null) {
            Text(
                modifier = Modifier.padding(top = if (name != null) HandleGap else NameGap),
                text = handle,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textSecondary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Edit Profile and Share Profile, equal width and equal height; a no-name account has only Edit
 * Profile. The pair shares one height, so when large text wraps one label both capsules grow.
 */
@Composable
private fun OwnProfileActions(
    editTitle: String,
    onEdit: () -> Unit,
    onShare: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(horizontal = CodeTheme.dimens.inset)
            .padding(top = CodeTheme.dimens.staticGrid.x9),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x3),
    ) {
        OwnProfileActionButton(
            text = editTitle,
            onClick = onEdit,
            modifier = Modifier.weight(1f).fillMaxHeight().testTag("you-edit-profile"),
        )
        if (onShare != null) {
            OwnProfileActionButton(
                text = stringResource(CoreR.string.action_youShareProfile),
                onClick = onShare,
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("you-share"),
            )
        }
    }
}

/**
 * You's action capsule (s3 1.2: 40 high, 20 side padding, 16/20 SemiBold label). The shared
 * ProfileActionButton is a 38dp capsule with a one-line 14sp label for the row beside a
 * profile's avatar; here the label may wrap, so large text grows the capsule instead of
 * clipping the label.
 */
@Composable
private fun OwnProfileActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Box(
        modifier = modifier
            .heightIn(min = ActionHeight)
            .alpha(if (pressed) ActionPressedAlpha else 1f)
            .clip(CircleShape)
            .background(CodeTheme.colors.fillControl)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = CodeTheme.dimens.staticGrid.x5, vertical = CodeTheme.dimens.grid.x2),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = CodeTheme.typography.textMedium,
            color = CodeTheme.colors.textMain,
            textAlign = TextAlign.Center,
        )
    }
}

/** The action capsules' floor (s3 1.2: 40) and their pressed fade, matching ProfileActionButton. */
private val ActionHeight = 40.dp
private const val ActionPressedAlpha = 0.7f

/** You's avatar (s3 1.2: 112). */
private val AvatarSize = 112.dp

/** The badge's touch target, and how far its 36dp disc reaches past the avatar's edge (iOS 2). */
private val BadgeTarget = 44.dp
private val BadgeOverhang = 2.dp
private val BadgeTargetSlack = (BadgeTarget - OwnProfilePhotoBadgeSize.You.disc) / 2

/** Avatar to name (iOS 14), and name to handle (iOS 2). The theme has neither step. */
private val NameGap = 14.dp
private val HandleGap = 2.dp

/** Below the version card, over the gesture bar (iOS 24). */
private val PageBottomGap: Dp
    @Composable get() = CodeTheme.dimens.staticGrid.x6

/**
 * The resting card's width (node 9278:7301: 241.636), kept as the fraction of a 402-wide display it
 * was drawn at rather than the dp it happened to measure on it.
 */
private const val YouCardWidthFraction = 0.60f

private val YouCardWidth: Dp
    @Composable get() = CodeTheme.dimens.screenWidth * YouCardWidthFraction

/** Gap between the header and the unclaimed stand-in (iOS 24). */
private val UnclaimedTopSpacing: Dp
    @Composable get() = CodeTheme.dimens.staticGrid.x5

/**
 * What the "You" tab shows before the account has a display name: the card it *would* have, blurred
 * out behind a prompt to claim it. Mirrors iOS `YouScreen.setupPrompt`.
 *
 * The stand-in is the account's real scannable payload drawn over an unnamed profile, with the
 * card's own fill turned off so the 8% ground shows through — the same construction iOS uses. It is
 * decoration: not tappable, not expandable, not shareable. It takes the stats card's place under the
 * header, and the header drops its Share button, because there is nothing yet to share.
 *
 * [blurEnabled] is haze's own API-31 gate, surfaced so a preview can render what an API 29/30
 * device draws (see `Preview_UnclaimedTipCardPrompt_NoBlur`). Leave it at the default in app code.
 *
 * The card and the prompt on it stay dark in either appearance, as the tip card does: a light page
 * keeps the dark card, laid on its own patch of the dark page.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UnclaimedTipCardPrompt(
    placeholder: Scannable.TipCard?,
    cardWidth: Dp,
    onClaim: () -> Unit,
    blurEnabled: Boolean = HazeBlurDefaults.isBlurEnabledByDefault(),
) = ProvideColorScheme(FlipcashDarkColors) {
    val shape = RoundedCornerShape(cardWidth * TipCardCornerFraction)
    val hazeState = rememberHazeState()
    val placeholderName = stringResource(CoreR.string.label_tipCardNamePlaceholder)

    // The card's ground, flattened: the 8% white wash resolved against the page behind it. The
    // frosting composites over this, which is what makes the overlay opaque — haze draws the blur as
    // a layer in FRONT of its source rather than filtering it in place, so without an opaque ground
    // the sharp code would read straight through its own frosting.
    // The HazeBlurStyle builder is not a @Composable scope, so the theme read is hoisted above it.
    val cardGround = CodeTheme.colors.fillSubtle.compositeOver(CodeTheme.colors.backgroundMain)
    // Haze compares styles by identity, so an unremembered builder reads as a new style every
    // recomposition.
    val frosting = remember(blurEnabled, cardGround) {
        HazeBlurStyle {
            blurEnabled(blurEnabled)
            blurRadius(PlaceholderBlurRadius)
            backgroundColor(cardGround)
            // Haze only blurs on API 31+ and minSdk is 29; below that it falls back to this scrim,
            // which has to be opaque for the same reason. Never the sharp code: an unclaimed card
            // drawn legibly would read as a real one.
            fallbackColorEffect(HazeColorEffect.tint(cardGround))
            // Off: haze's default film grain over a scannable figure reads as noise in the code
            // itself rather than as texture, and iOS frosts the stand-in with a plain blur.
            noiseFactor(0f)
        }
    }

    // The stand-in is a fixed-width card in a full-width header slot, so it has to be centred the way
    // the claimed card's own Column centres it. Without this it sits at the slot's start edge.
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                // The card pads itself off the status bar; the list's content padding already owns that
                // clearance here, so consume the inset rather than paying it twice.
                .consumeWindowInsets(WindowInsets.statusBarsIgnoringVisibility)
                .size(cardWidth, cardWidth * TipCardAspectRatio)
                .clip(shape)
                // The black page the stand-in was drawn on, so the 8% wash reads the same on a light
                // page (iOS `YouScreen` placeholderShape fill).
                .background(CodeTheme.colors.backgroundMain)
                .background(CodeTheme.colors.fillSubtle)
                .border(PlaceholderBorderWidth, CodeTheme.colors.hairline(0.12f), shape),
            contentAlignment = Alignment.Center,
        ) {
            if (placeholder != null) {
                // A nameless account renders its name line as a bare "Tip ", which frosts to a much
                // narrower smudge than a real card's. Stand a name in so the blur has the weight the
                // claimed card's would (iOS `YouScreen.placeholderName`). The handle goes with it —
                // this card is a stand-in, and a real `@handle` under a stand-in name is neither.
                val stoodIn = remember(placeholder, placeholderName) {
                    placeholder.copy(
                        user = placeholder.user.copy(
                            displayName = placeholderName,
                            username = null,
                        )
                    )
                }

                CompositionLocalProvider(
                    LocalTipCardColor provides TipCardFlattened,
                    // Fill off, so the placeholder ground behind it is what's frosted, not an opaque card.
                    LocalTipCardBaseAlpha provides 0f,
                ) {
                    ScannableRenderer(
                        modifier = Modifier.hazeSource(hazeState),
                        scannable = stoodIn,
                        tipCardWidth = cardWidth,
                    )
                }

                // Drawn over the stand-in and under the prompt, so the copy below stays sharp.
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .hazeBlur(HazeInput.Sources(hazeState), frosting)
                )
            }

            Column(
                // iOS caps the prompt at the card width less 16, so the copy never reaches the corners.
                modifier = Modifier.width(cardWidth - PromptInset * 2),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = stringResource(CoreR.string.title_tipIntro),
                    style = CodeTheme.typography.textLarge,
                    color = CodeTheme.colors.textMain,
                    textAlign = TextAlign.Center,
                )
                Text(
                    modifier = Modifier.padding(top = CodeTheme.dimens.grid.x2),
                    text = stringResource(CoreR.string.subtitle_tipIntro),
                    style = CodeTheme.typography.textSmall,
                    // Full strength, not secondary: it sits over the blurred code's glow.
                    color = CodeTheme.colors.textMain,
                    textAlign = TextAlign.Center,
                )
                Text(
                    modifier = Modifier
                        .padding(top = CodeTheme.dimens.grid.x4)
                        .clip(CircleShape)
                        .background(CodeTheme.colors.textMain)
                        .clickable(onClick = onClaim)
                        .padding(
                            horizontal = CodeTheme.dimens.grid.x5,
                            vertical = CodeTheme.dimens.grid.x2,
                        ),
                    text = stringResource(CoreR.string.action_startReceivingTips),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.backgroundMain,
                )
            }
        }

        Spacer(Modifier.height(UnclaimedRowsGap))
    }
}

/** The tip card's height-to-width proportion and corner radius, mirrored from `TipCard`. */
private const val TipCardAspectRatio = 333f / 269f
private const val TipCardCornerFraction = 0.08f

/** How far the unclaimed stand-in is frosted (iOS `YouScreen.setupPrompt`: `blur(radius: 12)`). */
private val PlaceholderBlurRadius = 12.dp

/** The hairline that keeps the blurred stand-in readable as a card rather than a smudge. */
private val PlaceholderBorderWidth: Dp
    @Composable get() = CodeTheme.dimens.border

/** Margin between the claim prompt and the stand-in card's edges (iOS: 16 across the pair). */
private val PromptInset: Dp
    @Composable get() = CodeTheme.dimens.grid.x2

/**
 * Gap below the unclaimed stand-in. Wider than the claimed card's 19, because the claimed
 * card pays part of its clearance in the action buttons that the unclaimed state doesn't draw (iOS `YouScreen`: `.padding(.top, displayName == nil ? 48 : 19)`).
 */
private val UnclaimedRowsGap: Dp
    @Composable get() = CodeTheme.dimens.grid.x10

private val PreviewCodeData = listOf(
    0xA5, 0x3C, 0xD7, 0x8B, 0x14, 0xE9, 0x62, 0xF0,
    0x4D, 0xB6, 0x29, 0x7A, 0xC3, 0x58, 0x91, 0xDE,
    0x6F, 0x03, 0xB4, 0x87, 0x2C, 0xE5, 0x50, 0xA9,
    0x1E, 0x73, 0xC6, 0x3F, 0x98, 0x41, 0xDA, 0x65,
    0x0B, 0xF2, 0x7D, 0xAE, 0x53, 0xC0, 0x19,
).map { it.toByte() }

/** The stand-in as an API 31+ device draws it: haze's RenderEffect blur over the card's ground. */
@Preview(name = "Unclaimed — blurred (API 31+)")
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_UnclaimedTipCardPrompt() {
    UnclaimedTipCardPrompt(
        placeholder = Scannable.TipCard(data = PreviewCodeData, user = UserProfile.Empty),
        cardWidth = YouCardWidth,
        onClaim = {},
    )
}

/**
 * The same stand-in on API 29/30, where haze can't blur and falls through to its scrim delegate.
 * The scrim draws nothing on its own, so this is the preview that proves `fallbackColorEffect`
 * is doing its job: the code underneath must be fully covered, not legible.
 */
@Preview(name = "Unclaimed — scrim fallback (API 29/30)")
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_UnclaimedTipCardPrompt_NoBlur() {
    UnclaimedTipCardPrompt(
        placeholder = Scannable.TipCard(data = PreviewCodeData, user = UserProfile.Empty),
        cardWidth = YouCardWidth,
        onClaim = {},
        blurEnabled = false,
    )
}
