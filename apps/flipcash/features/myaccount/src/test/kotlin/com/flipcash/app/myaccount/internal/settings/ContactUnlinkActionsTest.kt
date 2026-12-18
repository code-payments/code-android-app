package com.flipcash.app.myaccount.internal.settings

import com.flipcash.core.R
import com.flipcash.services.controllers.ContactVerificationController
import com.flipcash.services.models.ContactMethod
import com.flipcash.services.models.UserProfile
import com.flipcash.services.models.VerifiableContactMethod
import com.flipcash.services.user.UserManager
import com.getcode.manager.BottomBarManager
import com.getcode.manager.BottomBarManager.BottomBarMessageType
import com.getcode.util.resources.FakeResourceHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ContactUnlinkActionsTest {

    private val userManager = mockk<UserManager>()
    private val contactController = mockk<ContactVerificationController>(relaxed = true)
    private val resources = FakeResourceHelper()

    private fun TestScope.actions() = ContactUnlinkActions(
        userManager = userManager,
        contactController = contactController,
        resources = resources,
        scope = this,
    )

    private fun profile(email: VerifiableContactMethod? = null, phone: VerifiableContactMethod? = null) {
        every { userManager.profile } returns UserProfile.Empty.copy(email = email, phoneNumber = phone)
    }

    private fun last() = BottomBarManager.messages.value.last()

    @After
    fun tearDown() = BottomBarManager.clear()

    @Test
    fun `unlink email confirm shows its title, body and one action`() = runTest {
        actions().confirmUnlinkEmail()
        val message = last()
        assertEquals(resources.getString(R.string.prompt_title_unlinkEmailConfirm), message.title)
        assertEquals(resources.getString(R.string.prompt_description_unlinkEmailConfirm), message.subtitle)
        assertEquals(listOf(resources.getString(R.string.action_unlinkEmail)), message.actions.map { it.text.text })
        assertTrue(message.showCancel)
    }

    @Test
    fun `unlink phone confirm shows its title, body and one action`() = runTest {
        actions().confirmUnlinkPhone()
        val message = last()
        assertEquals(resources.getString(R.string.prompt_title_unlinkPhone), message.title)
        assertEquals(resources.getString(R.string.prompt_description_unlinkPhone), message.subtitle)
        assertEquals(listOf(resources.getString(R.string.action_unlinkPhone)), message.actions.map { it.text.text })
        assertTrue(message.showCancel)
    }

    @Test
    fun `confirming the email tray unlinks the verified email`() = runTest {
        profile(email = VerifiableContactMethod("a@b.co", verified = true))
        coEvery { contactController.unlink(any()) } returns Result.success(Unit)
        actions().confirmUnlinkEmail()
        last().actions.single().onClick()
        advanceUntilIdle()
        coVerify(exactly = 1) { contactController.unlink(ContactMethod.Email("a@b.co")) }
    }

    @Test
    fun `an unverified email is removed locally without a server unlink`() = runTest {
        profile(email = VerifiableContactMethod("a@b.co", verified = false))
        actions().unlinkEmail()
        verify(exactly = 1) { contactController.removeLocalUnverified(ContactMethod.Email("a@b.co")) }
        coVerify(exactly = 0) { contactController.unlink(any()) }
        assertEquals(BottomBarMessageType.SUCCESS, last().type)
        assertEquals(resources.getString(R.string.prompt_title_emailUnlinked), last().title)
    }

    @Test
    fun `a verified email unlink shows success`() = runTest {
        profile(email = VerifiableContactMethod("a@b.co", verified = true))
        coEvery { contactController.unlink(any()) } returns Result.success(Unit)
        actions().unlinkEmail()
        assertEquals(BottomBarMessageType.SUCCESS, last().type)
        assertEquals(resources.getString(R.string.prompt_title_emailUnlinked), last().title)
    }

    @Test
    fun `a failed email unlink shows the error`() = runTest {
        profile(email = VerifiableContactMethod("a@b.co", verified = true))
        coEvery { contactController.unlink(any()) } returns Result.failure(IllegalStateException("offline"))
        actions().unlinkEmail()
        assertEquals(BottomBarMessageType.ERROR, last().type)
        assertEquals(resources.getString(R.string.error_title_failedToUnlinkEmail), last().title)
    }

    @Test
    fun `a verified phone unlink shows success`() = runTest {
        profile(phone = VerifiableContactMethod("+15551234567", verified = true))
        coEvery { contactController.unlink(any()) } returns Result.success(Unit)
        actions().unlinkPhone()
        coVerify(exactly = 1) { contactController.unlink(ContactMethod.Phone("+15551234567")) }
        assertEquals(BottomBarMessageType.SUCCESS, last().type)
        assertEquals(resources.getString(R.string.prompt_title_phoneUnlinked), last().title)
    }

    @Test
    fun `a failed phone unlink shows the error`() = runTest {
        profile(phone = VerifiableContactMethod("+15551234567", verified = true))
        coEvery { contactController.unlink(any()) } returns Result.failure(IllegalStateException("offline"))
        actions().unlinkPhone()
        assertEquals(BottomBarMessageType.ERROR, last().type)
        assertEquals(resources.getString(R.string.error_title_failedToUnlinkPhone), last().title)
    }

    @Test
    fun `an unverified phone or a missing profile makes no call`() = runTest {
        profile(phone = VerifiableContactMethod("+15551234567", verified = false))
        actions().unlinkPhone()
        every { userManager.profile } returns null
        actions().unlinkPhone()
        actions().unlinkEmail()
        coVerify(exactly = 0) { contactController.unlink(any()) }
        verify(exactly = 0) { contactController.removeLocalUnverified(any()) }
        assertTrue(BottomBarManager.messages.value.isEmpty())
    }
}
