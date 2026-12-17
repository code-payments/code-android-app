package com.flipcash.app.myaccount

import androidx.compose.runtime.Composable
import com.flipcash.app.myaccount.internal.settings.SettingsCategoryPage
import com.flipcash.app.myaccount.internal.settings.SettingsPage

/** The Account settings page: Access Key, Require Biometrics, the gated Account Info and Switch Accounts, then Log Out and Delete Account. */
@Composable
fun SettingsAccountScreen() {
    SettingsCategoryPage(SettingsPage.Account)
}
