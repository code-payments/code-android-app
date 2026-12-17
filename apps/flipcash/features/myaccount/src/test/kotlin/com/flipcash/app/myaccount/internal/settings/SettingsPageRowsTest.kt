package com.flipcash.app.myaccount.internal.settings

import com.flipcash.app.featureflags.BetaFeature
import com.flipcash.app.featureflags.FeatureFlag
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SettingsPageRowsTest {

    private val locked = SettingsGates(isStaff = false, betaOverride = false)
    private val overrideOnly = SettingsGates(isStaff = false, betaOverride = true)
    private val staffOnly = SettingsGates(isStaff = true, betaOverride = false)
    private val staffWithOverride = SettingsGates(isStaff = true, betaOverride = true)

    @Test
    fun `account locked shows access key, biometrics and the exits`() {
        val groups = SettingsPageRows.account(biometricsSupported = true, gates = locked)
        assertEquals(
            listOf(
                listOf(SettingsPageRow.AccessKey, SettingsPageRow.RequireBiometrics),
                listOf(SettingsPageRow.LogOut, SettingsPageRow.DeleteAccount),
            ),
            groups.map { it.rows },
        )
    }

    @Test
    fun `account unlocked by staff or the override adds account info and switch accounts`() {
        listOf(overrideOnly, staffOnly).forEach { gates ->
            val first = SettingsPageRows.account(biometricsSupported = true, gates = gates).first().rows
            assertEquals(
                listOf(
                    SettingsPageRow.AccessKey,
                    SettingsPageRow.RequireBiometrics,
                    SettingsPageRow.AccountInfo,
                    SettingsPageRow.SwitchAccounts,
                ),
                first,
            )
        }
    }

    @Test
    fun `account drops biometrics when the device has none`() {
        val first = SettingsPageRows.account(biometricsSupported = false, gates = locked).first().rows
        assertEquals(listOf(SettingsPageRow.AccessKey), first)
    }

    @Test
    fun `privacy hides trusted websites while link confirmation is off`() {
        assertEquals(
            listOf(SettingsPageRow.BlockedPeople),
            SettingsPageRows.privacy(externalLinkConfirmationEnabled = false).single().rows,
        )
        assertEquals(
            listOf(SettingsPageRow.BlockedPeople, SettingsPageRow.TrustedWebsites),
            SettingsPageRows.privacy(externalLinkConfirmationEnabled = true).single().rows,
        )
    }

    @Test
    fun `advanced locked has no developer group`() {
        val groups = SettingsPageRows.advanced(gates = locked, flags = emptyList())
        assertEquals(1, groups.size)
        assertNull(groups.single().title)
        val rows = groups.single().rows
        assertEquals(SettingsPageRow.ChatCashBill, rows.first())
        assertTrue(SettingsPageRow.Appearance in rows)
        assertTrue(SettingsPageRow.ApplicationLogs in rows)
        assertFalse(SettingsPageRow.LinkDesktop in rows)
    }

    @Test
    fun `advanced unlocked by the override shows developer rows without contracts`() {
        val developer = SettingsPageRows.advanced(gates = overrideOnly, flags = emptyList())[1]
        assertEquals(
            listOf(
                SettingsPageRow.DeveloperFlags,
                SettingsPageRow.UnlinkEmail,
                SettingsPageRow.UnlinkPhone,
            ),
            developer.rows,
        )
    }

    @Test
    fun `contracts needs staff and the override`() {
        val staff = SettingsPageRows.advanced(gates = staffOnly, flags = emptyList())[1].rows
        assertFalse(SettingsPageRow.Contracts in staff)

        val both = SettingsPageRows.advanced(gates = staffWithOverride, flags = emptyList())[1].rows
        assertEquals(
            listOf(
                SettingsPageRow.DeveloperFlags,
                SettingsPageRow.Contracts,
                SettingsPageRow.UnlinkEmail,
                SettingsPageRow.UnlinkPhone,
            ),
            both,
        )
    }

    @Test
    fun `advanced shows flag-gated rows only when their flag is on`() {
        val flags = listOf(
            BetaFeature(FeatureFlag.LinkDesktop, enabled = true),
            BetaFeature(FeatureFlag.CurrencySettingsRows, enabled = true),
        )
        val rows = SettingsPageRows.advanced(gates = locked, flags = flags).first().rows
        assertTrue(SettingsPageRow.LinkDesktop in rows)
        assertTrue(SettingsPageRow.CreateCurrency in rows)
        assertTrue(SettingsPageRow.CurrencyLeaderboard in rows)
    }

    @Test
    fun `chat cash bill is never repeated as a beta toggle`() {
        val flags = listOf(BetaFeature(FeatureFlag.ChatCashBill, enabled = true))
        val rows = SettingsPageRows.advanced(gates = staffWithOverride, flags = flags).first().rows
        assertEquals(1, rows.count { it == SettingsPageRow.ChatCashBill })
        assertFalse(SettingsPageRow.BetaToggle(FeatureFlag.ChatCashBill) in rows)
    }
}
