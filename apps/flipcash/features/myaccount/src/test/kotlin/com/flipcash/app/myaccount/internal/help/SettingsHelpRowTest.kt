package com.flipcash.app.myaccount.internal.help

import com.flipcash.features.myaccount.R
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SettingsHelpRowTest {

    @Test
    fun `support rows come first and the legal rows sit in their own group`() {
        assertEquals(
            listOf(
                listOf(SettingsHelpRow.ContactSupport, SettingsHelpRow.ShareAppLogs),
                listOf(SettingsHelpRow.Terms, SettingsHelpRow.Privacy),
            ),
            SettingsHelpRow.groups,
        )
    }

    // legal-urls: the same resources the signed-out screen links.
    @Test
    fun `legal rows open the signed-out screen's terms and privacy pages`() {
        assertEquals(R.string.app_tos, SettingsHelpRow.Terms.url)
        assertEquals(R.string.app_privacy_policy, SettingsHelpRow.Privacy.url)
        assertNull(SettingsHelpRow.ContactSupport.url)
        assertNull(SettingsHelpRow.ShareAppLogs.url)
    }
}
