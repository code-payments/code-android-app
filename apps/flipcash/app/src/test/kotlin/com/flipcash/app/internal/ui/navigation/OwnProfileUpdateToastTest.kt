package com.flipcash.app.internal.ui.navigation

import com.flipcash.app.core.AppRoute
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The update toast stays off a screen that already shows the version card. */
class OwnProfileUpdateToastTest {

    @Test
    fun `You carries the version card, pushed or as the classic tab`() {
        assertTrue(AppRoute.Menu.OwnProfile.carriesVersionCard())
        assertTrue(AppRoute.Tabs.Menu.carriesVersionCard())
        assertTrue(AppRoute.Menu.Settings.carriesVersionCard())
    }

    @Test
    fun `the homes and Settings categories do not`() {
        assertFalse(AppRoute.Tabs.Wallet.carriesVersionCard())
        assertFalse(AppRoute.Tabs.Chats.carriesVersionCard())
        assertFalse(AppRoute.Menu.SettingsAdvanced.carriesVersionCard())
        assertFalse(null.carriesVersionCard())
    }
}
