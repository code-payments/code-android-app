package com.flipcash.app.messenger.internal.screens.profile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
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
import com.getcode.ui.components.button.FlipcashButton
import dev.chrisbanes.haze.rememberHazeState
import java.io.File
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the public group profile's Bleed page and the private request bar to PNGs under
 * `build/screenshots/`, to set beside the iOS frames. Not an assertion test. API 32, where Haze
 * falls back from the RuntimeShader blur Robolectric can't run.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], qualifiers = "w400dp-h900dp-xhdpi")
class PublicGroupProfileScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val now = Instant.fromEpochSeconds(1_800_000_000)

    private fun media(seed: Byte, hash: String) = MediaItem(
        listOf(
            MediaItemRendition(
                role = MediaItemRendition.Role.DISPLAY,
                blobId = BlobId(ByteArray(32) { seed }),
                blob = BlobMetadata("image/jpeg", 1, "", ImageMetadata(800, 600, hash)),
            ),
        ),
    )

    private fun person(id: Int, name: String, ago: kotlin.time.Duration?, isCreator: Boolean = false) = SampledChatter(
        userProfile = UserProfile(
            displayName = name, socialAccounts = emptyList(), phoneNumber = null, email = null,
            userId = listOf(id.toByte()),
        ),
        lastSentAt = ago?.let { now - it },
        isCreator = isCreator,
    )

    private val busyChatters = listOf(
        person(1, "Jeff", 2.minutes, isCreator = true),
        person(2, "Grace", 9.minutes),
        person(3, "Alan", 1.hours),
        person(4, "Ada", 5.hours),
        person(5, "Edsger", 1.days),
        person(6, "Barbara", 2.days),
        person(7, "Ken", 3.days),
        person(8, "Old timer", 20.days),
    )

    private val access = BlobAccessContext.ChatProfile(ChatId(ByteArray(32) { 9 }))

    private fun busy() = PublicGroupProfileContent(
        title = "Jeffy Holders",
        memberCount = 248,
        description = "The home of Jeffy. Hold some to chat, hold a little more to call it home.",
        cover = media(1, "L9AB*A%LPqys8_H=yDR5nMMeVXR5"),
        avatar = media(2, "LEHV6nWB2yk8pyo0adR*.7kCMdnj"),
        access = access,
        requirements = listOf(
            RequirementTileContent(PublicGroupRequirementTile.Purpose.Join, "$10", PublicGroupToken(Mint(ByteArray(32) { 1 }.toList()), "Jeffy", null), false),
            RequirementTileContent(PublicGroupRequirementTile.Purpose.Chat, "$25", PublicGroupToken(Mint(ByteArray(32) { 1 }.toList()), "Jeffy", null), false),
        ),
        yourBalance = "$12.40 of Jeffy",
        pulse = PublicGroupPulse.of(busyChatters, now),
        host = busyChatters.first(),
    )

    private fun quiet() = PublicGroupProfileContent(
        title = "Night Owls",
        memberCount = 3,
        description = null,
        cover = null,
        avatar = media(3, "LKN]Rv%2Tw=w]~RBVZRi};RPxuwH"),
        access = access,
        requirements = listOf(
            RequirementTileContent(PublicGroupRequirementTile.Purpose.JoinAndChat, "$5", null, true),
        ),
        yourBalance = null,
        pulse = PublicGroupPulse.of(listOf(person(1, "Mo", 12.days, isCreator = true)), now),
        host = person(1, "Mo", 12.days, isCreator = true),
    )

    @Composable
    private fun Page(content: PublicGroupProfileContent, isMember: Boolean, scrollState: ScrollState? = null) {
        val scroll = scrollState ?: androidx.compose.foundation.rememberScrollState()
        PublicGroupProfile(
            content = content,
            now = now,
            onBack = {},
            onSelectPerson = {},
            onSeeChatters = {},
            onToken = {},
            actions = {
                if (isMember) PublicGroupOutlineButton(text = "Edit Group", onClick = {})
                PublicGroupOutlineButton(text = "Share", onClick = {})
            },
            footer = if (isMember) {
                { PublicGroupClosingButton(text = "Leave Chat", isLoading = false, onClick = {}) }
            } else null,
            pinned = {
                FlipcashButton(text = "Open Chat", onClick = {}, modifier = Modifier.fillMaxWidth())
            },
            scrollState = scroll,
        )
    }

    private fun render(
        file: String,
        scrollBy: Int = 0,
        dark: Boolean = true,
        fontScale: Float = 1f,
        frames: Int = 30,
        content: @Composable (ScrollState) -> Unit,
    ) {
        composeRule.mainClock.autoAdvance = false
        var scroll: ScrollState? = null
        composeRule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                FlipcashTheme(darkTheme = dark) {
                    Box(Modifier.fillMaxSize().background(CodeTheme.colors.backgroundMain)) {
                        val state = androidx.compose.foundation.rememberScrollState()
                        scroll = state
                        content(state)
                    }
                }
            }
        }
        repeat(frames) { composeRule.mainClock.advanceTimeByFrame() }
        if (scrollBy > 0) {
            composeRule.runOnIdle {
                kotlinx.coroutines.runBlocking { scroll!!.scrollTo(scrollBy) }
                Snapshot.sendApplyNotifications()
            }
            repeat(30) { composeRule.mainClock.advanceTimeByFrame() }
        }
        capture(file)
    }

    @Test
    fun busyCoverMember() = render("public_group_busy_member.png") { Page(busy(), isMember = true, it) }

    /** A short screen, scrolled until the cover is under the bar, which fills with the page colour. */
    @Test
    @Config(sdk = [32], qualifiers = "w400dp-h640dp-xhdpi")
    fun busyCoverScrolled() = render("public_group_busy_scrolled.png", scrollBy = 700) { Page(busy(), isMember = true, it) }

    /** The Bleed page's light palette, ready for when the app follows the system appearance (PR 16). */
    @Test
    fun busyCoverMemberLight() = render("public_group_busy_member_light.png", dark = false) { Page(busy(), isMember = true, it) }

    /** The largest font scale: nothing clips, the tiles stay side by side and the amounts shrink to fit. */
    @Test
    @Config(sdk = [32], qualifiers = "w400dp-h1600dp-xhdpi")
    fun busyCoverMemberFontScale2() = render("public_group_busy_member_fs2.png", fontScale = 2f) { Page(busy(), isMember = true, it) }

    /** Everyone in the sample, from the facepile, in a tray over the page. */
    @Test
    fun chattersTray() = render("public_group_chatters_tray.png", frames = 120) {
        Page(busy(), isMember = true, it)
        ChattersTray(chatters = busyChatters, onDismiss = {}, onPicked = {})
    }

    @Test
    fun quietAvatarVisitor() = render("public_group_quiet_avatar.png") { Page(quiet(), isMember = false, it) }

    @Test
    fun privateRequested() = render("private_group_requested.png") {
        Box(Modifier.fillMaxSize()) {
            PrivateJoinBar(
                join = PrivateGroupJoin.Requested(kotlin.time.Clock.System.now() - 2.hours),
                hostName = "Jeff",
                lobbyCall = null,
                onRequest = {},
                onCancel = {},
                hazeState = rememberHazeState(),
                onHeightChanged = {},
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    private fun capture(name: String) {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
