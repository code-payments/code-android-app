package com.flipcash.app.myaccount

import androidx.compose.runtime.Composable
import com.flipcash.app.myaccount.internal.settings.SettingsCategoryPage
import com.flipcash.app.myaccount.internal.settings.SettingsPage

/** The Advanced settings page: Chat Cash Bill and the other shipped toggles, Appearance, Application Logs and the flag-gated rows, then the gated Developer group. */
@Composable
fun SettingsAdvancedScreen() {
    SettingsCategoryPage(SettingsPage.Advanced)
}
