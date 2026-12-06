package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.BlobAccessContext
import com.flipcash.services.models.chat.BlobId
import com.flipcash.services.models.chat.BlobMetadata
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.models.chat.ImageMetadata
import com.flipcash.services.models.chat.MediaItem
import com.flipcash.services.models.chat.MediaItemRendition
import com.flipcash.services.models.chat.SampledChatter
import com.getcode.solana.keys.Mint
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.SystemBarIconsState
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The public group profile's behaviour: what its taps open, how the status bar's icons follow the
 * page as the cover scrolls under the bar, and the chatters tray opening a pick only once it has gone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "w400dp-h640dp-xhdpi")
class PublicGroupProfileTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    /** The bar icon requests [showPage] provides; the app's root applies them to the window. */
    private lateinit var barIcons: SystemBarIconsState

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val jeffy = PublicGroupToken(Mint(ByteArray(32) { 1 }.toList()), "Jeffy", null)

    private fun person(id: Int, name: String, ago: Duration, isCreator: Boolean = false) = SampledChatter(
        userProfile = UserProfile(
            displayName = name, socialAccounts = emptyList(), phoneNumber = null, email = null,
            userId = listOf(id.toByte()),
        ),
        lastSentAt = now - ago,
        isCreator = isCreator,
    )

    private val host = person(1, "Jeff", 2.minutes, isCreator = true)
    private val chatters = listOf(host, person(2, "Grace", 9.minutes), person(3, "Alan", 1.hours))

    private fun content(withCover: Boolean) = PublicGroupProfileContent(
        title = "Jeffy Holders",
        memberCount = 248,
        description = "The home of Jeffy.",
        cover = if (withCover) {
            MediaItem(
                listOf(
                    MediaItemRendition(
                        role = MediaItemRendition.Role.DISPLAY,
                        blobId = BlobId(ByteArray(32) { 1 }),
                        blob = BlobMetadata("image/jpeg", 1, "", ImageMetadata(800, 600, "L9AB*A%LPqys8_H=yDR5nMMeVXR5")),
                    ),
                ),
            )
        } else {
            null
        },
        avatar = null,
        access = BlobAccessContext.ChatProfile(ChatId(ByteArray(32) { 9 })),
        requirements = listOf(
            RequirementTileContent(PublicGroupRequirementTile.Purpose.Join, "$10", jeffy, false),
            RequirementTileContent(PublicGroupRequirementTile.Purpose.Chat, "$25", jeffy, false),
        ),
        yourBalance = "$12.40 of Jeffy",
        pulse = PublicGroupPulse.of(chatters, now),
        host = host,
    )

    @Test
    fun `the facepile opens everyone chatting, the host row the host, and a chip its token`() {
        var seeAll = 0
        val selected = mutableListOf<SampledChatter>()
        val tokens = mutableListOf<PublicGroupToken>()
        composeRule.setContent {
            FlipcashTheme {
                PublicGroupProfile(
                    content = content(withCover = true),
                    now = now,
                    onBack = {},
                    onSelectPerson = { selected += it },
                    onSeeChatters = { seeAll++ },
                    onToken = { tokens += it },
                )
            }
        }

        composeRule.onNodeWithTag("group-profile-token-chat", useUnmergedTree = true).performClick()
        composeRule.onNodeWithTag("group-profile-see-chatters", useUnmergedTree = true).performClick()
        composeRule.onNodeWithContentDescription("Hosted by Jeff").performClick()

        assertEquals(listOf(jeffy), tokens)
        assertEquals(1, seeAll)
        assertEquals(listOf(host), selected)
    }

    /** A short screen, so the page scrolls well past the cover. */
    @Test
    @Config(sdk = [32], qualifiers = "w400dp-h400dp-xhdpi")
    fun `over a cover photo the status icons are light, and past it they follow a light page`() {
        val scroll = showPage(darkTheme = false, withCover = true)
        assertTrue(lightIcons(), "dark icons over the cover photo")

        scrollPastCover(scroll)
        assertFalse(lightIcons(), "light icons on a light page past the cover")
    }

    /** A short screen, so the page scrolls well past the cover. */
    @Test
    @Config(sdk = [32], qualifiers = "w400dp-h400dp-xhdpi")
    fun `on a dark page the status icons stay light past the cover`() {
        val scroll = showPage(darkTheme = true, withCover = true)
        scrollPastCover(scroll)
        assertTrue(lightIcons())
    }

    @Test
    fun `under a cover photo a light page keeps dark navigation icons`() {
        showPage(darkTheme = false, withCover = true)
        assertFalse(barIcons.lightNavigationBarIcons, "light navigation icons on a light page")
    }

    @Test
    fun `a dark page has light navigation icons`() {
        showPage(darkTheme = true, withCover = true)
        assertTrue(barIcons.lightNavigationBarIcons, "dark navigation icons on a dark page")
    }

    /**
     * In light appearance the bar's controls take the dark scheme over the cover photo, but a menu
     * they open keeps the page's light scheme, over the cover and past it.
     */
    @Test
    @Config(sdk = [32], qualifiers = "w400dp-h400dp-xhdpi")
    fun `over a cover photo the bar's glyph is light, but its menu keeps a light page's scheme`() {
        var glyphDark: Boolean? = null
        var menuDark: Boolean? = null
        val scroll = showPage(darkTheme = false, withCover = true) {
            glyphDark = CodeTheme.colors.isDark
            ProvidePageColorScheme { menuDark = CodeTheme.colors.isDark }
        }
        assertEquals(true, glyphDark, "the glyph over the cover photo is not in the dark scheme")
        assertEquals(false, menuDark, "the menu over the cover photo is not in the page's scheme")

        scrollPastCover(scroll)
        assertEquals(false, glyphDark, "the glyph past the cover does not follow the page")
        assertEquals(false, menuDark, "the menu past the cover is not in the page's scheme")
    }

    @Test
    fun `with no cover photo a light page has dark status icons from the start`() {
        showPage(darkTheme = false, withCover = false)
        assertFalse(lightIcons())
    }

    @Test
    fun `the status icons go back to the app's when the page leaves`() {
        val state = SystemBarIconsState(appIsDark = false)
        var shown by mutableStateOf(true)
        composeRule.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides state) {
                FlipcashTheme(darkTheme = false) {
                    if (shown) {
                        PublicGroupProfile(
                            content = content(withCover = true),
                            now = now,
                            onBack = {},
                            onSelectPerson = {},
                            onSeeChatters = {},
                            onToken = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(state.lightStatusBarIcons)

        shown = false
        composeRule.waitForIdle()
        assertFalse(state.lightStatusBarIcons, "the light app's dark icons were not put back")
    }

    @Test
    fun `a pick in the chatters tray closes the tray before it opens the person`() {
        val events = mutableListOf<String>()
        var listing by mutableStateOf(true)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme {
                if (listing) {
                    ChattersTray(
                        chatters = chatters,
                        onDismiss = {
                            events += "dismiss"
                            listing = false
                        },
                        onPicked = { events += "open ${it.userProfile.displayName}" },
                    )
                }
            }
        }
        repeat(60) { composeRule.mainClock.advanceTimeByFrame() }

        composeRule.onNodeWithText("Grace").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(emptyList(), events, "the person opened while the tray was still up")

        repeat(120) { composeRule.mainClock.advanceTimeByFrame() }
        composeRule.waitForIdle()
        assertEquals(listOf("dismiss", "open Grace"), events)
    }

    private fun showPage(
        darkTheme: Boolean,
        withCover: Boolean,
        menu: @Composable RowScope.() -> Unit = {},
    ): ScrollState {
        lateinit var scroll: ScrollState
        barIcons = SystemBarIconsState(appIsDark = darkTheme)
        composeRule.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides barIcons) {
                FlipcashTheme(darkTheme = darkTheme) {
                    scroll = rememberScrollState()
                    PublicGroupProfile(
                        content = content(withCover),
                        now = now,
                        onBack = {},
                        onSelectPerson = {},
                        onSeeChatters = {},
                        onToken = {},
                        menu = menu,
                        footer = { PublicGroupClosingButton(text = "Leave Chat", isLoading = false, onClick = {}) },
                        scrollState = scroll,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        return scroll
    }

    private fun scrollPastCover(scroll: ScrollState) {
        composeRule.runOnIdle { runBlocking { scroll.scrollTo(scroll.maxValue) } }
        composeRule.waitForIdle()
        assertTrue(scroll.value > 0, "the page did not scroll")
    }

    /** Whether the page asks for light status icons, for a dark backdrop. */
    private fun lightIcons(): Boolean = barIcons.lightStatusBarIcons
}
