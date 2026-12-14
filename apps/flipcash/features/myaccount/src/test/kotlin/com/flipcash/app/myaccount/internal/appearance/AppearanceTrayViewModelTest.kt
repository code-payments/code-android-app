package com.flipcash.app.myaccount.internal.appearance

import com.flipcash.app.appsettings.AppearanceOverride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When the tray takes a pick: not between a Save tap and either its failure or the tray coming down. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppearanceTrayViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()
    private val store = RecordingAppearanceStore()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private var closes = 0

    /** A presented tray, which closes on [AppearanceTrayViewModel.saved]. */
    private fun TestScope.present(viewModel: AppearanceTrayViewModel) =
        backgroundScope.launch(dispatcher) { viewModel.saved.collect { closes++ } }

    @Test
    fun `a successful Save holds picks and a second Save until the tray comes down`() = runTest(dispatcher) {
        val viewModel = AppearanceTrayViewModel(store)
        val tray = present(viewModel)
        viewModel.selectTheme(AppearanceOverride.Dark)

        viewModel.save()

        assertEquals(1, closes)
        assertFalse(viewModel.controlsEnabled.value)
        viewModel.selectTheme(AppearanceOverride.Light)
        viewModel.setDeviceColors(false)
        viewModel.save()
        assertEquals(1, store.previews.size)
        assertEquals(1, store.saves)

        tray.cancel()
        assertTrue(viewModel.controlsEnabled.value, "the next tray opens with its controls off")
        viewModel.selectTheme(AppearanceOverride.Light)
        assertEquals(2, store.previews.size)
    }

    @Test
    fun `a second Save during a write starts nothing and leaves the controls off`() = runTest(dispatcher) {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        val viewModel = AppearanceTrayViewModel(store)
        present(viewModel)
        viewModel.selectTheme(AppearanceOverride.Dark)

        viewModel.save()
        viewModel.save()

        assertEquals(1, store.saves)
        assertFalse(viewModel.controlsEnabled.value)
        write.complete(true)
        assertEquals(1, closes)
    }

    @Test
    fun `a tray reopened during a write waits for it, then closes as before`() = runTest(dispatcher) {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        val viewModel = AppearanceTrayViewModel(store)
        val first = present(viewModel)
        viewModel.selectTheme(AppearanceOverride.Dark)
        viewModel.save()

        first.cancel()
        viewModel.discard()
        val second = present(viewModel)

        assertFalse(viewModel.controlsEnabled.value)
        viewModel.selectTheme(AppearanceOverride.Light)
        assertEquals(1, store.previews.size)

        write.complete(true)
        assertEquals(1, closes)
        second.cancel()
        assertTrue(viewModel.controlsEnabled.value)
    }

    @Test
    fun `a tray from a new Settings entry takes no pick during a Save, and recovers when it lands`() =
        assertNewEntryWaitsForTheWrite(writeSucceeds = true)

    @Test
    fun `a tray from a new Settings entry takes no pick during a Save, and recovers when it fails`() =
        assertNewEntryWaitsForTheWrite(writeSucceeds = false)

    private fun assertNewEntryWaitsForTheWrite(writeSucceeds: Boolean) = runTest(dispatcher) {
        val write = CompletableDeferred<Boolean>().also { store.write = it }
        val first = AppearanceTrayViewModel(store)
        val tray = present(first)
        first.selectTheme(AppearanceOverride.Dark)
        first.save()
        tray.cancel()
        first.discard()

        // Settings was popped, so the next entry builds its own view model over the same store.
        val next = AppearanceTrayViewModel(store)
        present(next)

        assertFalse(next.controlsEnabled.value, "controls on while the store ignores picks")
        next.selectTheme(AppearanceOverride.Light)
        next.setDeviceColors(false)
        next.save()
        assertEquals(1, store.previews.size)
        assertEquals(1, store.saves)

        write.complete(writeSucceeds)

        assertTrue(next.controlsEnabled.value, "controls stayed off after the write")
        next.selectTheme(AppearanceOverride.Light)
        assertEquals(2, store.previews.size)
    }

    @Test
    fun `a Save that finishes with no tray collecting leaves the controls on`() = runTest(dispatcher) {
        val viewModel = AppearanceTrayViewModel(store)
        viewModel.selectTheme(AppearanceOverride.Dark)

        viewModel.save()

        assertTrue(viewModel.controlsEnabled.value)
    }
}
