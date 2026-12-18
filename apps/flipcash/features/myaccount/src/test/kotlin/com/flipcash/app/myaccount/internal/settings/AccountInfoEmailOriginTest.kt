package com.flipcash.app.myaccount.internal.settings

import com.flipcash.app.core.verification.email.EmailDeeplinkOrigin
import com.flipcash.app.core.AppRoute
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The Account Info row opens [AppRoute.Menu.UserProfile], which starts email verification with
 * itself as the origin. The emailed link must carry an origin so it returns to the Account page.
 */
class AccountInfoEmailOriginTest {

    @Test
    fun `account info verification carries the my account origin`() {
        val route = SettingsPagesViewModel.destination(SettingsPageRow.AccountInfo)
        assertEquals(AppRoute.Menu.UserProfile, route)
        val origin = EmailDeeplinkOrigin.fromRoute(route)
        assertEquals(EmailDeeplinkOrigin.MyAccount, origin)
        assertEquals(EmailDeeplinkOrigin.MyAccount, EmailDeeplinkOrigin.deserialize(origin!!.serialize()))
    }

    @Test
    fun `the account pages still map to my account`() {
        assertEquals(EmailDeeplinkOrigin.MyAccount, EmailDeeplinkOrigin.fromRoute(AppRoute.Menu.SettingsAccount))
        assertEquals(EmailDeeplinkOrigin.MyAccount, EmailDeeplinkOrigin.fromRoute(AppRoute.Menu.SettingsAdvanced))
    }

    @Test
    fun `an unrelated route has no origin`() {
        assertNull(EmailDeeplinkOrigin.fromRoute(AppRoute.Menu.OwnProfile))
    }
}
