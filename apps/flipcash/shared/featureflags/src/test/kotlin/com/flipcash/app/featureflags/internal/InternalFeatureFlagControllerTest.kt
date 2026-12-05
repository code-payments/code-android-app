package com.flipcash.app.featureflags.internal

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.isShownInLabs
import com.flipcash.libs.coroutines.TestDispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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

    private fun controller() = InternalFeatureFlagController(
        context = context,
        dispatchers = TestDispatcherProvider(dispatcher),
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
}
