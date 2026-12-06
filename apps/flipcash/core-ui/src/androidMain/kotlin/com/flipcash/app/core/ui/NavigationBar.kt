package com.flipcash.app.core.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import com.flipcash.app.core.navigation.NavBarButton
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.core.R
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.Badge
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.glass.FloatingChrome
import com.getcode.ui.components.glass.floatingSurface
import com.getcode.util.resources.icons.CentralIcon

data class NavigationBarState(
    // Route-driven: the caller derives this from the current backstack tab so the highlighted tab
    // is correct on launch and persists while a sheet/modal is open (not tap-managed).
    val selectedTab: NavBarButton = NavBarButton.Wallet,
    val chatListUnreadCount: Int = 0,
) {
    /** Unread count to badge [button] with, or 0 for none. Only the Chats tab badges. */
    fun badgeCount(button: NavBarButton): Int = when (button) {
        NavBarButton.Chats -> chatListUnreadCount
        else -> 0
    }
}

@Composable
fun rememberNavigationBarState(
    selectedTab: NavBarButton = NavBarButton.Wallet,
    chatListUnreadCount: Int = 0,
): NavigationBarState {
    return produceState(
        initialValue = NavigationBarState(
            selectedTab = selectedTab,
            chatListUnreadCount = chatListUnreadCount,
        ),
        selectedTab, chatListUnreadCount,
    ) {
        value = NavigationBarState(
            selectedTab = selectedTab,
            chatListUnreadCount = chatListUnreadCount,
        )
    }.value
}

/**
 * The horizontal padding of the row the app floats [NavigationBar] in. Each edge takes
 * [FloatingChrome.horizontalInset], which the toast rising out of the bar shares. A left-aligned
 * Group Money bar instead starts at the screen's content margin, `dimens.inset`, so its leading edge
 * lines up with the tab's title and content.
 */
@Composable
fun navigationBarRowPadding(shell: NavBarShell, leftAligned: Boolean): PaddingValues {
    val inset = FloatingChrome.horizontalInset
    val start = if (shell == NavBarShell.GroupMoney && leftAligned) CodeTheme.dimens.inset else inset
    return PaddingValues(start = start, end = inset)
}

@Composable
fun NavigationBar(
    modifier: Modifier = Modifier,
    state: NavigationBarState,
    onButtonClick: (NavBarButton) -> Unit = {},
    // The You tab wears the account's own photo in place of its glyph once one is set (nodes
    // 9641:17130 and 9713:664). This module sits below the profile layer, so the caller supplies the
    // avatar and passes null when there is no photo. The modifier handed back already sizes, clips
    // and fades the slot; the avatar only has to fill it.
    avatar: (@Composable (Modifier) -> Unit)? = null,
    // The tab set to draw: Groups and Money.
    shell: NavBarShell = NavBarShell.GroupMoney,
    // Puts the pill at the start of the width it is given instead of centring it (the Left-Aligned
    // Tab Bar beta flag).
    leftAligned: Boolean = false,
) {
    val order = shell.tabs
    if (order.isEmpty()) return

    // The design frames glyph and name with 5pt above and below in an 86.5 x 50pt item (node
    // 10599:65384). The item wraps its column rather than fixing a height, so a large font scale
    // grows the bar instead of clipping the name.
    val itemPadding = CodeTheme.dimens.staticGrid.x1
    val indicatorOverhang = CodeTheme.dimens.staticGrid.x2
    // M3's labelMedium (12/500), the navigation bar's label role. Its 16sp line would leave the name
    // floating in slack under the glyph, so the name takes the font's own line height instead (~14
    // for Roboto at 12sp; Compose won't set a single line shorter than the font's height), which
    // keeps the bar at 58dp.
    val labelStyle = MaterialTheme.typography.labelMedium.copy(lineHeight = TextUnit.Unspecified)
    val selectedIndex = order.indexOf(state.selectedTab)
        .takeIf { it >= 0 && it <= order.lastIndex }
        ?: order.indexOf(NavBarButton.Wallet)

    // Tonal, not glass (redesign plan §0): an opaque backgroundSecondary capsule, the same on every
    // API level, over the scanner's camera as over a list.
    val pillBackground = Modifier.floatingSurface()
    val horizontalPadding = CodeTheme.dimens.grid.x1 + indicatorOverhang

    // The pill is sized to its tabs and centred in the width it is given (frames 1-01 and 1-02,
    // node 13729:411), or starts there when leftAligned. Each tab takes the earlier design's 86.5pt
    // item (node 10599:65384); 85 is the nearest fixed step.
    val pillWidth = Modifier
        .wrapContentWidth(if (leftAligned) Alignment.Start else Alignment.CenterHorizontally)
        .width(CodeTheme.dimens.staticGrid.x17 * order.size + horizontalPadding * 2)

    // The bar grows with the font scale but stops at NavBarMaxFontScale: past it the names of
    // neighbouring tabs run together and the badge's count outgrows its circle. iOS doesn't scale
    // its tab bar's names at all.
    val density = LocalDensity.current
    val barDensity = Density(density.density, density.fontScale.coerceAtMost(NavBarMaxFontScale))
    CompositionLocalProvider(LocalDensity provides barDensity) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .then(modifier)
                .then(pillWidth)
                .then(pillBackground)
                // Fixed, not window-scaled: the bar is 58 dp at every width.
                .padding(vertical = CodeTheme.dimens.staticGrid.x1)
                .padding(horizontal = horizontalPadding),
        ) {
            val itemWidth = maxWidth / order.size

            // Selected-state pill that slides to the active tab, drawn behind the icons. It takes the
            // row's height rather than one of its own, so it always frames the whole item, and reaches
            // indicatorOverhang past the item on each side into the bar's side padding, as the iOS bar
            // does. That leaves the end pills the same gap to the bar's edge as above and below.
            val indicatorOffset by animateDpAsState(
                targetValue = itemWidth * selectedIndex - indicatorOverhang,
                animationSpec = FloatingChrome.slideSpring(),
                label = "navBarIndicatorOffset",
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .offset { IntOffset(indicatorOffset.roundToPx(), 0) }
                    .wrapContentWidth(Alignment.Start, unbounded = true)
                    .width(itemWidth + indicatorOverhang * 2)
                    .background(CodeTheme.colors.fillSelected, CircleShape),
            )

            Row(modifier = Modifier.fillMaxWidth()) {
                order.fastForEach { button ->
                    val selected = button == state.selectedTab
                    // The unselected tabs dim to half, glyph and name alike, as iOS's bar does
                    // (TabBarItemStyle.unselectedOpacity); the unread badge stays at full strength.
                    val iconAlpha by animateFloatAsState(
                        targetValue = if (selected) 1f else NavBarUnselectedAlpha,
                        label = "navBarIconAlpha",
                    )
                    val badgeCount = state.badgeCount(button)
                    val interactionSource = remember { MutableInteractionSource() }
                    Box(modifier = Modifier.weight(1f)) {
                        // The press ripple, in the indicator's capsule: it reaches the same overhang
                        // past the item, so a press lights the shape the selection then slides into.
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .wrapContentWidth(unbounded = true)
                                .requiredWidth(itemWidth + indicatorOverhang * 2)
                                .clip(CircleShape)
                                .indication(interactionSource, ripple(color = CodeTheme.colors.textMain)),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag(button.testTag)
                                // Deliberately unclipped: the unread badge overhangs the icon's top-right
                                // corner and a clip would shave it. The ripple is drawn by the clipped
                                // box behind, which shares this interaction source.
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = null,
                                    onClick = { onButtonClick(button) },
                                )
                                .padding(vertical = itemPadding),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            NavBarGlyph(
                                button = button,
                                selected = selected,
                                badgeCount = badgeCount,
                                avatar = avatar,
                                glyphAlpha = { iconAlpha },
                                shell = shell,
                            )
                            Text(
                                modifier = Modifier.graphicsLayer { alpha = iconAlpha },
                                text = stringResource(button.label(shell)),
                                style = labelStyle,
                                color = CodeTheme.colors.textMain,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The design's glyph size, which sits off the 5dp grid (node 10599:65384); iOS draws 28 too. */
val NavBarGlyphSize = 28.dp

/** The largest font scale the tab names and the unread badge follow. */
const val NavBarMaxFontScale = 1.3f

/** How strongly an unselected tab's glyph and name draw: iOS's `TabBarItemStyle.unselectedOpacity`. */
const val NavBarUnselectedAlpha = 0.5f

/**
 * [button]'s Central glyph at the weight [selected] calls for, with its unread badge over the
 * top-right corner. The tab bar draws one per tab; Search draws the tab it was opened from in its
 * bar, so the way back reads as that tab, badge and all.
 *
 * [avatar] replaces the You tab's glyph with the account's photo (see [NavigationBar]).
 * [glyphAlpha] dims the glyph or photo while its tab is unselected; the badge stays at full strength.
 */
@Composable
fun NavBarGlyph(
    button: NavBarButton,
    selected: Boolean,
    badgeCount: Int,
    modifier: Modifier = Modifier,
    avatar: (@Composable (Modifier) -> Unit)? = null,
    glyphAlpha: () -> Float = { 1f },
    shell: NavBarShell = NavBarShell.GroupMoney,
) {
    // Sized to the glyph so a wide badge overflows it instead of widening it,
    // which would pull the glyph off the item's centre.
    Box(modifier = modifier.size(NavBarGlyphSize)) {
        if (button == NavBarButton.TipCard && avatar != null) {
            // The photo slot has its own unselected state (node 9713:664): the ring
            // thins from 2dp to 1dp and drops to 50%, which the slot's
            // 0.5 alpha then halves again. The photo itself keeps its size — the
            // ring is inset, and the padding around it does not change.
            val ringWidth by animateDpAsState(
                targetValue = if (selected) {
                    CodeTheme.dimens.thickBorder
                } else {
                    CodeTheme.dimens.border
                },
                label = "navBarAvatarRingWidth",
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = glyphAlpha() }
                    .padding(CodeTheme.dimens.thickBorder),
            ) {
                avatar(Modifier.fillMaxSize().clip(CircleShape))
                // Drawn over the photo rather than behind it, so the ring survives
                // whatever background the avatar paints for itself. glyphAlpha is
                // the ring's own fade, on top of the slot's — the two compose to
                // the 25% the unselected ring reads at.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .border(
                            ringWidth,
                            CodeTheme.colors.textMain.copy(alpha = glyphAlpha()),
                            CircleShape,
                        ),
                )
            }
        } else {
            FlipcashIcon(
                icon = button.icon(selected, shell),
                modifier = Modifier.graphicsLayer { alpha = glyphAlpha() },
                size = NavBarGlyphSize,
                tint = CodeTheme.colors.textMain,
            )
        }
        // Overlaps the glyph's top-right corner (node 10599:65444): a 17.5pt circle
        // starting 16pt into the glyph and rising 3.25pt above it, which leaves a
        // sliver of the pill above. Anchored by its start so a longer count ("12",
        // "99+") grows into the empty side of the item rather than over the glyph.
        // Full opacity regardless of tab selection — the count must stay readable
        // on an unselected tab.
        Badge(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = 16.dp, y = (-3.25).dp)
                .wrapContentSize(Alignment.TopStart, unbounded = true),
            count = badgeCount,
            color = CodeTheme.colors.unreadIndicator,
            textStyle = CodeTheme.typography.caption.copy(lineHeight = TextUnit.Unspecified),
            contentPadding = PaddingValues(horizontal = CodeTheme.dimens.staticGrid.x1),
            height = 17.5.dp,
        )
    }
}

/**
 * Stable UI-test anchor per tab. The glyphs carry no content description, so these ids address a
 * tab without depending on its label text or locale. They are what
 * `maestro/subflows/navigate_to_*.yaml` tap; keep them in sync with those flows.
 */
internal val NavBarButton.testTag: String
    get() = when (this) {
        NavBarButton.Scanner -> "nav_scanner"
        NavBarButton.Wallet -> "nav_wallet"
        NavBarButton.Chats -> "nav_chats"
        NavBarButton.TipCard -> "nav_tipcard"
    }

/** The tab's name under its glyph, in tab order Scan, Chat, Wallet, You (node 10642:1325). */
val NavBarButton.label: Int
    get() = when (this) {
        NavBarButton.Scanner -> R.string.title_tabScan
        NavBarButton.Chats -> R.string.title_tabChat
        NavBarButton.Wallet -> R.string.title_tabWallet
        NavBarButton.TipCard -> R.string.title_tabYou
    }

/**
 * The tab's name under [shell]. The Group Money shell renames Chats to Groups and Wallet to Money
 * (node 13729:413); every other tab keeps [label].
 */
fun NavBarButton.label(shell: NavBarShell): Int = when (shell) {
    NavBarShell.GroupMoney -> when (this) {
        NavBarButton.Chats -> R.string.title_tabGroups
        NavBarButton.Wallet -> R.string.title_tabMoney
        else -> label
    }
}

/**
 * The Central glyph for [this] tab at the weight its selection calls for, as iOS's
 * `HomeTab.icon(isSelected:)`: an outline until the tab is selected, where it fills in. The scanner
 * tab carries the Kik Code, and You the people circle (or the user's own photo; see the avatar
 * branch above).
 *
 * Under [NavBarShell.GroupMoney] Groups wears `group1` in both states: Central has no filled
 * two-people glyph, so the dim and the indicator carry its selection, as on iOS. Money keeps the
 * wallet.
 */
internal fun NavBarButton.icon(selected: Boolean, shell: NavBarShell): CentralIcon =
    if (shell == NavBarShell.GroupMoney && this == NavBarButton.Chats) {
        CentralIcon.group1
    } else {
        when (this) {
            NavBarButton.Scanner -> if (selected) CentralIcon.kikCodeFilled else CentralIcon.kikCode
            NavBarButton.Chats -> if (selected) CentralIcon.chatBubblesFilled else CentralIcon.chatBubbles
            NavBarButton.Wallet -> if (selected) CentralIcon.wallet5Filled else CentralIcon.wallet5
            NavBarButton.TipCard -> if (selected) CentralIcon.peopleCircleFilled else CentralIcon.peopleCircle
        }
    }

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun NavigationBarPreview() {
    NavigationBar(
        state = rememberNavigationBarState(chatListUnreadCount = 100),
        onButtonClick = { }
    )
}

/**
 * The You tab's photo slot in both of its states (node 9713:664) — a flat fill stands in for the
 * photo, since a preview has no profile to read.
 */
@Preview(name = "Avatar, You tab unselected")
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun NavigationBarAvatarUnselectedPreview() {
    NavigationBar(
        state = rememberNavigationBarState(selectedTab = NavBarButton.Wallet),
        onButtonClick = { },
        avatar = { modifier -> Box(modifier.background(CodeTheme.colors.coverPlaceholder)) },
    )
}

@Preview(name = "Avatar, You tab selected")
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun NavigationBarAvatarSelectedPreview() {
    NavigationBar(
        state = rememberNavigationBarState(selectedTab = NavBarButton.TipCard),
        onButtonClick = { },
        avatar = { modifier -> Box(modifier.background(CodeTheme.colors.coverPlaceholder)) },
    )
}

/**
 * The You tab with no photo to draw (node 10000:111297) — the people-circle fallback, selected, so
 * the filled twin gets a preview of its own rather than only appearing in the screenshot test.
 */
@Preview(name = "No photo, You tab selected")
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun NavigationBarNoAvatarSelectedPreview() {
    NavigationBar(
        state = rememberNavigationBarState(selectedTab = NavBarButton.TipCard),
        onButtonClick = { },
    )
}
