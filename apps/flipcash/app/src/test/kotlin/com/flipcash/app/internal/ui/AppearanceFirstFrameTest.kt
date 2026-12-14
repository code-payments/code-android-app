package com.flipcash.app.internal.ui

import android.content.res.Configuration
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import com.getcode.theme.SystemBarIconsState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A store whose first read completes when the test completes [onDisk]. */
internal class FakeAppearanceStore(initial: AppearanceSettings? = null) : AppearanceStore {
    override val settings = MutableStateFlow(initial)
    val onDisk = CompletableDeferred<AppearanceSettings>()

    /** Set to hold [load] even once a value is published, as the real store does during a save. */
    var writeHoldingLoad: CompletableDeferred<Unit>? = null

    override suspend fun load(): AppearanceSettings {
        writeHoldingLoad?.await()
        return settings.value ?: onDisk.await().also { settings.value = it }
    }

    override val canSave = MutableStateFlow(false)
    override val saving = MutableStateFlow(false)

    override fun preview(draft: AppearanceSettings) {
        settings.value = draft
    }

    override fun discard() = Unit

    override suspend fun save(): Boolean = false
}

/**
 * MainActivity starts through [showInStoredAppearance]: no frame and no content before the stored
 * appearance is read, and the bars are already in it when the content is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34], qualifiers = "night")
class AppearanceFirstFrameTest {

    @Test
    fun `under System the first frame takes the system's dark, not the activity's cleared override`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        // A stored Light that the system has not dropped yet: the activity is light, the system dark.
        val light = Configuration(activity.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_NO
        }
        controller.configurationChange(light)
        val store = FakeAppearanceStore(AppearanceSettings(AppearanceOverride.System))
        val bars = SystemBarIconsState(appIsDark = false)

        controller.get().showInStoredAppearance(store, bars) {}
        controller.visible()
        settle()

        assertTrue(bars.appIsDark, "System drew the activity's light over a dark system")
    }

    @Test
    fun `the first frame waits for the stored appearance, over a system in the other one`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val store = FakeAppearanceStore()
        val bars = SystemBarIconsState(appIsDark = true)
        var darkWhenShown: Boolean? = null

        // As in MainActivity.onCreate, before the window is attached.
        activity.showInStoredAppearance(store, bars) { darkWhenShown = bars.appIsDark }
        controller.show()

        assertEquals(null, darkWhenShown, "content was set before the store loaded")
        assertFalse(activity.drawAllowed(), "a frame could be drawn before the store loaded")

        store.onDisk.complete(AppearanceSettings(AppearanceOverride.Light))
        settle()

        assertEquals(false, darkWhenShown, "content was set before the stored appearance applied")
        assertFalse(bars.appIsDark)
        val insets = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        // Set for dark icons, over a light backdrop.
        assertTrue(insets.isAppearanceLightStatusBars, "status bar icons")
        assertTrue(insets.isAppearanceLightNavigationBars, "navigation bar icons")
        assertTrue(activity.drawAllowed(), "the draw was never released")
    }

    @Test
    fun `a loaded store shows the content during onCreate`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        var shown = false

        controller.get().showInStoredAppearance(
            FakeAppearanceStore(AppearanceSettings()),
            SystemBarIconsState(appIsDark = false),
        ) { shown = true }

        assertTrue(shown)
        controller.show()
        assertTrue(controller.get().drawAllowed())
    }

    @Test
    fun `a recreated activity draws a published draft without waiting for the save that holds load`() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).create()
        val activity = controller.get()
        val store = FakeAppearanceStore(AppearanceSettings()).apply {
            preview(AppearanceSettings(AppearanceOverride.Light))
            writeHoldingLoad = CompletableDeferred()
        }
        val bars = SystemBarIconsState(appIsDark = true)
        var shown = false

        activity.showInStoredAppearance(store, bars) { shown = true }
        controller.show()

        assertTrue(shown || !activity.drawAllowed(), "an empty frame could be drawn")
        assertTrue(shown, "content waited for the save")
        assertFalse(bars.appIsDark, "the bars are not in the draft's appearance")
    }

    private fun ActivityController<ComponentActivity>.show() {
        start().resume().visible()
        settle()
    }

    private fun ComponentActivity.drawAllowed(): Boolean =
        !findViewById<View>(android.R.id.content).viewTreeObserver.dispatchOnPreDraw()

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
}
