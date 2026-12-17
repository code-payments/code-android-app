package com.flipcash.app.messenger.internal.screens.profile

import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.flipcash.app.messenger.internal.MemberActions
import com.flipcash.app.messenger.internal.MembershipCheck
import com.flipcash.app.messenger.internal.ScreenshotTheme
import com.flipcash.services.models.UserProfile
import com.getcode.theme.CodeTheme
import com.getcode.theme.ColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.time.Instant

/**
 * The ⋯ popup on the group avatar tray: its rows are readable on its own surface in both
 * appearances. It once drew `brandLight` (#303031 in both) under `textMain`, which is black in the
 * light appearance, so Report was black on near-black.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h800dp-xhdpi")
class GroupAvatarTrayMenuTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val profile = UserProfile(
        displayName = "Grace Hopper", socialAccounts = emptyList(), phoneNumber = null, email = null,
        userId = listOf(7),
    )

    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = maxOf(a.luminance(), b.luminance()) to minOf(a.luminance(), b.luminance())
        return (hi + 0.05f) / (lo + 0.05f)
    }

    private fun schemeFor(dark: Boolean): ColorScheme {
        lateinit var scheme: ColorScheme
        composeRule.setContent { ScreenshotTheme(dark) { scheme = CodeTheme.colors } }
        composeRule.waitForIdle()
        return scheme
    }

    private fun assertRowsReadable(dark: Boolean) {
        val colors = schemeFor(dark)
        val container = trayMenuContainer(colors)
        TrayMenuRow.entries.forEach { row ->
            val ratio = contrast(trayMenuTint(row, colors), container)
            assertTrue("$row on the popup, dark=$dark: contrast $ratio", ratio >= 4.5f)
        }
    }

    @Test
    fun `every row reads on the popup surface in the light appearance`() = assertRowsReadable(dark = false)

    @Test
    fun `every row reads on the popup surface in the dark appearance`() = assertRowsReadable(dark = true)

    private fun assertReportIsError(dark: Boolean) {
        val colors = schemeFor(dark)
        assertEquals(colors.textError, trayMenuTint(TrayMenuRow.Report, colors))
        assertEquals(colors.textError, trayMenuTint(TrayMenuRow.Remove, colors))
    }

    @Test
    fun `Report is the error text colour in the light appearance`() = assertReportIsError(dark = false)

    @Test
    fun `Report is the error text colour in the dark appearance`() = assertReportIsError(dark = true)

    @Test
    fun `Report carries the flag icon`() {
        assertEquals(Icons.Outlined.Flag, TrayMenuRow.Report.icon())
    }

    private fun assertNotBrandLight(dark: Boolean) {
        val colors = schemeFor(dark)
        assertNotEquals(colors.brandLight, trayMenuContainer(colors))
    }

    @Test
    fun `the popup does not draw the near-black brand surface in light`() = assertNotBrandLight(dark = false)

    @Test
    fun `the popup does not draw the near-black brand surface in dark`() = assertNotBrandLight(dark = true)

    private fun assertOpenMenuShowsRows(dark: Boolean, actions: MemberActions, rows: List<String>) {
        composeRule.setContent {
            ScreenshotTheme(dark) {
                GroupAvatarTrayContent(
                    profile = profile, name = profile.displayName, handle = "@grace",
                    groupTitle = "Book Club", actions = actions, silence = null,
                    now = Instant.fromEpochSeconds(1_800_000_000), cta = TrayCta.ViewProfile,
                    onCta = {}, onReport = {}, onRestrict = {}, onLift = {}, onRemove = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithTag("tray_more").performClick()
        composeRule.waitForIdle()
        rows.forEach { composeRule.onNodeWithTag(it).assertIsDisplayed() }
    }

    @Test
    fun `an open menu shows Report for a member, light and dark`() {
        assertOpenMenuShowsRows(false, MemberActions.None, listOf("tray_menu_report"))
    }

    @Test
    fun `an open menu shows Report for a member in dark`() {
        assertOpenMenuShowsRows(true, MemberActions.None, listOf("tray_menu_report"))
    }

    @Test
    fun `an open host menu shows Restrict and Remove, light`() {
        assertOpenMenuShowsRows(
            false, MemberActions(restrict = true, remove = true),
            listOf("tray_menu_restrict", "tray_menu_remove"),
        )
    }

    @Test
    fun `an open host menu shows Lift and Remove, dark`() {
        assertOpenMenuShowsRows(
            true, MemberActions(lift = true, remove = true, showsRestriction = true),
            listOf("tray_menu_lift", "tray_menu_remove"),
        )
    }

    private fun assertDisabledRowsAreDimmed(dark: Boolean) {
        val colors = schemeFor(dark)
        val dimmed = colors.textMain.copy(alpha = 0.38f)
        TrayMenuRow.entries.forEach { row ->
            assertEquals("$row enabled, dark=$dark", trayMenuTint(row, colors), trayMenuRowColor(row, true, colors))
            assertEquals("$row disabled, dark=$dark", dimmed, trayMenuRowColor(row, false, colors))
            assertNotEquals("$row disabled must not keep its tint, dark=$dark", trayMenuTint(row, colors), dimmed)
        }
    }

    @Test
    fun `a disabled row draws the dimmed content colour in the light appearance`() = assertDisabledRowsAreDimmed(false)

    @Test
    fun `a disabled row draws the dimmed content colour in the dark appearance`() = assertDisabledRowsAreDimmed(true)

    @Test
    fun `host rows are disabled until the roster confirms and Report never is`() {
        MembershipCheck.entries.forEach { check ->
            val actions = MemberActions(restrict = true, lift = true, remove = true, check = check)
            val confirmed = check == MembershipCheck.Confirmed
            listOf(TrayMenuRow.Restrict, TrayMenuRow.Lift, TrayMenuRow.Remove).forEach {
                assertEquals("$it with $check", confirmed, trayMenuRowEnabled(it, actions))
            }
            assertTrue(trayMenuRowEnabled(TrayMenuRow.Report, actions))
        }
    }
}
