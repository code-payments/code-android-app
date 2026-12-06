package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyBackupPromptModel.ButtonState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Spec A4–A6a as the prompt's state machine applies them. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccessKeyBackupPromptModelTest {

    private class Harness(
        var writes: Boolean = true,
        var recorded: Boolean = true,
        val resumesSuccess: Boolean = false,
    ) {
        val backups = mutableListOf<AccessKeyBackupMethod>()
        val pauses = mutableListOf<Long>()
        var finishedCount = 0
        var writeCount = 0
        val statesAtBackup = mutableListOf<ButtonState>()

        lateinit var model: AccessKeyBackupPromptModel

        fun build(): AccessKeyBackupPromptModel {
            model = AccessKeyBackupPromptModel(
                writeImage = {
                    writeCount++
                    writes
                },
                backedUp = {
                    backups += it
                    statesAtBackup += model.state.value.buttonState
                    recorded
                },
                finished = { finishedCount++ },
                resumesSuccess = resumesSuccess,
                pause = { pauses += it },
            )
            return model
        }
    }

    private fun TestScope.harness(
        writes: Boolean = true,
        recorded: Boolean = true,
        resumesSuccess: Boolean = false,
    ) = Harness(writes, recorded, resumesSuccess).also { it.build() }

    @Test
    fun `A4 - a successful save records photos and plays the success state`() = runTest {
        val h = harness()

        h.model.saveTapped()

        assertEquals(listOf(AccessKeyBackupMethod.Photos), h.backups)
        assertEquals(ButtonState.Success, h.model.state.value.buttonState)
        assertEquals(listOf(150L, 500L), h.pauses)
        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A6 - the backup is recorded before the success state starts`() = runTest {
        val h = harness()

        h.model.saveTapped()

        // The record is written while the button is still loading, so a kill during the success
        // state does not lose it.
        assertEquals(listOf(ButtonState.Loading), h.statesAtBackup)
    }

    @Test
    fun `A4 - a failed save stays on the prompt and records nothing`() = runTest {
        val h = harness(writes = false)

        h.model.saveTapped()

        assertTrue(h.backups.isEmpty())
        assertEquals(0, h.finishedCount)
        assertEquals(ButtonState.Normal, h.model.state.value.buttonState)
    }

    @Test
    fun `A4 - a save that throws is a failed save`() = runTest {
        val h = Harness()
        val model = AccessKeyBackupPromptModel(
            writeImage = { error("insert failed") },
            backedUp = { h.backups += it; true },
            finished = { h.finishedCount++ },
            pause = { },
        )

        model.saveTapped()

        assertTrue(h.backups.isEmpty())
        assertTrue(model.state.value.showsScreenshotLink)
        assertEquals(ButtonState.Normal, model.state.value.buttonState)
    }

    @Test
    fun `A6a - a failed save swaps the hint for the screenshot link`() = runTest {
        val h = harness(writes = false)
        assertFalse(h.model.state.value.showsScreenshotLink)

        h.model.saveTapped()

        assertTrue(h.model.state.value.showsScreenshotLink)
    }

    @Test
    fun `A6a - the link stays for the presentation after a later save succeeds`() = runTest {
        val h = harness(writes = false)
        h.model.saveTapped()
        h.writes = true

        h.model.saveTapped()

        assertEquals(listOf(AccessKeyBackupMethod.Photos), h.backups)
        assertTrue(h.model.state.value.showsScreenshotLink)
    }

    @Test
    fun `A6a - a retry after a failed save writes again`() = runTest {
        val h = harness(writes = false)

        h.model.saveTapped()
        h.model.saveTapped()

        assertEquals(2, h.writeCount)
    }

    @Test
    fun `A5 - a screenshot records at once, then waits the settle time before success`() = runTest {
        val h = harness()

        h.model.screenshotTaken()

        assertEquals(listOf(AccessKeyBackupMethod.Screenshot), h.backups)
        assertEquals(listOf(ButtonState.Normal), h.statesAtBackup)
        assertEquals(listOf(750L, 150L, 500L), h.pauses)
        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A5 - Save and further screenshots are ignored while the screenshot success waits`() = runTest {
        val h = Harness()
        val model = AccessKeyBackupPromptModel(
            writeImage = { h.writeCount++; true },
            backedUp = { h.backups += it; true },
            finished = { h.finishedCount++ },
            pause = { kotlinx.coroutines.delay(it) },
        )

        val first = launch { model.screenshotTaken() }
        runCurrent()
        // The settle wait is running and the button still reads Normal.
        model.saveTapped()
        model.screenshotTaken()
        advanceUntilIdle()
        first.join()

        assertEquals(listOf(AccessKeyBackupMethod.Screenshot), h.backups)
        assertEquals(0, h.writeCount)
        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A5 - the success state waits while the activity is not resumed`() = runTest {
        val h = harness()
        h.model.activeChanged(false)

        val job = launch { h.model.screenshotTaken() }
        runCurrent()

        assertEquals(listOf(AccessKeyBackupMethod.Screenshot), h.backups)
        assertEquals(0, h.finishedCount)
        assertEquals(ButtonState.Normal, h.model.state.value.buttonState)

        h.model.activeChanged(true)
        advanceUntilIdle()
        job.join()

        assertEquals(ButtonState.Success, h.model.state.value.buttonState)
        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A5 - a prompt that left drops the pending screenshot success`() = runTest {
        val h = harness()
        h.model.activeChanged(false)

        val job = launch { h.model.screenshotTaken() }
        runCurrent()
        h.model.promptDisappeared()
        advanceUntilIdle()
        job.join()

        assertEquals(0, h.finishedCount)
        assertEquals(ButtonState.Normal, h.model.state.value.buttonState)
    }

    @Test
    fun `A5 - the app already resumed after the settle wait runs success without waiting`() = runTest {
        val h = harness()
        h.model.activeChanged(false)
        h.model.activeChanged(true)

        h.model.screenshotTaken()

        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A5 - a screenshot while the success state plays is ignored`() = runTest {
        val h = harness()
        h.model.saveTapped()

        h.model.screenshotTaken()

        assertEquals(listOf(AccessKeyBackupMethod.Photos), h.backups)
    }

    @Test
    fun `A5 (API 29–33) - the confirmation link opens the dialog and I've Saved It records screenshot_confirmed`() = runTest {
        val h = harness()

        h.model.screenshotLinkTapped()
        assertTrue(h.model.state.value.isConfirmingScreenshot)
        h.model.screenshotConfirmed()

        assertFalse(h.model.state.value.isConfirmingScreenshot)
        assertEquals(listOf(AccessKeyBackupMethod.ScreenshotConfirmed), h.backups)
        assertEquals(listOf(150L, 500L), h.pauses)
        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A5 (API 29–33) - Go Back closes the confirmation and records nothing`() = runTest {
        val h = harness()

        h.model.screenshotLinkTapped()
        h.model.screenshotConfirmationDismissed()

        assertFalse(h.model.state.value.isConfirmingScreenshot)
        assertTrue(h.backups.isEmpty())
        assertEquals(0, h.finishedCount)
    }

    @Test
    fun `A5 (API 29–33) - the link does nothing while the success state plays`() = runTest {
        val h = harness()
        h.model.saveTapped()

        h.model.screenshotLinkTapped()

        assertFalse(h.model.state.value.isConfirmingScreenshot)
    }

    @Test
    fun `A6 - Save is ignored while the button is loading`() = runTest {
        val h = Harness()
        val model = AccessKeyBackupPromptModel(
            writeImage = { h.writeCount++; true },
            backedUp = { h.backups += it; true },
            finished = { h.finishedCount++ },
            pause = { kotlinx.coroutines.delay(it) },
        )

        val first = launch { model.saveTapped() }
        runCurrent()
        assertEquals(ButtonState.Loading, model.state.value.buttonState)
        model.saveTapped()
        advanceUntilIdle()
        first.join()

        assertEquals(1, h.writeCount)
        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A1 - a backup that was not stored keeps the prompt up and the button live`() = runTest {
        val h = harness(recorded = false)

        h.model.saveTapped()

        assertEquals(ButtonState.Normal, h.model.state.value.buttonState)
        assertEquals(0, h.finishedCount)
        assertEquals(emptyList<Long>(), h.pauses)
    }

    @Test
    fun `A1 - a screenshot whose backup was not stored plays no success state and takes input again`() = runTest {
        val h = harness(recorded = false)

        h.model.screenshotTaken()
        h.model.screenshotTaken()

        assertEquals(2, h.backups.size)
        assertEquals(0, h.finishedCount)
        assertEquals(ButtonState.Normal, h.model.state.value.buttonState)
    }

    @Test
    fun `A6 - a prompt that takes over a recorded backup plays success and finishes without asking again`() = runTest {
        val h = harness(resumesSuccess = true)

        // Busy from the first frame, so the save is not offered while the success state is due.
        assertEquals(ButtonState.Loading, h.model.state.value.buttonState)
        h.model.saveTapped()
        assertEquals(0, h.writeCount)

        h.model.resumeIfBackedUp()

        assertTrue(h.backups.isEmpty())
        assertEquals(ButtonState.Success, h.model.state.value.buttonState)
        assertEquals(listOf(150L, 500L), h.pauses)
        assertEquals(1, h.finishedCount)
    }

    @Test
    fun `A6 - a prompt that still owes a backup does not resume`() = runTest {
        val h = harness()

        h.model.resumeIfBackedUp()

        assertEquals(ButtonState.Normal, h.model.state.value.buttonState)
        assertEquals(0, h.finishedCount)
    }

    @Test
    fun `A5 - a capture while the prompt's own dialog covers the key is ignored`() = runTest {
        val h = harness()

        h.model.keyCoverChanged(true)
        h.model.screenshotTaken()

        assertTrue(h.backups.isEmpty())
        assertEquals(ButtonState.Normal, h.model.state.value.buttonState)

        // Once the dialog is gone a capture counts again.
        h.model.keyCoverChanged(false)
        h.model.screenshotTaken()

        assertEquals(listOf(AccessKeyBackupMethod.Screenshot), h.backups)
    }

    @Test
    fun `A5 - a capture while the confirmation is up is ignored`() = runTest {
        val h = harness()

        h.model.screenshotLinkTapped()
        h.model.screenshotTaken()

        assertTrue(h.backups.isEmpty())
        assertTrue(h.model.state.value.isConfirmingScreenshot)
    }
}
