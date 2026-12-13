package com.getcode.theme

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame

/**
 * The one accent resolver, [rememberAccentRoles], and [CodeTheme.accentRoles] read under it
 * (docs/specs/appearance-tray-and-device-colors.md, cases C2, C5, C6, C11 and C12). Robolectric here
 * has no API 30 runtime, so an older device is the `supported = false` overload.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AccentRolesResolverTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `C2 C11 an unsupported device reads no palette and draws blue`() {
        val source = CountingSource(Amber)
        lateinit var roles: AccentRoles
        composeTestRule.setContent {
            roles = rememberAccentRoles(useDeviceColors = true, supported = false, source = source)
        }
        composeTestRule.waitForIdle()
        assertEquals(0, source.reads)
        assertSame(AccentRoles.Blue, roles)
    }

    @Test
    fun `C11 device colours off reads no palette and draws blue`() {
        val source = CountingSource(Amber)
        lateinit var roles: AccentRoles
        composeTestRule.setContent {
            roles = rememberAccentRoles(useDeviceColors = false, supported = true, source = source)
        }
        composeTestRule.waitForIdle()
        assertEquals(0, source.reads)
        assertSame(AccentRoles.Blue, roles)
    }

    @Test
    fun `C6 a palette read that throws draws blue`() {
        val source = AccentPaletteSource { error("no palette") }
        lateinit var roles: AccentRoles
        composeTestRule.setContent {
            roles = rememberAccentRoles(useDeviceColors = true, supported = true, source = source)
        }
        composeTestRule.waitForIdle()
        assertSame(AccentRoles.Blue, roles)
    }

    @Test
    fun `C6 a short palette draws blue`() {
        val source = CountingSource(Amber.dropLast(1))
        lateinit var roles: AccentRoles
        composeTestRule.setContent {
            roles = rememberAccentRoles(useDeviceColors = true, supported = true, source = source)
        }
        composeTestRule.waitForIdle()
        assertEquals(1, source.reads)
        assertSame(AccentRoles.Blue, roles)
    }

    @Test
    fun `the system source supplies a palette the resolver accepts`() {
        lateinit var roles: AccentRoles
        lateinit var context: Context
        composeTestRule.setContent {
            context = androidx.compose.ui.platform.LocalContext.current
            roles = rememberAccentRoles(useDeviceColors = true)
        }
        composeTestRule.waitForIdle()
        val tones = SystemAccentPaletteSource.read(context)
        assertEquals(13, tones.size)
        val palette = AccentPalette.of(tones)
        assertEquals(palette?.let { AccentRoles.fromPalette(it) } ?: AccentRoles.Blue, roles)
    }

    @Test
    fun `C12 the switch, the appearance and a new configuration each change the roles in one composition`() {
        val source = CountingSource(Amber)
        var useDeviceColors by mutableStateOf(false)
        var appDark by mutableStateOf(false)
        lateinit var baseConfiguration: Configuration
        var configuration: Configuration? by mutableStateOf(null)
        val markers = mutableSetOf<Any>()
        lateinit var seen: AccentRoleSet
        lateinit var pinned: AccentRoleSet

        composeTestRule.setContent {
            baseConfiguration = LocalConfiguration.current
            CompositionLocalProvider(LocalConfiguration provides (configuration ?: baseConfiguration)) {
                val roles = rememberAccentRoles(
                    useDeviceColors = useDeviceColors,
                    supported = true,
                    source = source,
                )
                ProvideColorScheme(if (appDark) DarkScheme else LightScheme) {
                    CompositionLocalProvider(LocalAccentRoles provides roles) {
                        markers += remember { Any() }
                        seen = CodeTheme.accentRoles
                        // A surface pinned to the dark scheme, as the photo quote panel is.
                        ProvideColorScheme(DarkScheme) { pinned = CodeTheme.accentRoles }
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        assertEquals(AccentRoles.Blue.light, seen)
        assertEquals(AccentRoles.Blue.dark, pinned, "pinned-dark scope in a light app")
        assertEquals(0, source.reads)

        useDeviceColors = true
        composeTestRule.waitForIdle()
        val amber = AccentRoles.fromPalette(AccentPalette.of(Amber)!!)
        assertEquals(amber.light, seen)
        assertEquals(amber.dark, pinned, "pinned-dark scope in a light app")
        assertEquals(1, source.reads)

        // App Dark while the OS (Robolectric's default configuration) is light.
        appDark = true
        composeTestRule.waitForIdle()
        assertEquals(amber.dark, seen)
        assertEquals(1, source.reads, "the appearance reads no palette")

        // A wallpaper change delivered as a new configuration with a new palette.
        source.colors = Teal
        configuration = Configuration(baseConfiguration).apply { densityDpi = baseConfiguration.densityDpi + 1 }
        composeTestRule.waitForIdle()
        val teal = AccentRoles.fromPalette(AccentPalette.of(Teal)!!)
        assertNotEquals(amber.dark, teal.dark)
        assertEquals(teal.dark, seen)
        assertEquals(2, source.reads)

        useDeviceColors = false
        composeTestRule.waitForIdle()
        assertEquals(AccentRoles.Blue.dark, seen)

        assertEquals(1, markers.size, "the composition was not recreated")
    }

    @Test
    @Config(sdk = [34], qualifiers = "night")
    fun `C5 an app in light on a dark OS draws the light column, and a pinned-dark scope the dark one`() {
        val source = CountingSource(Amber)
        var useDeviceColors by mutableStateOf(false)
        var osNight = false
        lateinit var seen: AccentRoleSet
        lateinit var pinned: AccentRoleSet

        composeTestRule.setContent {
            osNight = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            val roles = rememberAccentRoles(useDeviceColors = useDeviceColors, supported = true, source = source)
            ProvideColorScheme(LightScheme) {
                CompositionLocalProvider(LocalAccentRoles provides roles) {
                    seen = CodeTheme.accentRoles
                    ProvideColorScheme(DarkScheme) { pinned = CodeTheme.accentRoles }
                }
            }
        }

        composeTestRule.waitForIdle()
        check(osNight) { "the OS configuration is not night" }
        assertEquals(AccentRoles.Blue.light, seen)
        assertEquals(AccentRoles.Blue.dark, pinned)

        useDeviceColors = true
        composeTestRule.waitForIdle()
        val amber = AccentRoles.fromPalette(AccentPalette.of(Amber)!!)
        assertEquals(amber.light, seen, "the app's light theme wins over the OS's dark")
        assertEquals(amber.dark, pinned, "pinned-dark scope in a light app on a dark OS")
        assertEquals(1, source.reads)
    }

    private class CountingSource(var colors: List<Color>) : AccentPaletteSource {
        var reads = 0
        override fun read(context: Context): List<Color> {
            reads++
            return colors
        }
    }

    private companion object {
        val Amber = AccentRoleFixtures.palettes.getValue("amber").map { Color(it) }
        val Teal = AccentRoleFixtures.palettes.getValue("teal").map { Color(it) }
        val DarkScheme: ColorScheme = CodeDefaultColorScheme
        /**
         * The default scheme marked light. `isDark` has a private setter and this module holds no
         * light scheme (the app's is in `apps/flipcash/shared/theme`); the accessor reads only
         * `isDark`, so flipping it on a copy is enough here.
         */
        val LightScheme: ColorScheme = CodeDefaultColorScheme.copy().apply {
            ColorScheme::class.java.getDeclaredMethod("setDark", Boolean::class.javaPrimitiveType)
                .apply { isAccessible = true }
                .invoke(this, false)
            check(!isDark)
        }
    }
}
