package com.flipcash.app.myaccount.internal.settings

import androidx.annotation.StringRes
import com.flipcash.app.core.links.EXTERNAL_LINK_CONFIRMATION_ENABLED
import com.flipcash.app.featureflags.BetaFeature
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.isShownInLabs

/** One row on the Account, Privacy or Advanced page. Each keeps the gate it shipped with. */
internal sealed interface SettingsPageRow {
    data object AccessKey : SettingsPageRow
    data object RequireBiometrics : SettingsPageRow
    data object AccountInfo : SettingsPageRow
    data object SwitchAccounts : SettingsPageRow
    data object LogOut : SettingsPageRow
    data object DeleteAccount : SettingsPageRow

    data object BlockedPeople : SettingsPageRow
    data object TrustedWebsites : SettingsPageRow

    data object ChatCashBill : SettingsPageRow
    /** A shipped beta toggle other than Chat Cash Bill, listed inline on Advanced (D26). */
    data class BetaToggle(val flag: FeatureFlag<*>) : SettingsPageRow
    data object Appearance : SettingsPageRow
    data object ApplicationLogs : SettingsPageRow
    data object LinkDesktop : SettingsPageRow
    data object CreateCurrency : SettingsPageRow
    data object CurrencyLeaderboard : SettingsPageRow

    data object DeveloperFlags : SettingsPageRow
    data object Contracts : SettingsPageRow
    data object UnlinkEmail : SettingsPageRow
    data object UnlinkPhone : SettingsPageRow
}

/** A run of rows; [title] heads it when set. Pages render groups in order and drop empty ones. */
internal data class SettingsPageGroup(
    @StringRes val title: Int? = null,
    val rows: List<SettingsPageRow>,
)

/**
 * Who may see the gated rows. On Android every beta gate is staff or the Beta Override, except
 * Contracts, which Labs shows only to staff with the override on, and Developer Flags, which is
 * tied to the override alone: staff and debug builds do not qualify without it (R10, D46).
 */
internal data class SettingsGates(
    val isStaff: Boolean = false,
    val betaOverride: Boolean = false,
) {
    val betaUnlocked: Boolean get() = isStaff || betaOverride
    val contractsVisible: Boolean get() = isStaff && betaOverride
    val developerFlagsVisible: Boolean get() = betaOverride
}

internal object SettingsPageRows {

    /** Access Key, Require Biometrics, then the gated Account Info and Switch Accounts; exits apart. */
    fun account(
        biometricsSupported: Boolean,
        gates: SettingsGates,
    ): List<SettingsPageGroup> = listOf(
        SettingsPageGroup(
            rows = buildList {
                add(SettingsPageRow.AccessKey)
                if (biometricsSupported) add(SettingsPageRow.RequireBiometrics)
                if (gates.betaUnlocked) {
                    add(SettingsPageRow.AccountInfo)
                    add(SettingsPageRow.SwitchAccounts)
                }
            },
        ),
        SettingsPageGroup(rows = listOf(SettingsPageRow.LogOut, SettingsPageRow.DeleteAccount)),
    )

    /** Blocked People, and Trusted Websites only while external-link confirmation ships (D27). */
    fun privacy(
        externalLinkConfirmationEnabled: Boolean = EXTERNAL_LINK_CONFIRMATION_ENABLED,
    ): List<SettingsPageGroup> = listOf(
        SettingsPageGroup(
            rows = buildList {
                add(SettingsPageRow.BlockedPeople)
                if (externalLinkConfirmationEnabled) add(SettingsPageRow.TrustedWebsites)
            },
        ),
    )

    /**
     * Chat Cash Bill and the other toggles Labs shows this account without the override, then
     * Appearance, Application Logs and the flag-gated rows. In the Developer group, Developer Flags
     * needs the override, Contracts staff with the override, and the unlink rows the beta gate.
     */
    fun advanced(
        gates: SettingsGates,
        flags: List<BetaFeature>,
    ): List<SettingsPageGroup> {
        fun enabled(flag: FeatureFlag<*>) = flags.find { it.flag.key == flag.key }?.enabled == true

        val toggles = flags
            .map { it.flag }
            .filter { it != FeatureFlag.ChatCashBill && !it.isOptionFlag }
            .filter { it.isShownInLabs(showAllFlags = false, isStaff = gates.isStaff, onboarding = false) }
            .map { SettingsPageRow.BetaToggle(it) }

        val general = SettingsPageGroup(
            rows = buildList {
                add(SettingsPageRow.ChatCashBill)
                addAll(toggles)
                add(SettingsPageRow.Appearance)
                add(SettingsPageRow.ApplicationLogs)
                if (enabled(FeatureFlag.LinkDesktop)) add(SettingsPageRow.LinkDesktop)
                if (enabled(FeatureFlag.CurrencySettingsRows)) {
                    add(SettingsPageRow.CreateCurrency)
                    add(SettingsPageRow.CurrencyLeaderboard)
                }
            },
        )

        val developer = SettingsPageGroup(
            title = com.flipcash.core.R.string.title_settingsSectionDeveloper,
            rows = buildList {
                if (gates.developerFlagsVisible) add(SettingsPageRow.DeveloperFlags)
                if (gates.contractsVisible) add(SettingsPageRow.Contracts)
                if (gates.betaUnlocked) {
                    add(SettingsPageRow.UnlinkEmail)
                    add(SettingsPageRow.UnlinkPhone)
                }
            },
        )

        return listOf(general, developer).filter { it.rows.isNotEmpty() }
    }
}
