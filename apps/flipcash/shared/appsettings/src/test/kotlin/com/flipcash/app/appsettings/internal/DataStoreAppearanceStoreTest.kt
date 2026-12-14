package com.flipcash.app.appsettings.internal

import android.app.UiModeManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.app.appsettings.AppearanceStore
import com.flipcash.app.appsettings.inject.AppSettingModule
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.featureflags.NoOpFeatureFlagController
import com.flipcash.app.featureflags.inject.FeatureFlagModule
import com.flipcash.libs.coroutines.TestDispatcherProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DataStoreAppearanceStoreTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val file: File get() = File(context.noBackupFilesDir, DataStoreAppearanceStore.FILE_NAME)
    private val betaFlagsFile: File get() = context.preferencesDataStoreFile("beta-flags")
    private val restoredFlagsMarker: File get() = File(context.noBackupFilesDir, "beta-flags-initialized")
    private val jobs = mutableListOf<Job>()

    @After
    fun tearDown() = jobs.forEach { it.cancel() }

    /** One launch's store over the appearance file; [close] ends it so another can open. */
    private class Launch(val store: AppearanceStore, private val job: Job) {
        suspend fun close() = job.cancelAndJoin()
    }

    private fun launchStore(
        flags: FeatureFlagController = NoOpFeatureFlagController,
        syncNightMode: (AppearanceOverride) -> Unit = {},
    ): Launch {
        val job = Job().also { jobs += it }
        val store = DataStoreAppearanceStore(flags, CoroutineScope(dispatcher + job), syncNightMode, { file })
        return Launch(store, job)
    }

    private fun controller(
        on: TestDispatcher = dispatcher,
        context: Context = this.context,
    ): FeatureFlagController =
        FeatureFlagModule.provideFeatureFlagController(context, TestDispatcherProvider(on))

    /**
     * The same install as a new process sees it. A process can open a DataStore file only once, so
     * the next controller gets a copy of the beta flags under another files directory.
     */
    private fun relaunchedContext(): Context {
        val filesDir = File(context.cacheDir, "relaunch")
        betaFlagsFile.copyTo(File(filesDir, "datastore/${betaFlagsFile.name}"))
        return object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = filesDir
        }
    }

    private suspend fun preferences(at: File): Preferences {
        val job = Job()
        return PreferenceDataStoreFactory.create(scope = CoroutineScope(dispatcher + job)) { at }
            .data.first()
            .also { job.cancelAndJoin() }
    }

    private suspend fun seed(at: File, change: (MutablePreferences) -> Unit) {
        val job = Job()
        PreferenceDataStoreFactory.create(scope = CoroutineScope(dispatcher + job)) { at }.edit(change)
        job.cancelAndJoin()
    }

    private fun writeCorruptFile() = file.writeBytes(byteArrayOf(0x7f, 0x13, 0x00, 0x42, 0x7f))

    /** A device that has already launched once, with [legacy] stored by the Labs option. */
    private suspend fun seedLabsOption(legacy: String, initialized: Boolean = true) {
        seed(betaFlagsFile) { it[LEGACY] = legacy }
        if (initialized) restoredFlagsMarker.createNewFile()
    }

    // region stored values

    @Test
    fun `with nothing stored the theme is System and device colors are on`() = runTest(dispatcher) {
        val launch = launchStore()

        assertNull(launch.store.settings.value)
        assertEquals(AppearanceSettings(AppearanceOverride.System, deviceColors = true), launch.store.load())
        launch.close()

        val stored = preferences(file)
        assertNull(stored[THEME])
        assertNull(stored[DEVICE_COLORS], "the default was written")
    }

    @Test
    fun `an unknown stored theme reads as System and is not rewritten`() = runTest(dispatcher) {
        seed(file) { it[THEME] = "Sepia" }
        val launch = launchStore()

        assertEquals(AppearanceOverride.System, launch.store.load().theme)
        launch.store.setTheme(AppearanceOverride.System)
        launch.close()

        assertEquals("Sepia", preferences(file)[THEME])
    }

    @Test
    fun `a chosen theme is published and written by the time the set returns`() = runTest(dispatcher) {
        val first = launchStore()
        first.store.setTheme(AppearanceOverride.Light)
        assertEquals(AppearanceOverride.Light, first.store.settings.value?.theme)
        first.close()
        assertEquals("Light", preferences(file)[THEME])

        val second = launchStore()
        second.store.setTheme(AppearanceOverride.System)
        assertEquals(AppearanceOverride.System, second.store.settings.value?.theme)
        second.close()
        assertNull(preferences(file)[THEME])
    }

    @Test
    fun `turning device colors off survives a relaunch`() = runTest(dispatcher) {
        val first = launchStore()
        first.store.setDeviceColors(false)
        assertEquals(false, first.store.settings.value?.deviceColors)
        first.close()

        val second = launchStore()
        assertEquals(false, second.store.load().deviceColors)
        second.store.setDeviceColors(true)
        assertEquals(true, second.store.settings.value?.deviceColors)
        second.close()
        assertNull(preferences(file)[DEVICE_COLORS], "the default was written")

        val third = launchStore()
        assertEquals(true, third.store.load().deviceColors)
        third.close()
    }

    @Test
    fun `setting device colors to what already shows writes nothing`() = runTest(dispatcher) {
        val launch = launchStore()
        launch.store.setDeviceColors(true)
        launch.close()

        assertNull(preferences(file)[DEVICE_COLORS])
    }

    @Test
    fun `the module keeps the file out of cloud backup`() = runTest(dispatcher) {
        AppSettingModule
            .providesAppearanceStore(context, TestDispatcherProvider(dispatcher), NoOpFeatureFlagController)
            .setTheme(AppearanceOverride.Dark)

        assertTrue(File(context.noBackupFilesDir, "appearance.preferences_pb").exists())
    }

    // endregion

    // region first load

    @Test
    fun `nothing is published before the stored value has been read`() = runTest(dispatcher) {
        seed(file) { it[THEME] = "Dark" }
        val gate = CompletableDeferred<String?>()
        val launch = launchStore(object : FeatureFlagController by NoOpFeatureFlagController {
            override suspend fun readLegacyAppearanceOverride(): String? = gate.await()
        })

        val loading = async { launch.store.load() }
        testScheduler.runCurrent()
        assertNull(launch.store.settings.value)

        gate.complete(null)

        assertEquals(AppearanceOverride.Dark, loading.await().theme)
        assertEquals(AppearanceOverride.Dark, launch.store.settings.value?.theme)
        launch.close()
    }

    @Test
    fun `a file that cannot be read publishes the defaults`() = runTest(dispatcher) {
        file.mkdirs()
        val launch = launchStore()

        assertEquals(AppearanceSettings(), launch.store.load())
        assertEquals(AppearanceSettings(), launch.store.settings.value)
        launch.close()
    }

    @Test
    fun `a corrupt file publishes the defaults`() = runTest(dispatcher) {
        writeCorruptFile()
        val launch = launchStore()

        assertEquals(AppearanceSettings(), launch.store.load())
        launch.close()
    }

    @Test
    fun `a failed migration still publishes the stored theme and runs again next launch`() = runTest(dispatcher) {
        seed(file) { it[DEVICE_COLORS] = false }
        val failing = launchStore(object : FeatureFlagController by NoOpFeatureFlagController {
            override suspend fun readLegacyAppearanceOverride(): String? = throw IOException("disk")
        })

        assertEquals(AppearanceSettings(deviceColors = false), failing.store.load())
        failing.close()

        val working = launchStore(object : FeatureFlagController by NoOpFeatureFlagController {
            override suspend fun readLegacyAppearanceOverride(): String = "Dark"
        })
        assertEquals(AppearanceOverride.Dark, working.store.load().theme)
        working.close()
    }

    @Test
    fun `a theme chosen back to System after a failed migration outlasts the old override`() = runTest(dispatcher) {
        seedLabsOption("Dark")
        val flags = controller()
        val failing = launchStore(object : FeatureFlagController by flags {
            override suspend fun readLegacyAppearanceOverride(): String? = throw IOException("disk")
        })

        failing.store.setTheme(AppearanceOverride.Light)
        failing.store.setTheme(AppearanceOverride.System)
        failing.close()
        assertEquals("Dark", flags.readLegacyAppearanceOverride())

        val relaunched = launchStore(flags)
        assertEquals(AppearanceOverride.System, relaunched.store.load().theme)
        assertNull(flags.readLegacyAppearanceOverride())
        relaunched.close()

        assertNull(preferences(file)[THEME])
    }

    @Test
    fun `a failed migration still runs again after a no-op selection and a device colors change`() = runTest(dispatcher) {
        seed(file) { it[DEVICE_COLORS] = false }
        seedLabsOption("Dark")
        val flags = controller()
        val failing = launchStore(object : FeatureFlagController by flags {
            override suspend fun readLegacyAppearanceOverride(): String? = throw IOException("disk")
        })

        failing.store.setTheme(AppearanceOverride.System)
        failing.store.setDeviceColors(true)
        failing.close()

        val relaunched = launchStore(flags)
        assertEquals(AppearanceOverride.Dark, relaunched.store.load().theme)
        relaunched.close()
    }

    // endregion

    // region app night mode, which the launch splash is drawn in

    @Test
    fun `the first load records the stored theme, once`() = runTest(dispatcher) {
        seed(file) { it[THEME] = "Dark" }
        val recorded = mutableListOf<AppearanceOverride>()
        val launch = launchStore(syncNightMode = { recorded += it })

        launch.store.load()
        launch.store.load()

        assertEquals(listOf(AppearanceOverride.Dark), recorded)
        launch.close()
    }

    @Test
    fun `an upgrade records the theme migrated from the Labs option`() = runTest(dispatcher) {
        seedLabsOption("Dark")
        val recorded = mutableListOf<AppearanceOverride>()
        val launch = launchStore(controller()) { recorded += it }

        launch.store.load()

        assertEquals(listOf(AppearanceOverride.Dark), recorded)
        launch.close()
    }

    @Test
    fun `each theme change is recorded, and nothing else is`() = runTest(dispatcher) {
        val recorded = mutableListOf<AppearanceOverride>()
        val launch = launchStore(syncNightMode = { recorded += it })

        launch.store.load()
        launch.store.setTheme(AppearanceOverride.Light)
        launch.store.setTheme(AppearanceOverride.Light)
        launch.store.setDeviceColors(false)
        launch.store.setTheme(AppearanceOverride.Dark)
        launch.store.setDeviceColors(true)
        launch.store.setTheme(AppearanceOverride.System)

        assertEquals(
            listOf(
                AppearanceOverride.System,
                AppearanceOverride.Light,
                AppearanceOverride.Dark,
                AppearanceOverride.System,
            ),
            recorded,
        )
        launch.close()
    }

    @Test
    fun `a theme that could not be written is not recorded`() = runTest(dispatcher) {
        val recorded = mutableListOf<AppearanceOverride>()
        val launch = launchStore(syncNightMode = { recorded += it })
        launch.store.load()
        // DataStore writes through this file, so a directory in its place fails the write.
        File("${file.path}.tmp").mkdirs()

        launch.store.setTheme(AppearanceOverride.Dark)

        assertEquals(AppearanceOverride.System, launch.store.settings.value?.theme, "the write did not fail")
        assertEquals(listOf(AppearanceOverride.System), recorded)
        launch.close()
    }

    @Test
    fun `a file that cannot be read leaves the recorded night mode alone`() = runTest(dispatcher) {
        file.mkdirs()
        val recorded = mutableListOf<AppearanceOverride>()
        val launch = launchStore(syncNightMode = { recorded += it })

        launch.store.load()

        assertEquals(emptyList(), recorded)
        launch.close()
    }

    @Test
    fun `a corrupt file leaves the recorded night mode alone until the next launch`() = runTest(dispatcher) {
        writeCorruptFile()
        val recorded = mutableListOf<AppearanceOverride>()
        val corrupt = launchStore(syncNightMode = { recorded += it })

        assertEquals(AppearanceSettings(), corrupt.store.load())
        assertEquals(AppearanceSettings(), corrupt.store.settings.value)
        assertEquals(emptyList(), recorded)
        corrupt.close()

        val next = launchStore(syncNightMode = { recorded += it })
        next.store.load()

        assertEquals(listOf(AppearanceOverride.System), recorded)
        next.close()
    }

    @Test
    fun `a theme chosen after a corrupt launch is recorded`() = runTest(dispatcher) {
        writeCorruptFile()
        val recorded = mutableListOf<AppearanceOverride>()
        val launch = launchStore(syncNightMode = { recorded += it })

        launch.store.setTheme(AppearanceOverride.Dark)

        assertEquals(listOf(AppearanceOverride.Dark), recorded)
        launch.close()
        assertEquals("Dark", preferences(file)[THEME])
    }

    @Test
    fun `a Labs theme carried into a replaced corrupt file is recorded at the next launch`() = runTest(dispatcher) {
        writeCorruptFile()
        seedLabsOption("Dark")
        val flags = controller()
        val recorded = mutableListOf<AppearanceOverride>()
        val corrupt = launchStore(flags) { recorded += it }

        assertEquals(AppearanceOverride.Dark, corrupt.store.load().theme)
        assertEquals(emptyList(), recorded)
        corrupt.close()

        val next = launchStore(flags) { recorded += it }
        next.store.load()

        assertEquals(listOf(AppearanceOverride.Dark), recorded)
        next.close()
    }

    @Test
    fun `a night mode that cannot be recorded leaves the theme loaded and stored`() = runTest(dispatcher) {
        var attempts = 0
        val launch = launchStore(syncNightMode = {
            attempts++
            throw SecurityException("no uimode")
        })

        assertEquals(AppearanceSettings(), launch.store.load())
        launch.store.setTheme(AppearanceOverride.Dark)

        assertEquals(2, attempts)
        assertEquals(AppearanceOverride.Dark, launch.store.settings.value?.theme)
        launch.close()
        assertEquals("Dark", preferences(file)[THEME])
    }

    @Test
    fun `the module records the chosen theme as the app's night mode`() = runTest(dispatcher) {
        val uiMode = shadowOf(context.getSystemService(UiModeManager::class.java))
        val store = AppSettingModule
            .providesAppearanceStore(context, TestDispatcherProvider(dispatcher), NoOpFeatureFlagController)

        store.setTheme(AppearanceOverride.Light)
        assertEquals(UiModeManager.MODE_NIGHT_NO, uiMode.applicationNightMode)
        store.setTheme(AppearanceOverride.Dark)
        assertEquals(UiModeManager.MODE_NIGHT_YES, uiMode.applicationNightMode)
        store.setTheme(AppearanceOverride.System)
        assertEquals(UiModeManager.MODE_NIGHT_AUTO, uiMode.applicationNightMode)
    }

    @Test
    fun `below API 31 there is no night mode to record`() {
        val uiMode = shadowOf(context.getSystemService(UiModeManager::class.java))
        val release = Build.VERSION.SDK_INT
        // Robolectric can't start this module below its minSdk, so only the version is faked.
        ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", Build.VERSION_CODES.R)
        try {
            context.setApplicationNightMode(AppearanceOverride.Dark)
        } finally {
            ReflectionHelpers.setStaticField(Build.VERSION::class.java, "SDK_INT", release)
        }

        assertEquals(0, uiMode.applicationNightMode)
    }

    // endregion

    // region migration of the Labs option

    @Test
    fun `an old Dark override becomes the theme and the old key goes`() = runTest(dispatcher) {
        seedLabsOption("Dark")
        val flags = controller()
        val launch = launchStore(flags)

        assertEquals(AppearanceOverride.Dark, launch.store.load().theme)
        assertNull(flags.readLegacyAppearanceOverride())
        launch.close()

        val stored = preferences(file)
        assertEquals("Dark", stored[THEME])
        assertEquals(true, stored[MIGRATED])
    }

    @Test
    fun `an old System override stores no theme`() = runTest(dispatcher) {
        seedLabsOption("System")
        assertMigratesToNoTheme()
    }

    @Test
    fun `no old override stores no theme`() = runTest(dispatcher) {
        File(context.noBackupFilesDir, "beta-flags-initialized").createNewFile()
        assertMigratesToNoTheme()
    }

    @Test
    fun `an unknown old override stores no theme and the old key goes`() = runTest(dispatcher) {
        seedLabsOption("Sepia")
        assertMigratesToNoTheme()
    }

    private suspend fun assertMigratesToNoTheme() {
        val flags = controller()
        val launch = launchStore(flags)

        assertEquals(AppearanceOverride.System, launch.store.load().theme)
        assertNull(flags.readLegacyAppearanceOverride())
        launch.close()

        val stored = preferences(file)
        assertNull(stored[THEME])
        assertEquals(true, stored[MIGRATED])
    }

    @Test
    fun `migrating a second time changes nothing`() = runTest(dispatcher) {
        seedLabsOption("Light")
        val flags = controller()
        launchStore(flags).also { it.store.load() }.close()
        val afterFirst = preferences(file).asMap()

        launchStore(flags).also { it.store.load() }.close()

        assertEquals(afterFirst, preferences(file).asMap())
    }

    @Test
    fun `an old key that reappears never overwrites the chosen theme`() = runTest(dispatcher) {
        seed(file) {
            it[THEME] = "Light"
            it[MIGRATED] = true
        }
        seedLabsOption("Dark")
        val flags = controller()
        val launch = launchStore(flags)

        assertEquals(AppearanceOverride.Light, launch.store.load().theme)
        assertNull(flags.readLegacyAppearanceOverride())
        launch.close()
    }

    @Test
    fun `turning Beta off and logging out leave the migrated choices alone`() = runTest(dispatcher) {
        seedLabsOption("Dark")
        val flags = controller()
        val first = launchStore(flags)
        first.store.setDeviceColors(false)
        first.close()

        flags.disableBetaFeatures()
        flags.reset()
        testScheduler.advanceUntilIdle()

        val second = launchStore(flags)
        assertEquals(AppearanceSettings(AppearanceOverride.Dark, deviceColors = false), second.store.load())
        second.close()
    }

    @Test
    fun `a restored install clears the old override before the migration reads it`() {
        // A queued dispatcher, so the clear has not run when the migration first asks.
        val queued = StandardTestDispatcher()
        runTest(queued) {
            seedLabsOption("Dark", initialized = false)
            val flags = controller(queued)
            val launch = launchStore(flags)
            assertFalse(restoredFlagsMarker.exists(), "the marker was written before the clear ran")

            assertEquals(AppearanceOverride.System, launch.store.load().theme)
            launch.close()

            assertTrue(restoredFlagsMarker.exists())
            assertNull(preferences(file)[THEME])
        }
    }

    @Test
    fun `a clear that fails imports nothing, leaves no marker and runs again next launch`() = runTest(dispatcher) {
        seedLabsOption("Dark", initialized = false)
        // DataStore writes through this file, so a directory in its place fails every write.
        val blocker = File("${betaFlagsFile.path}.tmp").apply { mkdirs() }
        val broken = controller()
        val failing = launchStore(broken)

        assertEquals(AppearanceOverride.System, failing.store.load().theme)
        failing.close()

        assertFalse(restoredFlagsMarker.exists(), "the marker was written for a clear that failed")
        assertNull(preferences(file)[THEME])
        assertNull(preferences(file)[MIGRATED])

        // DataStore may already have removed it while cleaning up the failed write.
        blocker.deleteRecursively()
        // The failed clear stays this launch's answer, even once the file can be written again.
        assertFailsWith<IOException> { broken.removeLegacyAppearanceOverride() }
        val restarted = relaunchedContext()
        val restored = preferences(restarted.preferencesDataStoreFile("beta-flags"))
        assertEquals("Dark", restored[LEGACY], "the clear did not fail")
        val flags = controller(context = restarted)
        val relaunched = launchStore(flags)

        assertEquals(AppearanceOverride.System, relaunched.store.load().theme)
        assertNull(flags.readLegacyAppearanceOverride())
        relaunched.close()

        assertTrue(restoredFlagsMarker.exists())
        assertNull(preferences(file)[THEME])
        assertEquals(true, preferences(file)[MIGRATED])
    }

    // endregion

    private companion object {
        val THEME = stringPreferencesKey("theme")
        val DEVICE_COLORS = booleanPreferencesKey("device_colors")
        val MIGRATED = booleanPreferencesKey("theme_migrated")
        val LEGACY = stringPreferencesKey("appearance_override_option")
    }
}
