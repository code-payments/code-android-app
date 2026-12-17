package com.flipcash.app.myaccount.internal.settings

import com.flipcash.app.featureflags.BetaFeature
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.isShownInLabs
import com.flipcash.app.core.AppRoute
import org.junit.Assume.assumeNotNull
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Developer Flags is tied to the Beta Override alone (R10, D46): staff without the override does
 * not see it, and relocking hides it and drops a tap still in flight. Every other gated row keeps
 * staff OR override.
 */
class DeveloperFlagsGateTest {

    private val locked = SettingsGates(isStaff = false, betaOverride = false)
    private val overrideOnly = SettingsGates(isStaff = false, betaOverride = true)
    private val staffOnly = SettingsGates(isStaff = true, betaOverride = false)
    private val staffWithOverride = SettingsGates(isStaff = true, betaOverride = true)

    private val reduce = SettingsPagesViewModel.updateStateForEvent

    private fun developerRows(gates: SettingsGates): List<SettingsPageRow> =
        SettingsPageRows.advanced(gates = gates, flags = emptyList())
            .firstOrNull { it.title == com.flipcash.core.R.string.title_settingsSectionDeveloper }
            ?.rows
            .orEmpty()

    private fun stateWith(gates: SettingsGates) =
        reduce(SettingsPagesViewModel.Event.OnGatesUpdated(gates))(SettingsPagesViewModel.State())

    @Test
    fun `staff without the override does not see developer flags`() {
        assertEquals(
            listOf(SettingsPageRow.UnlinkEmail, SettingsPageRow.UnlinkPhone),
            developerRows(staffOnly),
        )
    }

    @Test
    fun `the override shows developer flags with or without staff`() {
        assertTrue(SettingsPageRow.DeveloperFlags in developerRows(overrideOnly))
        assertTrue(SettingsPageRow.DeveloperFlags in developerRows(staffWithOverride))
    }

    @Test
    fun `locked shows no developer section at all`() {
        val groups = SettingsPageRows.advanced(gates = locked, flags = emptyList())
        assertTrue(groups.none { it.title == com.flipcash.core.R.string.title_settingsSectionDeveloper })
        assertTrue(groups.all { it.rows.isNotEmpty() })
    }

    @Test
    fun `relocking the override hides developer flags`() {
        val unlocked = stateWith(overrideOnly)
        assertTrue(unlocked.advancedGroups.any { SettingsPageRow.DeveloperFlags in it.rows })

        val relocked = reduce(SettingsPagesViewModel.Event.OnGatesUpdated(locked))(unlocked)
        assertTrue(relocked.advancedGroups.none { SettingsPageRow.DeveloperFlags in it.rows })
        assertTrue(relocked.advancedGroups.none { it.title == com.flipcash.core.R.string.title_settingsSectionDeveloper })

        // Staff who relock the override keep the staff rows but lose Developer Flags.
        val staffRelocked = reduce(SettingsPagesViewModel.Event.OnGatesUpdated(staffOnly))(stateWith(staffWithOverride))
        assertTrue(staffRelocked.advancedGroups.none { SettingsPageRow.DeveloperFlags in it.rows })
        assertTrue(staffRelocked.advancedGroups.any { SettingsPageRow.UnlinkEmail in it.rows })
    }

    @Test
    fun `a developer flags tap is routed only while the row is shown`() {
        assertEquals(
            AppRoute.Menu.Lab(),
            SettingsPagesViewModel.routeFor(SettingsPageRow.DeveloperFlags, stateWith(overrideOnly)),
        )
        listOf(locked, staffOnly).forEach { gates ->
            assertNull(SettingsPagesViewModel.routeFor(SettingsPageRow.DeveloperFlags, stateWith(gates)))
        }
    }

    @Test
    fun `a stale developer flags tap after relock opens nothing`() {
        val relocked = reduce(SettingsPagesViewModel.Event.OnGatesUpdated(locked))(stateWith(overrideOnly))
        assertNull(SettingsPagesViewModel.routeFor(SettingsPageRow.DeveloperFlags, relocked))
    }

    @Test
    fun `other gated rows keep staff or the override`() {
        listOf(staffOnly, overrideOnly).forEach { gates ->
            val account = SettingsPageRows.account(biometricsSupported = false, gates = gates).first().rows
            assertTrue(SettingsPageRow.AccountInfo in account)
            assertTrue(SettingsPageRow.SwitchAccounts in account)
            assertTrue(SettingsPageRow.UnlinkEmail in developerRows(gates))
            assertTrue(SettingsPageRow.UnlinkPhone in developerRows(gates))
            assertEquals(
                AppRoute.Menu.UserProfile,
                SettingsPagesViewModel.routeFor(SettingsPageRow.AccountInfo, stateWith(gates)),
            )
        }
        assertNull(SettingsPagesViewModel.routeFor(SettingsPageRow.AccountInfo, stateWith(locked)))
    }

    @Test
    fun `contracts still needs staff and the override`() {
        assertFalse(SettingsPageRow.Contracts in developerRows(staffOnly))
        assertFalse(SettingsPageRow.Contracts in developerRows(overrideOnly))
        assertTrue(SettingsPageRow.Contracts in developerRows(staffWithOverride))
    }

    @Test
    fun `staff-visible beta toggles still follow staff, not the override`() {
        val candidate = FeatureFlag.entries.firstOrNull {
            it != FeatureFlag.ChatCashBill && !it.isOptionFlag &&
                it.isShownInLabsFor(isStaff = true) && !it.isShownInLabsFor(isStaff = false)
        }
        // Reported as skipped, not passed, if no shipped flag is staff-only any more.
        assumeNotNull(candidate)
        val staffFlag = requireNotNull(candidate)
        val flags = listOf(BetaFeature(staffFlag, enabled = false))
        val staffRows = SettingsPageRows.advanced(gates = staffOnly, flags = flags).first().rows
        assertTrue(SettingsPageRow.BetaToggle(staffFlag) in staffRows)
        val overrideRows = SettingsPageRows.advanced(gates = overrideOnly, flags = flags).first().rows
        assertFalse(SettingsPageRow.BetaToggle(staffFlag) in overrideRows)
    }

    private fun FeatureFlag<*>.isShownInLabsFor(isStaff: Boolean) =
        isShownInLabs(showAllFlags = false, isStaff = isStaff, onboarding = false)
}
