package com.flipcash.app.core.onboarding

import com.getcode.libs.parcelable.Parcelable
import com.getcode.navigation.NonDismissableRoute
import com.getcode.navigation.core.RedactedInLogs
import com.getcode.navigation.flow.FlowStep
import com.getcode.libs.parcelable.Parcelize
import kotlinx.serialization.Serializable

/**
 * Steps inside the Onboarding flow. Owned by [com.flipcash.app.core.AppRoute.OnboardingFlow]
 * and rendered inside a [com.getcode.navigation.flow.FlowHost].
 */
@Serializable
sealed interface OnboardingStep : FlowStep, Parcelable {
    @Parcelize
    @Serializable
    data class Start(val seed: String? = null, val fromDeeplink: Boolean = false) : OnboardingStep, RedactedInLogs {
        override val logName: String
            get() = "Start(seed=${seedForLog(seed)}, fromDeeplink=$fromDeeplink)"
    }

    @Parcelize
    @Serializable
    data object SeedInput : OnboardingStep

    @Parcelize
    @Serializable
    data object AccountSelection : OnboardingStep

    @Parcelize
    @Serializable
    data object AccessKey : OnboardingStep

    @Parcelize
    @Serializable
    data object AccessKeySavedLocation : OnboardingStep

    @Parcelize
    @Serializable
    data object Purchase : OnboardingStep

    /**
     * The Group Money onboarding's purchase, straight after Create for an account that must pay
     * to register. Leads to the phone and email steps instead of the name step.
     */
    @Parcelize
    @Serializable
    data object PurchaseThenVerification : OnboardingStep

    @Parcelize
    @Serializable
    data object ContactPermission : OnboardingStep

    @Parcelize
    @Serializable
    data object NotificationPermission : OnboardingStep

    @Parcelize
    @Serializable
    data class NotificationPermissionRationale(
        val permanentlyDenied: Boolean = false,
    ) : OnboardingStep, NonDismissableRoute
}

@Serializable
sealed interface OnboardingResult : Parcelable {
    @Parcelize
    @Serializable
    data object ProceedToVerification : OnboardingResult

    @Parcelize
    @Serializable
    data object LoggedIn : OnboardingResult

    @Parcelize
    @Serializable
    data object Completed : OnboardingResult
}

/** What a log line may say about a seed: whether one is there, never its value. */
internal fun seedForLog(seed: String?): String = if (seed == null) "null" else "<redacted>"
