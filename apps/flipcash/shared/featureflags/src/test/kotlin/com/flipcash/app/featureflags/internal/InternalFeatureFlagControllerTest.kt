package com.flipcash.app.featureflags.internal

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.isShownInLabs
import com.flipcash.libs.coroutines.TestDispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Logout runs [InternalFeatureFlagController.reset]: it clears the flags and keeps the beta
 * override, which is device-wide.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InternalFeatureFlagControllerTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun controller(isDebugBuild: Boolean = true) = InternalFeatureFlagController(
        context = context,
        dispatchers = TestDispatcherProvider(dispatcher),
        isDebugBuild = isDebugBuild,
    )

    private val debugOnlyFlags = listOf(
        FeatureFlag.ForceAccessKeySaveFailure,
        FeatureFlag.TreatAccessKeyBackupAsFunded,
        FeatureFlag.NotificationsCardTestCadence,
    )

    // A flag that is meant to be cleared on logout.
    private val clearedOnLogout = FeatureFlag.entries.first {
        !it.persistLogOut && !it.launched && !it.isOptionFlag
    }

    @Test
    fun `logout keeps the beta override and clears flags`() = runTest(dispatcher) {
        val controller = controller()
        controller.enableBetaFeatures()
        controller.set(clearedOnLogout, true)
        testScheduler.advanceUntilIdle()

        controller.reset()
        testScheduler.advanceUntilIdle()

        assertTrue(controller.getOverride())
        assertEquals(clearedOnLogout.default, controller.get(clearedOnLogout))
    }

    @Test
    fun `clearing flags restored from a backup clears the override`() = runTest(dispatcher) {
        val controller = controller()
        controller.enableBetaFeatures()
        testScheduler.advanceUntilIdle()

        controller.clearRestoredFlags()
        testScheduler.advanceUntilIdle()

        assertFalse(controller.getOverride())
    }

    // `group_money_ui_enabled` was a flag until it was removed. A device that stored it, on or off,
    // still has the key in its beta-flags file.
    @Test
    fun `a stored value for a removed flag key is ignored and cleared with the rest`() = runTest(dispatcher) {
        val staleKey = booleanPreferencesKey("group_money_ui_enabled")
        val seedScope = CoroutineScope(SupervisorJob() + dispatcher)
        val seed = PreferenceDataStoreFactory.create(
            scope = seedScope,
            produceFile = { context.preferencesDataStoreFile("beta-flags") },
        )
        seed.updateData { it.toMutablePreferences().apply { this[staleKey] = false } }
        seedScope.cancel()
        // The marker keeps the controller from clearing the file as a restored backup.
        File(context.noBackupFilesDir, "beta-flags-initialized").createNewFile()

        val controller = controller()
        controller.enableBetaFeatures()
        controller.set(clearedOnLogout, true)
        testScheduler.advanceUntilIdle()

        assertTrue(controller.getOverride())
        assertTrue(controller.get(clearedOnLogout))

        controller.reset()
        controller.clearRestoredFlags()
        testScheduler.advanceUntilIdle()

        assertFalse(controller.getOverride())
    }

    // The Group Money flag was removed, so Labs has no entry to toggle it.
    @Test
    fun `labs lists no flag for the removed group money key`() {
        val listed = FeatureFlag.entries.filter {
            it.isShownInLabs(showAllFlags = true, isStaff = true, onboarding = true)
        }
        assertTrue(listed.none { it.key == "group_money_ui_enabled" })
    }

    @Test
    fun `the device test flags are marked debug only`() {
        assertTrue(debugOnlyFlags.all { it.debugOnly })
        assertTrue(FeatureFlag.entries.filter { it.debugOnly }.toSet() == debugOnlyFlags.toSet())
    }

    @Test
    fun `a release build lists no debug only flag in Labs`() = runTest(dispatcher) {
        val controller = controller(isDebugBuild = false)
        controller.enableBetaFeatures()
        testScheduler.advanceUntilIdle()

        val listed = controller.observe().value.map { it.flag }
        assertTrue(listed.none { it.debugOnly })
    }

    @Test
    fun `a debug build lists the debug only flags in Labs`() = runTest(dispatcher) {
        val controller = controller(isDebugBuild = true)
        testScheduler.advanceUntilIdle()

        val listed = controller.observe().value.map { it.flag }
        assertTrue(listed.containsAll(debugOnlyFlags))
    }

    @Test
    fun `a release build reads a debug only flag as off even when one is stored on`() = runTest(dispatcher) {
        // Stored by a debug build, or by the beta override toggled before this gate existed.
        val seedScope = CoroutineScope(SupervisorJob() + dispatcher)
        val seed = PreferenceDataStoreFactory.create(
            scope = seedScope,
            produceFile = { context.preferencesDataStoreFile("beta-flags") },
        )
        seed.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                debugOnlyFlags.forEach { this[booleanPreferencesKey(it.key)] = true }
            }
        }
        seedScope.cancel()
        // The marker keeps the controller from clearing the file as a restored backup.
        File(context.noBackupFilesDir, "beta-flags-initialized").createNewFile()

        val release = controller(isDebugBuild = false)
        testScheduler.advanceUntilIdle()
        debugOnlyFlags.forEach { flag ->
            assertFalse(release.get(flag), "${flag.key} get")
            assertFalse(release.observe(flag).value, "${flag.key} observe")
        }
    }

    @Test
    fun `a debug build reads a debug only flag as stored`() = runTest(dispatcher) {
        val controller = controller(isDebugBuild = true)
        debugOnlyFlags.forEach { controller.set(it, true) }
        testScheduler.advanceUntilIdle()

        debugOnlyFlags.forEach { flag ->
            assertTrue(controller.get(flag), "${flag.key} get")
            assertTrue(controller.observe(flag).value, "${flag.key} observe")
        }
    }

    // The retired Labs Appearance option stays on disk until the appearance migration takes it.
    private val legacyAppearanceKey = stringPreferencesKey("appearance_override_option")

    private suspend fun seedBetaFlags(key: Preferences.Key<String>, value: String) {
        val job = Job()
        PreferenceDataStoreFactory.create(
            scope = CoroutineScope(dispatcher + job),
            produceFile = { context.preferencesDataStoreFile("beta-flags") },
        ).edit { it[key] = value }
        job.cancelAndJoin()
    }

    @Test
    fun `launch, turning Beta off and logout leave an unmigrated appearance override in place`() =
        runTest(dispatcher) {
            seedBetaFlags(legacyAppearanceKey, "Dark")
            File(context.noBackupFilesDir, "beta-flags-initialized").createNewFile()

            val controller = controller()
            controller.disableBetaFeatures()
            controller.reset()
            testScheduler.advanceUntilIdle()

            assertEquals("Dark", controller.readLegacyAppearanceOverride())
            controller.removeLegacyAppearanceOverride()
            assertNull(controller.readLegacyAppearanceOverride())
        }

    @Test
    fun `an override restored from a backup is never read`() {
        // A queued dispatcher, so the clear has not run when the read is asked for.
        val queued = StandardTestDispatcher()
        runTest(queued) {
            seedBetaFlags(legacyAppearanceKey, "Dark")

            val controller = InternalFeatureFlagController(context, TestDispatcherProvider(queued), true)

            assertNull(controller.readLegacyAppearanceOverride())
        }
    }
}
