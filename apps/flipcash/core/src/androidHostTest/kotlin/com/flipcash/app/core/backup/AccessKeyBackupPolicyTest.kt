package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyBackupPolicy.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Spec A1 (record and migration) and A2 (presentation point). */
class AccessKeyBackupPolicyTest {

    private val groupsRoot = Surface(isGroupsRootIdle = true, hasOpenPresentation = false, isSettling = false)
    private val chatOpen = Surface(isGroupsRootIdle = false, hasOpenPresentation = false, isSettling = false)
    private val settling = Surface(isGroupsRootIdle = true, hasOpenPresentation = false, isSettling = true)
    private val sheetOpen = Surface(isGroupsRootIdle = false, hasOpenPresentation = true, isSettling = false)

    // region A1

    @Test
    fun `A1 row 17a - a Group Money account with nothing stored owes a backup after upgrade`() {
        assertEquals(
            AccessKeyBackupRecord.Required,
            AccessKeyBackupPolicy.migrated(null, startedInGroupMoney = true),
        )
    }

    @Test
    fun `A1 row 17 - an account made before Group Money with nothing stored is left alone`() {
        assertNull(AccessKeyBackupPolicy.migrated(null, startedInGroupMoney = false))
    }

    @Test
    fun `A1 - migration never rewrites a stored record`() {
        for (stored in AccessKeyBackupRecord.entries) {
            assertEquals(stored, AccessKeyBackupPolicy.migrated(stored, startedInGroupMoney = true))
            assertEquals(stored, AccessKeyBackupPolicy.migrated(stored, startedInGroupMoney = false))
        }
    }

    @Test
    fun `A1 - only an unbacked record needs a backup`() {
        assertTrue(AccessKeyBackupRecord.Required.needsBackup)
        assertFalse(AccessKeyBackupRecord.BackedUp.needsBackup)
    }

    @Test
    fun `A1 - the required_funded value an earlier build stored reads as required`() {
        assertEquals(AccessKeyBackupRecord.Required, AccessKeyBackupRecord.fromStored("required_funded"))
    }

    @Test
    fun `A1 - a stored value round trips and an unknown one reads as no record`() {
        for (record in AccessKeyBackupRecord.entries) {
            assertEquals(record, AccessKeyBackupRecord.fromStored(record.storedValue))
        }
        assertNull(AccessKeyBackupRecord.fromStored(null))
        assertNull(AccessKeyBackupRecord.fromStored("nonsense"))
    }

    @Test
    fun `A1 - the method values match the analytics catalogue`() {
        assertEquals("photos", AccessKeyBackupMethod.Photos.analyticsValue)
        assertEquals("screenshot", AccessKeyBackupMethod.Screenshot.analyticsValue)
        assertEquals("screenshot_confirmed", AccessKeyBackupMethod.ScreenshotConfirmed.analyticsValue)
        assertEquals("settings", AccessKeyBackupMethod.Settings.analyticsValue)
    }

    // endregion

    // region A2 presentation point

    @Test
    fun `A2 row 1 - the idle Groups root is a presentation point`() {
        assertTrue(AccessKeyBackupPolicy.atPresentationPoint(isForegroundArmed = false, surface = groupsRoot))
    }

    @Test
    fun `A2 row 2 - a chat is a presentation point only when a foreground armed the check`() {
        assertFalse(AccessKeyBackupPolicy.atPresentationPoint(isForegroundArmed = false, surface = chatOpen))
        assertTrue(AccessKeyBackupPolicy.atPresentationPoint(isForegroundArmed = true, surface = chatOpen))
    }

    @Test
    fun `A2 - a settling payment or a processing screen is never a presentation point`() {
        assertFalse(AccessKeyBackupPolicy.atPresentationPoint(isForegroundArmed = false, surface = settling))
        assertFalse(AccessKeyBackupPolicy.atPresentationPoint(isForegroundArmed = true, surface = settling))
    }

    @Test
    fun `A2 - an open sheet is not a presentation point until it closes`() {
        assertFalse(AccessKeyBackupPolicy.atPresentationPoint(isForegroundArmed = true, surface = sheetOpen))
    }

    @Test
    fun `A2 - nothing is a presentation point before the shell first reports its surface`() {
        assertFalse(AccessKeyBackupPolicy.atPresentationPoint(isForegroundArmed = true, surface = Surface.Unknown))
    }

    // endregion
}
