package com.flipcash.app.featureflags

import com.flipcash.app.featureflags.model.AppearanceOverride
import com.flipcash.app.featureflags.model.BackgroundResetTimeout
import com.flipcash.app.ksp.annotations.FeatureFlagMarker
import com.flipcash.shared.flags.BuildConfig

enum class FeatureTrack {
    /** Visible to all users including production. */
    Production,
    Alpha,
    Beta,
    /** Only visible on internal builds (or with beta override). */
    Internal,
}

data class FlagOption(val key: String, val label: String, val isDisabled: Boolean = false)
sealed interface FeatureFlag<T: Any> {
    val key: String
    val default: T
    val launched: Boolean
    val visible: Boolean
    val persistLogOut: Boolean
    val minTrack: FeatureTrack get() = FeatureTrack.Internal
    val onboarding: Boolean get() = false
    /**
     * Labs lists this flag to staff even without the beta override, which otherwise hides every flag
     * below [FeatureTrack.Production]. For staff-only UI that staff turn on for themselves.
     */
    val staffVisible: Boolean get() = false
    /**
     * A check-on-a-device switch that must not exist in a release build: the beta override is
     * reachable there, and these flags change what the account sees or stores. A release build lists
     * none of them and always reads [default].
     */
    val debugOnly: Boolean get() = false
    val options: List<FlagOption> get() = emptyList()
    val defaultOption: String
        get() = if (default is Enum<*>) (default as Enum<*>).name else ""
    val defaultEnabled: Boolean
        get() = if (isOptionFlag) {
            options.find { it.key == defaultOption }?.isDisabled != true
        } else {
            default as Boolean
        }
    val isOptionFlag: Boolean get() = options.isNotEmpty()

    @FeatureFlagMarker
    data object VibrateOnScan: FeatureFlag<Boolean> {
        override val key: String = "scan_debug_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible = true
        override val persistLogOut: Boolean = false
    }

    @FeatureFlagMarker
    data object TransactionDetails: FeatureFlag<Boolean> {
        override val key: String = "transaction_details_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
    }

    @FeatureFlagMarker
    data object CoinbaseOnRampSandbox: FeatureFlag<Boolean> {
        override val key: String = "coinbase_onramp_sandbox_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
    }

    @FeatureFlagMarker
    data object BillTextures : FeatureFlag<Boolean> {
        override val key: String = "bill_textures_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
    }

    @FeatureFlagMarker
    data object BackgroundReset : FeatureFlag<BackgroundResetTimeout> {
        override val key: String = "idle_reset"
        override val default = BackgroundResetTimeout.FiveMinutes
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
        override val options: List<FlagOption> = BackgroundResetTimeout.entries
            .map { FlagOption(it.name, it.label, isDisabled = it.duration == null) }
    }

    @FeatureFlagMarker
    data object ShowNetworkState: FeatureFlag<Boolean> {
        override val key: String = "show_network_state_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
    }

    /** Settings > Link a Desktop: hands this account's seed to a desktop over the LAN. */
    @FeatureFlagMarker
    data object LinkDesktop: FeatureFlag<Boolean> {
        override val key: String = "link_desktop_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
    }

    /** Shows the received bill over the open chat when someone sends this account cash in it. */
    @FeatureFlagMarker
    data object ChatCashBill: FeatureFlag<Boolean> {
        override val key: String = "chat_cash_bill"
        override val default: Boolean = true
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
        override val minTrack: FeatureTrack = FeatureTrack.Production
    }

    /**
     * Puts the Groups and Money tab bar at the screen's leading edge instead of centring it, under
     * the same staff or beta override gate.
     */
    @FeatureFlagMarker
    data object LeftAlignedTabBar: FeatureFlag<Boolean> {
        override val key: String = "left_aligned_tab_bar_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
        override val staffVisible: Boolean = true
    }

    /**
     * Runs the "Notifications are off" card on 3 minute and 7 minute waits instead of 3 and 7 days,
     * so it can be checked on a device in one sitting.
     */
    @FeatureFlagMarker
    data object NotificationsCardTestCadence: FeatureFlag<Boolean> {
        override val key: String = "notifications_card_test_cadence"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
        override val minTrack: FeatureTrack = FeatureTrack.Beta
        override val debugOnly: Boolean = true
    }

    /**
     * Makes the Access Key prompt's save to Photos fail, so the save-error path can be checked on a
     * device without breaking MediaStore.
     */
    @FeatureFlagMarker
    data object ForceAccessKeySaveFailure: FeatureFlag<Boolean> {
        override val key: String = "force_access_key_save_failure"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
        override val debugOnly: Boolean = true
        override val minTrack: FeatureTrack = FeatureTrack.Beta
    }

    /**
     * Counts the account as funded for the Access Key backup prompt. A fresh test account can't be
     * funded on an emulator, so this lets the prompt's screens be checked there; the backed-up
     * record still decides whether the prompt shows.
     */
    @FeatureFlagMarker
    data object TreatAccessKeyBackupAsFunded: FeatureFlag<Boolean> {
        override val key: String = "treat_access_key_backup_as_funded"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
        override val debugOnly: Boolean = true
        override val minTrack: FeatureTrack = FeatureTrack.Beta
    }

    /**
     * Settings > Currencies: Create Your Own Currency and Currency Leaderboard as rows. Both
     * otherwise open only from the tiles on the Currencies screen.
     */
    @FeatureFlagMarker
    data object CurrencySettingsRows: FeatureFlag<Boolean> {
        override val key: String = "currency_settings_rows_enabled"
        override val default: Boolean = false
        override val launched: Boolean = false
        override val visible: Boolean = true
        override val persistLogOut: Boolean = false
    }

    /**
     * The appearance the app draws in: the system's (the default), light or dark. Debug builds only;
     * release builds never list it and follow the system. Kept through logout, as a device setting.
     */
    @FeatureFlagMarker
    data object Appearance : FeatureFlag<AppearanceOverride> {
        override val key: String = "appearance_override"
        override val default = AppearanceOverride.System
        override val launched: Boolean = false
        override val visible: Boolean = BuildConfig.DEBUG
        override val persistLogOut: Boolean = true
        override val staffVisible: Boolean = true
        override val onboarding: Boolean = true
        override val options: List<FlagOption> = AppearanceOverride.entries
            .map { FlagOption(it.name, it.label) }
    }

    companion object {
        val entries: List<FeatureFlag<*>>
            get() = FeatureFlagEntries.entries

        val availableEntries: List<FeatureFlag<*>>
            get() = entries
                .filterNot { it.launched }
                .filter { it.visible }
    }
}

val FeatureFlag<*>.title: String
    get() = when (this) {
        FeatureFlag.VibrateOnScan -> "Vibrate on Scan"
        FeatureFlag.TransactionDetails -> "Transaction Details"
        FeatureFlag.CoinbaseOnRampSandbox -> "Coinbase Onramp Sandbox"
        FeatureFlag.BillTextures -> "Bill Textures"
        FeatureFlag.BackgroundReset -> "Background Reset"
        FeatureFlag.ShowNetworkState -> "Network Offline Indicator"
        FeatureFlag.LinkDesktop -> "Link a Desktop"
        FeatureFlag.ChatCashBill -> "Chat Cash Bill"
        FeatureFlag.LeftAlignedTabBar -> "Left-Aligned Tab Bar"
        FeatureFlag.NotificationsCardTestCadence -> "Notifications Card Test Cadence"
        FeatureFlag.ForceAccessKeySaveFailure -> "Force Access Key Save Failure"
        FeatureFlag.TreatAccessKeyBackupAsFunded -> "Treat Access Key Backup as Funded"
        FeatureFlag.CurrencySettingsRows -> "Currencies in Settings"
        FeatureFlag.Appearance -> "Appearance"
    }

val FeatureFlag<*>.message: String
    get() = when (this) {
        FeatureFlag.VibrateOnScan -> "When enabled, the device will vibrate once to indicate that the camera has registered the code on the bill"
        FeatureFlag.TransactionDetails -> "When enabled, you'll gain the ability to view details of each transaction from the balance screen"
        FeatureFlag.CoinbaseOnRampSandbox -> "When enabled, Coinbase onramp purchases will use the sandbox environment for testing"
        FeatureFlag.BillTextures -> "When enabled, you'll gain the ability to select textures for bills during currency creation"
        FeatureFlag.BackgroundReset -> "Automatically returns the app to the camera screen after a period of inactivity with the app in the background"
        FeatureFlag.ShowNetworkState -> "When enabled, you'll gain the ability to see the network state on the Scanner when offline"
        FeatureFlag.LinkDesktop -> "When enabled, Settings shows Link a Desktop, which sends this account to the Flipcash desktop app over your local network"
        FeatureFlag.ChatCashBill -> "Show the bill when someone sends you cash in the chat you have open."
        FeatureFlag.LeftAlignedTabBar -> "When enabled, puts the Groups and Money tab bar at the left edge instead of the centre."
        FeatureFlag.NotificationsCardTestCadence -> "When enabled, the Notifications are off card waits 3 minutes after notifications are first seen off and 7 minutes after each dismissal, instead of 3 days and 7 days."
        FeatureFlag.ForceAccessKeySaveFailure -> "When enabled, saving the Access Key to Photos from the backup prompt fails, so the save error can be checked."
        FeatureFlag.TreatAccessKeyBackupAsFunded -> "When enabled, the Access Key backup prompt counts this account as funded, so it can be checked without a balance."
        FeatureFlag.CurrencySettingsRows -> "When enabled, Settings lists Create Your Own Currency and Currency Leaderboard, which otherwise open only from the Currencies screen."
        FeatureFlag.Appearance -> "Debug builds only. Draws the app in the system's appearance, light or dark. Surfaces that stay dark, and colours not yet on theme slots, stay dark"
    }

/** Whether this flag exists in a build: [FeatureFlag.debugOnly] flags exist only in debug builds. */
fun FeatureFlag<*>.isOffered(isDebugBuild: Boolean): Boolean = !debugOnly || isDebugBuild

/**
 * Whether Labs lists this flag. [showAllFlags] is the beta override (Labs keeps it on until the
 * screen is left), which lists everything. Without it, Labs lists [FeatureTrack.Production] flags,
 * onboarding flags on the onboarding Labs, and [FeatureFlag.staffVisible] flags to staff.
 */
fun FeatureFlag<*>.isShownInLabs(showAllFlags: Boolean, isStaff: Boolean, onboarding: Boolean): Boolean =
    showAllFlags ||
        minTrack == FeatureTrack.Production ||
        (onboarding && this.onboarding) ||
        (isStaff && staffVisible)
