package com.flipcash.app.internal.ui

import android.content.ComponentCallbacks
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.Looper
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.LocalAppearanceStore
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.app.theme.internal.FlipcashDarkColors
import com.flipcash.app.theme.internal.FlipcashLightColors
import com.getcode.theme.AccentRoles
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalAccentRoles
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.StayDarkSystemBars
import com.getcode.theme.SystemBarIconsState
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import org.w3c.dom.Element
import java.io.File
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The app follows the system appearance (redesign PR 16): the launch window and splash take the
 * colours of the system's appearance, or of the stored theme where that is the app's night mode, a
 * stored theme applies in every build, and a switch of appearance recomposes MainActivity in place
 * instead of recreating it mid-scan or mid-send, with the bars and the window background following
 * it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class FollowSystemAppearanceTest {

    @Test
    fun `MainActivity handles a uiMode change itself`() {
        assertTrue("uiMode" in mainActivityConfigChanges(), "MainActivity would be recreated by an appearance switch")
    }

    @Test
    fun `a switch of the system's appearance recomposes the theme without recreating the activity`() {
        val controller = launchLikeMainActivity()
        val activity = controller.get()
        var composition: Any? = null
        var dark: Boolean? = null
        activity.setContent {
            composition = remember { Any() }
            FlipcashTheme(darkTheme = isSystemInDarkTheme()) { dark = CodeTheme.colors.isDark }
        }
        settle()
        val before = assertNotNull(composition)
        assertEquals(false, dark, "the light system drew a dark theme")

        controller.switchSystemToDark()

        assertSame(activity, controller.get(), "the activity was recreated")
        assertSame(before, composition, "the composition was rebuilt rather than recomposed")
        assertEquals(true, dark, "the theme did not follow the system into dark")
    }

    @Test
    @Config(sdk = [34]) // The insets controller's appearance flags, as on the app's API 29+.
    fun `the app's root theme re-keys the bars and repaints the window when the system switches in place`() {
        val controller = launchLikeMainActivity()
        val activity = controller.get()
        val bars = SystemBarIconsState(appIsDark = true)
        activity.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides bars) {
                // What App composes with no theme stored.
                AppTheme(darkTheme = resolveAppIsDark(null, isOsInDarkTheme()), deviceColors = true) {}
            }
        }
        settle()
        assertFalse(bars.appIsDark, "the state kept the launch default over the light system")
        assertBarIcons(activity, light = false)
        assertEquals(FlipcashLightColors.backgroundMain.toArgb(), windowColor(activity))

        controller.switchSystemToDark()

        assertSame(activity, controller.get(), "the activity was recreated")
        assertTrue(bars.appIsDark, "the state did not follow the system into dark")
        assertBarIcons(activity, light = true)
        assertEquals(FlipcashDarkColors.backgroundMain.toArgb(), windowColor(activity), "the window kept the launch appearance")
    }

    @Test
    @Config(sdk = [34])
    fun `the app draws the stored theme against the system, and follows it under System`() {
        val controller = launchLikeMainActivity()
        val store = FakeAppearanceStore(AppearanceSettings(AppearanceOverride.Light, deviceColors = false))
        var dark: Boolean? = null
        var roles: AccentRoles? = null
        controller.get().setContent {
            CompositionLocalProvider(
                LocalAppearanceStore provides store,
                LocalSystemBarIcons provides remember { SystemBarIconsState(appIsDark = false) },
            ) {
                StoredAppTheme {
                    dark = CodeTheme.colors.isDark
                    roles = LocalAccentRoles.current
                }
            }
        }
        settle()
        assertEquals(AccentRoles.Blue, roles, "device colours stored off still drew the wallpaper's")

        controller.switchSystemToDark()
        assertEquals(false, dark, "a stored Light followed the dark system")

        store.settings.value = AppearanceSettings(AppearanceOverride.System)
        settle()
        assertEquals(true, dark, "System did not follow the dark system")

        store.settings.value = AppearanceSettings(AppearanceOverride.Dark)
        settle()
        assertEquals(true, dark)
        assertNotEquals(AccentRoles.Blue, roles, "device colours stored on drew the fixed blue set")
    }

    @Test
    @Config(sdk = [32, 36]) // APIs with an app night mode.
    fun `under the app's Dark a System preview draws the light system at once`() {
        val controller = launchLikeMainActivity()
        val activity = controller.get()
        // A stored Dark is the app's night mode: the activity is dark, the system is not.
        controller.setActivityNight(dark = true)
        val store = FakeAppearanceStore(AppearanceSettings(AppearanceOverride.Dark))
        var composition: Any? = null
        var dark: Boolean? = null
        activity.setContent {
            CompositionLocalProvider(
                LocalAppearanceStore provides store,
                LocalSystemBarIcons provides remember { SystemBarIconsState(appIsDark = true) },
            ) {
                StoredAppTheme {
                    composition = remember { Any() }
                    dark = CodeTheme.colors.isDark
                }
            }
        }
        settle()
        val before = assertNotNull(composition)

        store.preview(AppearanceSettings(AppearanceOverride.System))
        settle()
        assertEquals(false, dark, "System drew the app's Dark, not the light system")
        assertFalse(activity.osIsDark)

        store.preview(AppearanceSettings(AppearanceOverride.Dark))
        settle()
        assertEquals(true, dark)

        store.preview(AppearanceSettings(AppearanceOverride.System))
        settle()
        assertEquals(false, dark)

        // The override cleared: the activity follows the system again.
        controller.switchSystemTo(dark = false)
        assertEquals(false, dark)
        controller.switchSystemTo(dark = true)
        assertEquals(true, dark, "System did not follow a later switch of the system's")

        assertSame(activity, controller.get(), "the activity was recreated")
        assertSame(before, composition, "the composition was rebuilt rather than recomposed")
    }

    @Test
    @Config(sdk = [32, 36])
    fun `a change the window context reports is read again, and the listener goes with the reader`() {
        // Robolectric updates a window context's resources but never calls its listeners, so the
        // test keeps them and calls them itself.
        val controller = launchLikeMainActivity()
        val activity = controller.get()
        val listeners = mutableListOf<ComponentCallbacks>()
        val context = object : ContextWrapper(activity) {
            override fun getApplicationContext(): Context = ListenerRecorder(activity.applicationContext, listeners)
        }
        var reading by mutableStateOf(true)
        var dark: Boolean? = null
        activity.setContent {
            CompositionLocalProvider(LocalContext provides context) {
                if (reading) dark = isOsInDarkTheme()
            }
        }
        settle()
        assertEquals(false, dark)

        // The system alone: the activity's configuration stays as the app's night mode holds it.
        for (night in listOf(true, false)) {
            RuntimeEnvironment.setQualifiers(if (night) "+night" else "+notnight")
            listeners.single().onConfigurationChanged(Configuration())
            settle()
            assertEquals(night, dark)
        }

        reading = false
        settle()
        assertTrue(listeners.isEmpty(), "the listener outlived its reader")
    }

    @Test
    @Config(sdk = [32, 36]) // The edge-to-edge implementations for API 30-34 and 35 up.
    fun `a uiMode change keeps the bars as last applied, not as at launch`() {
        for (launchLight in listOf(false, true)) {
            val controller = launchLikeMainActivity()
            val activity = controller.get()
            // MainActivity.onCreate, then a stored theme naming the other appearance.
            activity.applySystemBarsAppearance(lightStatusBarIcons = launchLight)
            activity.applySystemBarsAppearance(lightStatusBarIcons = !launchLight)
            settle()

            controller.switchSystemToDark()
            assertBarIcons(activity, light = !launchLight)
            controller.switchSystemTo(dark = false)
            assertBarIcons(activity, light = !launchLight)
            assertFalse(activity.window.isNavigationBarContrastEnforced, "the navigation bar scrim came back")
        }
    }

    @Test
    @Config(sdk = [32, 36])
    fun `a uiMode change keeps a dark surface's bar icons over a stored Light`() {
        val controller = launchLikeMainActivity()
        val activity = controller.get()
        activity.applySystemBarsAppearance(lightStatusBarIcons = false)
        activity.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides remember { SystemBarIconsState(appIsDark = false) }) {
                AppTheme(darkTheme = false, deviceColors = true) { StayDarkSystemBars() }
            }
        }
        settle()
        assertBarIcons(activity, light = true)

        controller.switchSystemToDark()

        assertBarIcons(activity, light = true)
    }

    @Test
    fun `a stored theme follows the system unless it names an appearance`() {
        for (systemDark in listOf(false, true)) {
            assertEquals(systemDark, resolveAppIsDark(null, systemDark))
            assertEquals(systemDark, resolveAppIsDark(AppearanceOverride.System, systemDark))
            assertFalse(resolveAppIsDark(AppearanceOverride.Light, systemDark))
            assertTrue(resolveAppIsDark(AppearanceOverride.Dark, systemDark))
        }
    }

    @Test
    fun `the launch window takes backgroundMain and textMain in each appearance`() {
        assertEquals(FlipcashLightColors.backgroundMain.toArgb(), color("values", "splash_background"))
        assertEquals(FlipcashLightColors.textMain.toArgb(), color("values", "splash_mark"))
        assertEquals(FlipcashDarkColors.backgroundMain.toArgb(), color("values-night", "splash_background"))
        assertEquals(FlipcashDarkColors.textMain.toArgb(), color("values-night", "splash_mark"))
    }

    @Test
    fun `the splash draws the mark in the appearance's ink on the appearance's ground`() {
        val v31 = themeItems("values-v31")
        assertEquals("@color/splash_background", v31["android:windowSplashScreenBackground"])
        assertEquals("@color/splash_background", v31["android:windowBackground"])
        assertEquals("@drawable/ic_splash_mark", v31["android:windowSplashScreenAnimatedIcon"])
        assertEquals("@drawable/splash", themeItems("values")["android:windowBackground"])

        val splash = File("src/main/res/drawable/splash.xml").readText()
        assertTrue("@color/splash_background" in splash && "@drawable/ic_splash_mark" in splash)
        val fills = Regex("""android:fillColor="([^"]+)"""")
            .findAll(File("src/main/res/drawable/ic_splash_mark.xml").readText()).map { it.groupValues[1] }.toList()
        assertTrue(fills.isNotEmpty() && fills.all { it == "@color/splash_mark" }, "the mark has a fixed fill: $fills")
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    private class ListenerRecorder(
        base: Context,
        private val listeners: MutableList<ComponentCallbacks>,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun createDisplayContext(display: Display): Context =
            ListenerRecorder(super.createDisplayContext(display), listeners)

        override fun createWindowContext(type: Int, options: Bundle?): Context =
            ListenerRecorder(super.createWindowContext(type, options), listeners)

        override fun registerComponentCallbacks(callback: ComponentCallbacks) {
            listeners += callback
        }

        override fun unregisterComponentCallbacks(callback: ComponentCallbacks) {
            listeners -= callback
        }
    }

    /** A started activity that handles exactly the configuration changes MainActivity declares. */
    private fun launchLikeMainActivity(): ActivityController<ComponentActivity> {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).addOrUpdateActivity(
            ActivityInfo().apply {
                name = ComponentActivity::class.java.name
                packageName = app.packageName
                configChanges = mainActivityConfigChanges().sumOf { CONFIG_CHANGES.getValue(it) }
            },
        )
        return Robolectric.buildActivity(ComponentActivity::class.java).setup()
    }

    private fun ActivityController<ComponentActivity>.switchSystemToDark() = switchSystemTo(dark = true)

    private fun ActivityController<ComponentActivity>.switchSystemTo(dark: Boolean) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        setActivityNight(dark)
    }

    /** Changes the activity's configuration alone, as the app's night mode does. */
    private fun ActivityController<ComponentActivity>.setActivityNight(dark: Boolean) {
        val night = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        val configuration = Configuration(get().resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or night
        }
        configurationChange(configuration)
        settle()
    }

    private fun assertBarIcons(activity: ComponentActivity, light: Boolean) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        // `isAppearanceLight*Bars` is set for dark icons, over a light backdrop.
        assertEquals(!light, bars.isAppearanceLightStatusBars, "status bar icons")
        assertEquals(!light, bars.isAppearanceLightNavigationBars, "navigation bar icons")
    }

    private fun windowColor(activity: ComponentActivity): Int =
        assertIs<ColorDrawable>(activity.window.decorView.background, "the window kept the launch drawable").color

    private fun mainActivityConfigChanges(): List<String> {
        val activities = parse("src/main/AndroidManifest.xml").getElementsByTagName("activity")
        val main = (0 until activities.length).map { activities.item(it) as Element }
            .single { it.getAttribute("android:name") == "com.flipcash.app.MainActivity" }
        return main.getAttribute("android:configChanges").split('|').filter { it.isNotBlank() }
    }

    private fun color(folder: String, name: String): Int {
        val colors = parse("src/main/res/$folder/colors.xml").getElementsByTagName("color")
        val value = (0 until colors.length).map { colors.item(it) as Element }
            .single { it.getAttribute("name") == name }.textContent.trim()
        return java.lang.Long.parseLong(value.removePrefix("#"), 16).toInt()
    }

    private fun themeItems(folder: String): Map<String, String> {
        val items = parse("src/main/res/$folder/themes.xml").getElementsByTagName("item")
        return (0 until items.length).map { items.item(it) as Element }
            .associate { it.getAttribute("name") to it.textContent.trim() }
    }

    private fun parse(path: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(path))

    private companion object {
        val CONFIG_CHANGES = mapOf(
            "uiMode" to ActivityInfo.CONFIG_UI_MODE,
            "orientation" to ActivityInfo.CONFIG_ORIENTATION,
            "screenSize" to ActivityInfo.CONFIG_SCREEN_SIZE,
            "keyboardHidden" to ActivityInfo.CONFIG_KEYBOARD_HIDDEN,
            "density" to ActivityInfo.CONFIG_DENSITY,
        )
    }
}
