package com.flipcash.app.core.backup

import com.flipcash.app.core.backup.AccessKeyBackupPolicy.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Spec A1 (flag and migration) and A2 (eligibility and presentation point). */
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
        assertTrue(AccessKeyBackupRecord.RequiredFunded.needsBackup)
        assertFalse(AccessKeyBackupRecord.BackedUp.needsBackup)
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

    // region A2 funding

    @Test
    fun `A2 row 1 - a positive balance latches funding`() {
        assertEquals(
            AccessKeyBackupRecord.RequiredFunded,
            AccessKeyBackupPolicy.funded(AccessKeyBackupRecord.Required, holdsBalance = true),
        )
    }

    @Test
    fun `A2 row 1 - a zero balance does not latch funding`() {
        assertEquals(
            AccessKeyBackupRecord.Required,
            AccessKeyBackupPolicy.funded(AccessKeyBackupRecord.Required, holdsBalance = false),
        )
    }

    @Test
    fun `A2 - funding stays latched after the balance returns to zero`() {
        assertEquals(
            AccessKeyBackupRecord.RequiredFunded,
            AccessKeyBackupPolicy.funded(AccessKeyBackupRecord.RequiredFunded, holdsBalance = false),
        )
    }

    @Test
    fun `A2 rows 15 16 17 - a backed up or unmigrated account never latches`() {
        for (record in listOf(null, AccessKeyBackupRecord.BackedUp)) {
            assertEquals(record, AccessKeyBackupPolicy.funded(record, holdsBalance = true))
        }
    }

    // endregion

    // region A2 eligibility

    @Test
    fun `A2 row 4 - a funded unbacked account is eligible`() {
        assertTrue(AccessKeyBackupPolicy.isEligible(AccessKeyBackupRecord.RequiredFunded))
    }

    @Test
    fun `A2 rows 17 18 - an unfunded or backed up account or one with no record is not eligible`() {
        for (record in listOf(null, AccessKeyBackupRecord.Required, AccessKeyBackupRecord.BackedUp)) {
            assertFalse(AccessKeyBackupPolicy.isEligible(record))
        }
    }

    // endregion

    // region A2 presentation point

    @Test
    fun `A2 row 1 - presents on the idle Groups root`() {
        assertTrue(AccessKeyBackupPolicy.shouldPresent(isEligible = true, isForegroundArmed = false, surface = groupsRoot))
    }

    @Test
    fun `A2 row 2 - waits while a chat is open unless a foreground armed it`() {
        assertFalse(AccessKeyBackupPolicy.shouldPresent(isEligible = true, isForegroundArmed = false, surface = chatOpen))
        assertTrue(AccessKeyBackupPolicy.shouldPresent(isEligible = true, isForegroundArmed = true, surface = chatOpen))
    }

    @Test
    fun `A2 - never presents over a settling payment or a processing screen`() {
        assertFalse(AccessKeyBackupPolicy.shouldPresent(isEligible = true, isForegroundArmed = false, surface = settling))
        assertFalse(AccessKeyBackupPolicy.shouldPresent(isEligible = true, isForegroundArmed = true, surface = settling))
    }

    @Test
    fun `A2 - waits for an open sheet to close`() {
        assertFalse(AccessKeyBackupPolicy.shouldPresent(isEligible = true, isForegroundArmed = true, surface = sheetOpen))
    }

    @Test
    fun `A2 - an ineligible account never presents`() {
        assertFalse(AccessKeyBackupPolicy.shouldPresent(isEligible = false, isForegroundArmed = true, surface = groupsRoot))
    }

    @Test
    fun `A2 - nothing presents before the shell first reports its surface`() {
        assertFalse(AccessKeyBackupPolicy.shouldPresent(isEligible = true, isForegroundArmed = true, surface = Surface.Unknown))
    }

    // endregion
}
