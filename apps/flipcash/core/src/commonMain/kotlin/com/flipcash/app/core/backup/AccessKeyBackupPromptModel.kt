package com.flipcash.app.core.backup

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Drives the blocking backup prompt: the Photos save, screenshot detection, the A6a fallback link
 * and the success state (spec A4–A6a). One instance serves one presentation of the prompt.
 *
 * @param writeImage Saves the Access Key image to Photos; true when it was written. It reports its
 * own failure to the user.
 * @param backedUp Records the backup before the success state plays; true when the account no longer
 * owes one. False means it was not stored, and the prompt stays up with the button live again.
 * @param finished Called when the success state ends and the prompt can leave.
 * @param resumesSuccess True when the account is already backed up as this prompt starts: an earlier
 * presentation recorded the backup and left (a biometric lock covered it) before its success state
 * finished. [resumeIfBackedUp] then plays the success state and finishes, instead of asking again.
 * @param pause Waits for the given milliseconds; injected so tests don't sit through the waits.
 */
class AccessKeyBackupPromptModel(
    private val writeImage: suspend () -> Boolean,
    private val backedUp: suspend (AccessKeyBackupMethod) -> Boolean,
    private val finished: () -> Unit,
    private val resumesSuccess: Boolean = false,
    private val pause: suspend (milliseconds: Long) -> Unit = { delay(it) },
) {

    /** The primary button's state; anything but [Normal] disables it and ignores other input. */
    enum class ButtonState { Normal, Loading, Success }

    data class State(
        val buttonState: ButtonState = ButtonState.Normal,
        /** Whether the static screenshot hint is replaced by "Took a Screenshot Instead?" (A6a). */
        val showsScreenshotLink: Boolean = false,
        /** Whether the "Did You Save Your Access Key?" confirmation is up. */
        val isConfirmingScreenshot: Boolean = false,
    )

    // A resumed prompt never offers the save again, so its button starts out busy.
    private val _state = MutableStateFlow(
        State(buttonState = if (resumesSuccess) ButtonState.Loading else ButtonState.Normal),
    )
    val state: StateFlow<State> = _state.asStateFlow()

    /** Set from a detected screenshot until its success state starts; input is ignored meanwhile. */
    private var isAwaitingScreenshotSuccess = false
    /** True while the prompt's own error or confirmation covers the key (spec A5). */
    private var isKeyCovered = false
    private var isActive = true
    private var hasLeft = false
    private var activeWaiter: CompletableDeferred<Unit>? = null

    private val acceptsInput: Boolean
        get() = _state.value.buttonState == ButtonState.Normal && !isAwaitingScreenshotSuccess

    /**
     * Plays the success state and finishes when this prompt took over from one that already
     * recorded the backup (spec A6). Does nothing for a prompt that still owes one.
     */
    suspend fun resumeIfBackedUp() {
        if (resumesSuccess) showSuccess()
    }

    /** The user tapped "Save Access Key to Photos". */
    suspend fun saveTapped() {
        if (!acceptsInput) return
        write()
    }

    /**
     * The system reported a screenshot while the prompt shows: the backup is recorded at once, and
     * the success state runs after the settle wait and once the app is resumed again (spec A5).
     */
    suspend fun screenshotTaken() {
        // A capture while the prompt's own dialog covers the key shows no key, so it doesn't count.
        if (!acceptsInput || isKeyCovered || _state.value.isConfirmingScreenshot) return
        isAwaitingScreenshotSuccess = true
        if (!backedUp(AccessKeyBackupMethod.Screenshot)) {
            isAwaitingScreenshotSuccess = false
            return
        }
        pause(ScreenshotSettleMilliseconds)
        if (!isActive && !hasLeft) {
            val waiter = CompletableDeferred<Unit>()
            activeWaiter = waiter
            waiter.await()
        }
        if (hasLeft) return
        showSuccess()
    }

    /** The user tapped "Took a Screenshot Instead?". */
    fun screenshotLinkTapped() {
        if (!acceptsInput) return
        _state.update { it.copy(isConfirmingScreenshot = true) }
    }

    /** "I've Saved It" on the confirmation. */
    suspend fun screenshotConfirmed() {
        _state.update { it.copy(isConfirmingScreenshot = false) }
        if (!acceptsInput) return
        succeed(AccessKeyBackupMethod.ScreenshotConfirmed)
    }

    /** "Go Back", the back gesture or a tap outside the confirmation. */
    fun screenshotConfirmationDismissed() {
        _state.update { it.copy(isConfirmingScreenshot = false) }
    }

    /** The prompt's own error or confirmation came up over the key, or went away. */
    fun keyCoverChanged(isCovered: Boolean) {
        isKeyCovered = isCovered
    }

    /** The activity resumed or paused; a screenshot success waiting on a paused one resumes. */
    fun activeChanged(isActive: Boolean) {
        this.isActive = isActive
        if (isActive) resumeActiveWaiter()
    }

    /** The prompt left the screen; a pending screenshot success is dropped. */
    fun promptDisappeared() {
        hasLeft = true
        resumeActiveWaiter()
    }

    private fun resumeActiveWaiter() {
        activeWaiter?.complete(Unit)
        activeWaiter = null
    }

    private suspend fun write() {
        _state.update { it.copy(buttonState = ButtonState.Loading) }
        val written = try {
            writeImage()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!written) {
            // The failure copy is shown by the writer. On API 34+ the static hint becomes the link,
            // for the rest of this presentation, so a device that can't write still has a way out.
            _state.update { it.copy(buttonState = ButtonState.Normal, showsScreenshotLink = true) }
            return
        }
        succeed(AccessKeyBackupMethod.Photos)
    }

    private suspend fun succeed(method: AccessKeyBackupMethod) {
        _state.update { it.copy(buttonState = ButtonState.Loading) }
        if (!backedUp(method)) {
            _state.update { it.copy(buttonState = ButtonState.Normal) }
            return
        }
        showSuccess()
    }

    private suspend fun showSuccess() {
        _state.update { it.copy(buttonState = ButtonState.Loading) }
        pause(SuccessDelayMilliseconds)
        _state.update { it.copy(buttonState = ButtonState.Success) }
        pause(SuccessHoldMilliseconds)
        finished()
    }

    companion object {
        /** Keeps a screenshot's success state from playing under the system's capture animation. */
        const val ScreenshotSettleMilliseconds = 750L
        const val SuccessDelayMilliseconds = 150L
        const val SuccessHoldMilliseconds = 500L
    }
}
