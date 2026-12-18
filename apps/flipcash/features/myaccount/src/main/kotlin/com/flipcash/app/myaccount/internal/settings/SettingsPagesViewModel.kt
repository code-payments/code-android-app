package com.flipcash.app.myaccount.internal.settings

import androidx.annotation.StringRes
import androidx.lifecycle.viewModelScope
import com.flipcash.app.appsettings.AppSettingValue
import com.flipcash.app.appsettings.AppSettingsCoordinator
import com.flipcash.app.auth.AuthManager
import com.flipcash.app.blocklist.BlocklistCoordinator
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.CurrencyShortcut
import com.flipcash.app.core.links.EXTERNAL_LINK_CONFIRMATION_ENABLED
import com.flipcash.app.core.links.TrustedWebsites
import com.flipcash.app.featureflags.BetaFeature
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.FeatureFlagController
import com.flipcash.app.userflags.UserFlagsCoordinator
import com.flipcash.libs.coroutines.DispatcherProvider
import com.flipcash.services.controllers.ContactVerificationController
import com.flipcash.services.models.VerifiableContactMethod
import com.flipcash.services.user.UserManager
import com.flipcash.core.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.util.resources.ResourceHelper
import com.getcode.view.BaseViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject

/** Backs the Account, Privacy and Advanced pages; each page reads only the rows it draws. */
@HiltViewModel
internal class SettingsPagesViewModel @Inject constructor(
    private val appSettings: AppSettingsCoordinator,
    private val featureFlags: FeatureFlagController,
    userFlags: UserFlagsCoordinator,
    trustedWebsites: TrustedWebsites,
    userManager: UserManager,
    contactController: ContactVerificationController,
    private val resources: ResourceHelper,
    authManager: AuthManager,
    blocklist: BlocklistCoordinator,
    dispatchers: DispatcherProvider,
) : BaseViewModel<SettingsPagesViewModel.State, SettingsPagesViewModel.Event>(
    initialState = State(),
    updateStateForEvent = updateStateForEvent,
    defaultDispatcher = dispatchers.Default,
) {
    internal data class State(
        val biometricsRequired: Boolean = false,
        val biometricsSupported: Boolean = true,
        val biometricsAvailable: Boolean = true,
        @StringRes val biometricsDescription: Int? = null,
        // Gated rows stay out until the real gates load, so they never flash in.
        val gates: SettingsGates = SettingsGates(),
        val flags: List<BetaFeature> = emptyList(),
        val email: VerifiableContactMethod? = null,
        val phone: VerifiableContactMethod? = null,
        /** Null until a count source loads; the row then shows no count (D44). */
        val blockedCount: Int? = null,
        val trustedCount: Int? = null,
        val externalLinkConfirmationEnabled: Boolean = EXTERNAL_LINK_CONFIRMATION_ENABLED,
    ) {
        val chatCashBillEnabled: Boolean
            get() = flags.find { it.flag.key == FeatureFlag.ChatCashBill.key }?.enabled
                ?: FeatureFlag.ChatCashBill.defaultEnabled

        val accountGroups: List<SettingsPageGroup>
            get() = SettingsPageRows.account(biometricsSupported, gates)
        val privacyGroups: List<SettingsPageGroup>
            get() = SettingsPageRows.privacy(externalLinkConfirmationEnabled)
        val advancedGroups: List<SettingsPageGroup>
            get() = SettingsPageRows.advanced(gates, flags)

        /** Unlink Email acts on any email, verified or not; Unlink Phone only on a verified phone. */
        val canUnlinkEmail: Boolean get() = email != null
        val canUnlinkPhone: Boolean get() = phone?.verified == true

        fun shows(row: SettingsPageRow): Boolean =
            (accountGroups + privacyGroups + advancedGroups).any { row in it.rows }

        fun isEnabled(flag: FeatureFlag<*>): Boolean =
            flags.find { it.flag.key == flag.key }?.enabled == true
    }

    internal sealed interface Event {
        data class OnGatesUpdated(val gates: SettingsGates) : Event
        data class OnFeatureFlagsUpdated(val flags: List<BetaFeature>) : Event
        data class OnBiometricsSettingChanged(
            val required: Boolean,
            val supported: Boolean,
            val available: Boolean,
            @StringRes val description: Int? = null,
        ) : Event
        data class OnContactsUpdated(
            val email: VerifiableContactMethod?,
            val phone: VerifiableContactMethod?,
        ) : Event
        data class OnTrustedCountUpdated(val count: Int) : Event
        /** Null while counting or after a failure; the complete total otherwise (D44). */
        data class OnBlockedCountUpdated(val count: Int?) : Event
        /** The Privacy page resumed; recount Blocked People. Only Privacy sends it. */
        data object OnPrivacyResumed : Event

        /** Dispatched only after the screen's biometric prompt succeeds. */
        data object OnBiometricsToggled : Event
        data class OnFlagToggled(val flag: FeatureFlag<*>, val enabled: Boolean) : Event

        /** A row that opens a screen was tapped; the screen opens only if the row is still shown. */
        data class OnRowOpened(val row: SettingsPageRow) : Event
        data class OpenScreen(val screen: AppRoute) : Event
        /** Opens the Appearance tray over the page; it pushes no screen. */
        data object OpenAppearance : Event
        data object OnAccessKeyClicked : Event
        data object OnViewAccessKey : Event
        data object OnLogOutClicked : Event
        data object OnLoggedOutCompletely : Event
        data object OnDeleteAccountClicked : Event
        data object OnAccountDeleted : Event
        data object OnUnlinkEmailClicked : Event
        data object OnUnlinkPhoneClicked : Event
    }

    internal val exitActions = AccountExitActions(
        authManager = authManager,
        resources = resources,
        scope = viewModelScope,
        onLoggedOut = { dispatchEvent(Event.OnLoggedOutCompletely) },
        onAccountDeleted = { dispatchEvent(Event.OnAccountDeleted) },
    )

    private val unlinkActions = ContactUnlinkActions(
        userManager = userManager,
        contactController = contactController,
        resources = resources,
        scope = viewModelScope,
    )

    private val blockedPeopleCount = BlockedPeopleCount(
        scope = viewModelScope,
        counts = blocklist::observeBlockedCount,
        onCount = { dispatchEvent(Event.OnBlockedCountUpdated(it)) },
    )

    init {
        eventFlow
            .filterIsInstance<Event.OnPrivacyResumed>()
            .onEach { blockedPeopleCount.restart() }
            .launchIn(viewModelScope)

        combine(
            featureFlags.observeOverride(),
            userFlags.resolvedFlags.map { it.isStaff.effectiveValue },
        ) { override, isStaff -> Event.OnGatesUpdated(SettingsGates(isStaff = isStaff, betaOverride = override)) }
            .onEach { dispatchEvent(it) }
            .launchIn(viewModelScope)

        featureFlags.observe()
            .onEach { dispatchEvent(Event.OnFeatureFlagsUpdated(it)) }
            .launchIn(viewModelScope)

        appSettings.settings()
            .map { items -> items.find { it.setting.type == AppSettingValue.BiometricsRequired } }
            .onEach { item ->
                item ?: return@onEach
                dispatchEvent(
                    Event.OnBiometricsSettingChanged(
                        required = item.setting.enabled,
                        supported = item.visible,
                        available = item.available,
                        description = item.description,
                    )
                )
            }.launchIn(viewModelScope)

        userManager.state
            .map { it.userProfile }
            .onEach { dispatchEvent(Event.OnContactsUpdated(email = it?.email, phone = it?.phoneNumber)) }
            .launchIn(viewModelScope)

        trustedWebsites.websites
            .onEach { dispatchEvent(Event.OnTrustedCountUpdated(it.size)) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnBiometricsToggled>()
            .onEach {
                appSettings.update(AppSettingValue.BiometricsRequired, !stateFlow.value.biometricsRequired)
            }.launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnFlagToggled>()
            .onEach { featureFlags.set(it.flag, it.enabled) }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnRowOpened>()
            .onEach { event -> routeFor(event.row, stateFlow.value)?.let { dispatchEvent(Event.OpenScreen(it)) } }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnAccessKeyClicked>()
            .onEach {
                BottomBarManager.showAlert(
                    title = resources.getString(R.string.prompt_title_viewAccessKey),
                    message = resources.getString(R.string.prompt_description_viewAccessKey),
                    showScrim = true,
                    showCancel = true,
                    actions = listOf(
                        BottomBarAction(resources.getString(R.string.action_viewAccessKey)) {
                            dispatchEvent(Event.OnViewAccessKey)
                        },
                    ),
                )
            }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnLogOutClicked>()
            .onEach { exitActions.confirmLogOut() }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnDeleteAccountClicked>()
            .onEach { exitActions.confirmDeleteAccount() }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnUnlinkEmailClicked>()
            .onEach { if (stateFlow.value.canUnlinkEmail) unlinkActions.confirmUnlinkEmail() }
            .launchIn(viewModelScope)

        eventFlow
            .filterIsInstance<Event.OnUnlinkPhoneClicked>()
            .onEach { if (stateFlow.value.canUnlinkPhone) unlinkActions.confirmUnlinkPhone() }
            .launchIn(viewModelScope)
    }

    internal companion object {
        /**
         * The screen a row tap opens, or null when [state] no longer shows the row: a tap queued
         * before a relock must not open a screen the gates now hide.
         */
        fun routeFor(row: SettingsPageRow, state: State): AppRoute? =
            destination(row)?.takeIf { state.shows(row) }

        /** Where a row tap goes when the row opens a screen; null for toggles and trays. */
        fun destination(row: SettingsPageRow): AppRoute? = when (row) {
            SettingsPageRow.AccountInfo -> AppRoute.Menu.UserProfile
            SettingsPageRow.SwitchAccounts -> AppRoute.Menu.AccountSelection
            SettingsPageRow.BlockedPeople -> AppRoute.Menu.Blocklist
            SettingsPageRow.TrustedWebsites -> AppRoute.Menu.TrustedWebsites
            SettingsPageRow.ApplicationLogs -> AppRoute.Menu.DeviceLogs
            SettingsPageRow.LinkDesktop -> AppRoute.Menu.LinkDesktop
            SettingsPageRow.CreateCurrency -> CurrencyShortcut.CreateCurrency.route
            SettingsPageRow.CurrencyLeaderboard -> CurrencyShortcut.Leaderboard.route
            // Labs holds the flag list and, behind staff with the override, the Contracts section.
            SettingsPageRow.DeveloperFlags, SettingsPageRow.Contracts -> AppRoute.Menu.Lab()
            else -> null
        }

        val updateStateForEvent: (Event) -> ((State) -> State) = { event ->
            when (event) {
                is Event.OnGatesUpdated -> { state -> state.copy(gates = event.gates) }
                is Event.OnFeatureFlagsUpdated -> { state -> state.copy(flags = event.flags) }
                is Event.OnBiometricsSettingChanged -> { state ->
                    state.copy(
                        biometricsRequired = event.required,
                        biometricsSupported = event.supported,
                        biometricsAvailable = event.available,
                        biometricsDescription = event.description,
                    )
                }
                is Event.OnContactsUpdated -> { state -> state.copy(email = event.email, phone = event.phone) }
                is Event.OnTrustedCountUpdated -> { state -> state.copy(trustedCount = event.count) }
                is Event.OnBlockedCountUpdated -> { state -> state.copy(blockedCount = event.count) }
                Event.OnPrivacyResumed,
                Event.OnBiometricsToggled,
                is Event.OnFlagToggled,
                is Event.OnRowOpened,
                is Event.OpenScreen,
                Event.OpenAppearance,
                Event.OnAccessKeyClicked,
                Event.OnViewAccessKey,
                Event.OnLogOutClicked,
                Event.OnLoggedOutCompletely,
                Event.OnDeleteAccountClicked,
                Event.OnAccountDeleted,
                Event.OnUnlinkEmailClicked,
                Event.OnUnlinkPhoneClicked -> { state -> state }
            }
        }
    }
}
