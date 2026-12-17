package com.flipcash.app.myaccount.internal.settings

import com.flipcash.core.R
import com.flipcash.services.controllers.ContactVerificationController
import com.flipcash.services.models.ContactMethod
import com.flipcash.services.user.UserManager
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Unlink Email and Unlink Phone, as the Developer group on Advanced runs them: a confirmation tray,
 * then the shipped unlink and its result tray. Unlink Email takes the drawn wording (D31); Unlink
 * Phone keeps its shipped words.
 */
internal class ContactUnlinkActions(
    private val userManager: UserManager,
    private val contactController: ContactVerificationController,
    private val resources: ResourceHelper,
    private val scope: CoroutineScope,
    private val dismissDelay: Duration = 150.milliseconds,
) {
    fun confirmUnlinkEmail() {
        BottomBarManager.showAlert(
            title = resources.getString(R.string.prompt_title_unlinkEmailConfirm),
            message = resources.getString(R.string.prompt_description_unlinkEmailConfirm),
            actions = listOf(
                BottomBarAction(resources.getString(R.string.action_unlinkEmail)) {
                    scope.launch {
                        delay(dismissDelay)
                        unlinkEmail()
                    }
                },
            ),
            showCancel = true,
        )
    }

    fun confirmUnlinkPhone() {
        BottomBarManager.showAlert(
            title = resources.getString(R.string.prompt_title_unlinkPhone),
            message = resources.getString(R.string.prompt_description_unlinkPhone),
            actions = listOf(
                BottomBarAction(resources.getString(R.string.action_unlinkPhone)) {
                    scope.launch {
                        delay(dismissDelay)
                        unlinkPhone()
                    }
                },
            ),
            showCancel = true,
        )
    }

    suspend fun unlinkPhone() {
        val phone = userManager.profile?.verifiedPhoneNumber ?: return
        contactController.unlink(ContactMethod.Phone(phone))
            .onFailure {
                BottomBarManager.showError(
                    title = resources.getString(R.string.error_title_failedToUnlinkPhone),
                    message = resources.getString(R.string.error_description_failedToUnlinkPhone),
                )
            }.onSuccess {
                BottomBarManager.showSuccess(
                    title = resources.getString(R.string.prompt_title_phoneUnlinked),
                    message = resources.getString(R.string.prompt_description_phoneUnlinked),
                )
            }
    }

    suspend fun unlinkEmail() {
        val (email, isVerified) = userManager.profile?.email ?: return
        if (!isVerified) {
            contactController.removeLocalUnverified(ContactMethod.Email(email))
            BottomBarManager.showSuccess(
                title = resources.getString(R.string.prompt_title_emailUnlinked),
                message = resources.getString(R.string.prompt_description_emailUnlinked),
            )
            return
        }

        contactController.unlink(ContactMethod.Email(email))
            .onFailure {
                BottomBarManager.showError(
                    title = resources.getString(R.string.error_title_failedToUnlinkEmail),
                    message = resources.getString(R.string.error_description_failedToUnlinkEmail),
                )
            }.onSuccess {
                BottomBarManager.showSuccess(
                    title = resources.getString(R.string.prompt_title_emailUnlinked),
                    message = resources.getString(R.string.prompt_description_emailUnlinked),
                )
            }
    }
}
