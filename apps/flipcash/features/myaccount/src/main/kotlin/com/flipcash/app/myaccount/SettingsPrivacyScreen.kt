package com.flipcash.app.myaccount

import androidx.compose.runtime.Composable
import com.flipcash.app.myaccount.internal.settings.SettingsCategoryPage
import com.flipcash.app.myaccount.internal.settings.SettingsPage

/** The Privacy settings page: Blocked People, and Trusted Websites while external-link confirmation ships; each shows its count once it loads. */
@Composable
fun SettingsPrivacyScreen() {
    SettingsCategoryPage(SettingsPage.Privacy)
}
