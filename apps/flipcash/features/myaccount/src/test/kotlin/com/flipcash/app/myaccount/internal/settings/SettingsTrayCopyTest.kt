package com.flipcash.app.myaccount.internal.settings

import android.content.Context
import org.robolectric.RuntimeEnvironment
import com.flipcash.core.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.assertEquals

/**
 * The words the settings trays show. The action tests pin resource ids through a fake resource
 * helper; this pins what those ids resolve to.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsTrayCopyTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    private fun words(id: Int) = context.getString(id)

    @Test
    fun `view access key tray`() {
        assertEquals("View Your Access Key?", words(R.string.prompt_title_viewAccessKey))
        assertEquals(
            "Your Access Key will grant access to your Flipcash account. Keep it private and safe",
            words(R.string.prompt_description_viewAccessKey),
        )
        assertEquals("View Access Key", words(R.string.action_viewAccessKey))
    }

    @Test
    fun `log out tray`() {
        assertEquals("Are You Sure You Want To Log Out?", words(R.string.prompt_title_logOutConfirm))
        assertEquals("You can get into this account using your Access Key", words(R.string.prompt_description_logOutConfirm))
        assertEquals("Log Out", words(R.string.action_logout))
    }

    @Test
    fun `unlink email tray`() {
        assertEquals("Unlink Email?", words(R.string.prompt_title_unlinkEmailConfirm))
        assertEquals("This will unlink the email from your account.", words(R.string.prompt_description_unlinkEmailConfirm))
        assertEquals("Unlink Email", words(R.string.action_unlinkEmail))
    }

    @Test
    fun `unlink phone tray`() {
        assertEquals("Unlink Phone Number?", words(R.string.prompt_title_unlinkPhone))
        assertEquals("Your phone number will be removed from your profile.", words(R.string.prompt_description_unlinkPhone))
        assertEquals("Unlink Phone", words(R.string.action_unlinkPhone))
    }
}
