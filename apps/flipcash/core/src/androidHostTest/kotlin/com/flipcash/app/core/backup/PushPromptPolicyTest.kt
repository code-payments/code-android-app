package com.flipcash.app.core.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

/** Spec B2 (Add Money hold), B4 (card cadence) and B5 (priority). */
class PushPromptPolicyTest {

    private val deniedAt = 1_800_000_000_000L
    private val day = 1.days.inWholeMilliseconds

    // region B5

    @Test
    fun `B5 row 28 - a pending Access Key prompt holds every push ask`() {
        assertFalse(PushAskGate.allows(isBackupPromptPending = true, isAwaitingForegroundAfterPrompt = false))
    }

    @Test
    fun `B5 - a completed prompt holds push asks until the next foreground`() {
        assertFalse(PushAskGate.allows(isBackupPromptPending = false, isAwaitingForegroundAfterPrompt = true))
        assertTrue(PushAskGate.allows(isBackupPromptPending = false, isAwaitingForegroundAfterPrompt = false))
    }

    @Test
    fun `B2 row 21 - Add Money never asks while a backup is owed`() {
        assertFalse(PushAskGate.allowsAddMoneyAsk(owesBackup = true, allowsPushAsk = true))
        assertFalse(PushAskGate.allowsAddMoneyAsk(owesBackup = false, allowsPushAsk = false))
        assertTrue(PushAskGate.allowsAddMoneyAsk(owesBackup = false, allowsPushAsk = true))
    }

    // endregion

    // region B4

    private fun NotificationsCardCadence.visible(
        now: Long,
        dismissedAt: Long? = null,
        notificationsEnabled: Boolean = false,
        allowsPushAsk: Boolean = true,
    ) = isVisible(
        notificationsEnabled = notificationsEnabled,
        deniedAt = deniedAt,
        dismissedAt = dismissedAt,
        allowsPushAsk = allowsPushAsk,
        now = now,
    )

    @Test
    fun `B4 row 22 - no card less than 3 days after denial`() {
        assertFalse(NotificationsCardCadence.Standard.visible(now = deniedAt + 3 * day - 1))
    }

    @Test
    fun `B4 row 23 - the card shows 3 days after denial`() {
        assertTrue(NotificationsCardCadence.Standard.visible(now = deniedAt + 3 * day))
    }

    @Test
    fun `B4 row 24 - a dismissed card returns 7 days later and not before`() {
        val dismissedAt = deniedAt + 4 * day
        assertFalse(NotificationsCardCadence.Standard.visible(now = dismissedAt + 7 * day - 1, dismissedAt = dismissedAt))
        assertTrue(NotificationsCardCadence.Standard.visible(now = dismissedAt + 7 * day, dismissedAt = dismissedAt))
    }

    @Test
    fun `B4 - a second dismissal waits another 7 days`() {
        val first = deniedAt + 4 * day
        val second = first + 8 * day
        assertFalse(NotificationsCardCadence.Standard.visible(now = second + 7 * day - 1, dismissedAt = second))
        assertTrue(NotificationsCardCadence.Standard.visible(now = second + 7 * day, dismissedAt = second))
    }

    @Test
    fun `B4 row 25 - the card hides once notifications are on`() {
        assertFalse(NotificationsCardCadence.Standard.visible(now = deniedAt + 30 * day, notificationsEnabled = true))
    }

    @Test
    fun `B4 row 28 - the card waits while push asks are held`() {
        assertFalse(NotificationsCardCadence.Standard.visible(now = deniedAt + 30 * day, allowsPushAsk = false))
    }

    @Test
    fun `B4 - no card before a denial has been observed`() {
        assertFalse(
            NotificationsCardCadence.Standard.isVisible(
                notificationsEnabled = false, deniedAt = null, dismissedAt = null, allowsPushAsk = true, now = deniedAt,
            ),
        )
    }

    @Test
    fun `B4 row 27 - the debug cadence is 3 minutes after denial and 7 after dismissal`() {
        val cadence = NotificationsCardCadence.Debug
        assertEquals(3.minutes, cadence.afterDenial)
        assertEquals(7.minutes, cadence.afterDismissal)
        assertEquals(deniedAt + 180_000, cadence.dueAt(deniedAt, dismissedAt = null))

        val dismissedAt = deniedAt + 200_000
        assertEquals(dismissedAt + 420_000, cadence.dueAt(deniedAt, dismissedAt))
    }

    @Test
    fun `B4 - the release cadence is 3 days and 7 days`() {
        assertEquals(3.days, NotificationsCardCadence.Standard.afterDenial)
        assertEquals(7.days, NotificationsCardCadence.Standard.afterDismissal)
    }

    @Test
    fun `B4 - the first observed denial is kept`() {
        val later = deniedAt + day
        assertEquals(deniedAt, NotificationsCardCadence.recordingDenial(null, notificationsEnabled = false, now = deniedAt))
        assertEquals(deniedAt, NotificationsCardCadence.recordingDenial(deniedAt, notificationsEnabled = false, now = later))
        assertNull(NotificationsCardCadence.recordingDenial(null, notificationsEnabled = true, now = later))
    }

    // endregion
}
