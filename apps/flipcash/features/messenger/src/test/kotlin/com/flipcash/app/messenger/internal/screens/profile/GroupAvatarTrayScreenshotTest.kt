package com.flipcash.app.messenger.internal.screens.profile

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.flipcash.app.messenger.internal.MemberActions
import com.flipcash.app.messenger.internal.MembershipCheck
import com.flipcash.app.messenger.internal.ScreenshotTheme
import com.flipcash.app.messenger.internal.appearanceName
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.chat.SilenceState
import com.getcode.theme.CodeTheme
import com.flipcash.services.models.chat.ChatId
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Renders the group avatar tray's states (member, host, host on a restricted member, a person no
 * longer in the group, View Profile) to PNGs under `build/screenshots/`, to set beside the design
 * frames. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h800dp-xhdpi")
class GroupAvatarTrayScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private var dark = true

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val restricted = SilenceState.Until(now + 6.hours + 12.minutes)
    private val profile = UserProfile(
        displayName = "Grace Hopper", socialAccounts = emptyList(), phoneNumber = null, email = null,
        userId = listOf(7),
    )

    private fun render(
        actions: MemberActions,
        silence: SilenceState? = null,
        cta: TrayCta = TrayCta.OpenDm(ChatId(ByteArray(32) { 6 })),
        file: String,
    ) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            ScreenshotTheme(dark) {
                Box(modifier = Modifier.width(412.dp).background(CodeTheme.colors.surface)) {
                    GroupAvatarTrayContent(
                        profile = profile,
                        name = profile.displayName,
                        handle = "@grace",
                        groupTitle = "Book Club",
                        actions = actions,
                        silence = silence,
                        now = now,
                        cta = cta,
                        onCta = {},
                        onReport = {},
                        onRestrict = {},
                        onLift = {},
                        onRemove = {},
                        onDismiss = {},
                    )
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        capture(file)
    }

    @Test
    fun rendersMemberTray() = render(MemberActions.None, file = "group_avatar_tray_member.png")

    @Test
    fun rendersHostTray() =
        render(MemberActions(restrict = true, remove = true), file = "group_avatar_tray_host.png")

    @Test
    fun rendersHostTrayOnRestrictedMember() = render(
        MemberActions(lift = true, remove = true, showsRestriction = true),
        silence = restricted,
        file = "group_avatar_tray_host_restricted.png",
    )

    @Test
    fun rendersNotAMemberTray() = render(
        MemberActions(restrict = true, remove = true, check = MembershipCheck.NotMember),
        file = "group_avatar_tray_not_member.png",
    )

    @Test
    fun rendersViewProfileTray() =
        render(MemberActions.None, cta = TrayCta.ViewProfile, file = "group_avatar_tray_view_profile.png")

    @Test
    fun rendersMemberTrayLight() {
        dark = false
        rendersMemberTray()
    }

    @Test
    fun rendersHostTrayLight() {
        dark = false
        rendersHostTray()
    }

    @Test
    fun rendersHostTrayOnRestrictedMemberLight() {
        dark = false
        rendersHostTrayOnRestrictedMember()
    }

    @Test
    fun rendersNotAMemberTrayLight() {
        dark = false
        rendersNotAMemberTray()
    }

    @Test
    fun rendersViewProfileTrayLight() {
        dark = false
        rendersViewProfileTray()
    }

    private fun capture(name: String) {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val width = root.width.takeIf { it > 0 } ?: 1080
        val height = root.height.takeIf { it > 0 } ?: 1920
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val cropped = bitmap.trimmedToDrawnArea()
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, appearanceName(name, dark))
        file.outputStream().use { cropped.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${cropped.width}x${cropped.height})")
    }

    private fun Bitmap.trimmedToDrawnArea(): Bitmap {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (pixels[y * width + x] ushr 24 == 0) continue
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        if (right < left || bottom < top) return this
        return Bitmap.createBitmap(this, left, top, right - left + 1, bottom - top + 1)
    }
}
