package com.flipcash.app.myaccount.internal.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.featureflags.FeatureFlag
import com.flipcash.app.featureflags.title
import com.flipcash.app.myaccount.internal.appearance.AppearanceTray
import com.flipcash.core.R
import com.flipcash.shared.common.ui.settings.ListRowCount
import com.getcode.libs.biometrics.Biometrics
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.BetaIndicator
import com.getcode.ui.components.ListRow
import com.getcode.ui.components.ListRowDefaults
import com.getcode.ui.components.ListRowTone
import com.getcode.ui.components.ListSectionTitle
import com.getcode.ui.components.TopScrollEdge
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.theme.ScaffoldBarPlacement
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/** Space between two untitled groups on a page, such as Account's exits below its other rows. */
private val GroupGap = 24.dp

/** Which page of the settings category routes to draw. */
internal enum class SettingsPage { Account, Privacy, Advanced }

/**
 * One settings category page: a start-aligned title over the page's rows, which scroll under the
 * bar and blur into it. Trays open over the page, and exits go back to onboarding.
 */
@Composable
internal fun SettingsCategoryPage(page: SettingsPage) {
    val navigator = LocalCodeNavigator.current
    val viewModel = hiltViewModel<SettingsPagesViewModel>()
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()

    val listState = rememberLazyListState()
    val hazeState = rememberHazeState()
    var showAppearance by rememberSaveable { mutableStateOf(false) }

    val title = when (page) {
        SettingsPage.Account -> R.string.title_settingsSectionAccount
        SettingsPage.Privacy -> R.string.title_settingsSectionPrivacy
        SettingsPage.Advanced -> R.string.title_advancedFeatures
    }

    Box(modifier = Modifier.fillMaxSize()) {
        CodeScaffold(
            barPlacement = ScaffoldBarPlacement.Overlay,
            topBar = {
                AppBarWithTitle(
                    title = { AppBarDefaults.Title(text = stringResource(title)) },
                    titleAlignment = Alignment.Start,
                    leftIcon = { AppBarDefaults.UpNavigation { navigator.pop() } },
                )
            },
        ) { barPadding ->
            val topPadding = barPadding.calculateTopPadding()
            Box(modifier = Modifier.fillMaxSize()) {
                SettingsPageContent(
                    state = state,
                    groups = when (page) {
                        SettingsPage.Account -> state.accountGroups
                        SettingsPage.Privacy -> state.privacyGroups
                        SettingsPage.Advanced -> state.advancedGroups
                    },
                    dispatch = viewModel::dispatchEvent,
                    listState = listState,
                    topPadding = topPadding,
                    modifier = Modifier.hazeSource(hazeState),
                )
                TopScrollEdge(hazeState = hazeState, listState = listState, height = topPadding)
            }
        }

        if (showAppearance) {
            AppearanceTray(onDismiss = { showAppearance = false })
        }
    }

    if (page == SettingsPage.Privacy) {
        // Only Privacy shows the count, so only Privacy pages the blocklist.
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            viewModel.dispatchEvent(SettingsPagesViewModel.Event.OnPrivacyResumed)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    SettingsPagesViewModel.Event.OpenAppearance -> showAppearance = true
                    is SettingsPagesViewModel.Event.OpenScreen -> navigator.push(event.screen)
                    SettingsPagesViewModel.Event.OnViewAccessKey -> navigator.push(AppRoute.Menu.BackupKey)
                    SettingsPagesViewModel.Event.OnLoggedOutCompletely,
                    SettingsPagesViewModel.Event.OnAccountDeleted -> {
                        navigator.hide()
                        navigator.replaceAll(AppRoute.OnboardingFlow())
                    }
                    else -> Unit
                }
            }
            .launchIn(this)
    }
}

@Composable
internal fun SettingsPageContent(
    state: SettingsPagesViewModel.State,
    groups: List<SettingsPageGroup>,
    dispatch: (SettingsPagesViewModel.Event) -> Unit,
    listState: LazyListState,
    topPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val toggleBiometrics = {
        if (state.biometricsAvailable) {
            scope.launch {
                Biometrics.prompt(context, delay = 300)
                    .onSuccess { dispatch(SettingsPagesViewModel.Event.OnBiometricsToggled) }
            }
        }
        Unit
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(
            top = topPadding,
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
    ) {
        groups.forEachIndexed { groupIndex, group ->
            when {
                group.title != null -> item(key = "title_${group.title}", contentType = "header") {
                    ListSectionTitle(stringResource(group.title))
                }
                groupIndex > 0 -> item(key = "gap_$groupIndex", contentType = "gap") {
                    Spacer(Modifier.height(GroupGap))
                }
            }
            itemsIndexed(group.rows, key = { _, row -> row.toString() }, contentType = { _, _ -> "row" }) { index, row ->
                SettingsPageRowItem(
                    row = row,
                    state = state,
                    showDivider = index != group.rows.lastIndex,
                    onBiometricsToggle = toggleBiometrics,
                    dispatch = dispatch,
                )
            }
        }
    }
}

@Composable
private fun SettingsPageRowItem(
    row: SettingsPageRow,
    state: SettingsPagesViewModel.State,
    showDivider: Boolean,
    onBiometricsToggle: () -> Unit,
    dispatch: (SettingsPagesViewModel.Event) -> Unit,
) {
    val open: () -> Unit = {
        if (SettingsPagesViewModel.destination(row) != null) dispatch(SettingsPagesViewModel.Event.OnRowOpened(row))
    }
    when (row) {
        SettingsPageRow.AccessKey -> NavRow(
            title = stringResource(R.string.title_accessKey),
            showDivider = showDivider,
            onClick = { dispatch(SettingsPagesViewModel.Event.OnAccessKeyClicked) },
        )
        SettingsPageRow.RequireBiometrics -> ListRow(
            title = stringResource(R.string.title_requireBiometrics),
            subtitle = state.biometricsDescription?.let { stringResource(it) },
            subtitleMaxLines = Int.MAX_VALUE,
            enabled = state.biometricsAvailable,
            showDivider = showDivider,
            toggled = state.biometricsRequired,
            onClick = onBiometricsToggle,
            trailing = {
                ListRowDefaults.Toggle(checked = state.biometricsRequired, enabled = state.biometricsAvailable)
            },
        )
        SettingsPageRow.AccountInfo -> NavRow(
            title = stringResource(R.string.title_sectionAccountInfo),
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.SwitchAccounts -> NavRow(
            title = stringResource(R.string.title_switchAccounts),
            showDivider = showDivider,
            beta = true,
            onClick = open,
        )
        SettingsPageRow.LogOut -> ListRow(
            title = stringResource(R.string.action_logout),
            showDivider = showDivider,
            onClick = { dispatch(SettingsPagesViewModel.Event.OnLogOutClicked) },
        )
        SettingsPageRow.DeleteAccount -> ListRow(
            title = stringResource(R.string.action_deleteAccount),
            tone = ListRowTone.Destructive,
            showDivider = showDivider,
            onClick = { dispatch(SettingsPagesViewModel.Event.OnDeleteAccountClicked) },
        )
        SettingsPageRow.BlockedPeople -> NavRow(
            title = stringResource(R.string.title_blockedPeople),
            count = state.blockedCount,
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.TrustedWebsites -> NavRow(
            title = stringResource(R.string.title_trustedWebsites),
            count = state.trustedCount,
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.ChatCashBill -> ToggleRow(
            title = FeatureFlag.ChatCashBill.title,
            subtitle = stringResource(R.string.description_chatCashBillSetting),
            checked = state.chatCashBillEnabled,
            showDivider = showDivider,
            onToggle = {
                dispatch(SettingsPagesViewModel.Event.OnFlagToggled(FeatureFlag.ChatCashBill, it))
            },
        )
        is SettingsPageRow.BetaToggle -> ToggleRow(
            title = row.flag.title,
            subtitle = null,
            checked = state.isEnabled(row.flag),
            showDivider = showDivider,
            onToggle = { dispatch(SettingsPagesViewModel.Event.OnFlagToggled(row.flag, it)) },
        )
        SettingsPageRow.Appearance -> NavRow(
            title = stringResource(R.string.title_appearance),
            showDivider = showDivider,
            onClick = { dispatch(SettingsPagesViewModel.Event.OpenAppearance) },
        )
        SettingsPageRow.ApplicationLogs -> NavRow(
            title = stringResource(R.string.title_deviceLogs),
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.LinkDesktop -> NavRow(
            title = "Link a Desktop",
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.CreateCurrency -> NavRow(
            title = stringResource(R.string.action_createYourOwnCurrency),
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.CurrencyLeaderboard -> NavRow(
            title = stringResource(R.string.action_currencyLeaderboard),
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.DeveloperFlags -> NavRow(
            title = stringResource(R.string.title_developerFlags),
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.Contracts -> NavRow(
            title = stringResource(R.string.title_settingsSectionContracts),
            showDivider = showDivider,
            onClick = open,
        )
        SettingsPageRow.UnlinkEmail -> ListRow(
            title = stringResource(R.string.action_unlinkEmail),
            enabled = state.canUnlinkEmail,
            showDivider = showDivider,
            onClick = { dispatch(SettingsPagesViewModel.Event.OnUnlinkEmailClicked) },
        )
        SettingsPageRow.UnlinkPhone -> ListRow(
            title = stringResource(R.string.action_unlinkPhone),
            enabled = state.canUnlinkPhone,
            showDivider = showDivider,
            onClick = { dispatch(SettingsPagesViewModel.Event.OnUnlinkPhoneClicked) },
        )
    }
}

/** A row that opens something: optional count, optional Beta badge, then the chevron. */
@Composable
private fun NavRow(
    title: String,
    showDivider: Boolean,
    onClick: () -> Unit,
    count: Int? = null,
    beta: Boolean = false,
) {
    ListRow(
        title = title,
        showDivider = showDivider,
        onClick = onClick,
        trailing = {
            if (beta) BetaIndicator()
            // No count until it loads, so a stale or zero placeholder never shows (D44).
            if (count != null) ListRowCount(count)
            ListRowDefaults.Chevron()
        },
    )
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    showDivider: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    ListRow(
        title = title,
        subtitle = subtitle,
        subtitleMaxLines = Int.MAX_VALUE,
        showDivider = showDivider,
        toggled = checked,
        onClick = { onToggle(!checked) },
        trailing = { ListRowDefaults.Toggle(checked = checked) },
    )
}
