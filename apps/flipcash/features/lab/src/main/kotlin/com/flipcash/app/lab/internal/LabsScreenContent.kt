package com.flipcash.app.lab.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContactMail
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Token
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.AppRoute
import com.flipcash.app.featureflags.isShownInLabs
import com.flipcash.app.featureflags.FlagOption
import com.flipcash.app.featureflags.LocalFeatureFlags
import com.flipcash.app.featureflags.message
import com.flipcash.app.featureflags.title
import com.flipcash.features.lab.BuildConfig
import com.flipcash.features.lab.R
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.ListRow
import com.getcode.ui.components.ListRowDefaults
import com.getcode.ui.components.ListRowIcon
import com.getcode.ui.components.ListRowMetrics
import com.getcode.ui.components.rowDivider
import com.getcode.ui.components.ListSectionTitle
import com.getcode.ui.core.verticalScrollStateGradient
import com.getcode.ui.theme.CodeSegmentedControl
import com.getcode.ui.utils.sheetResignmentBehavior

@Composable
internal fun LabsScreenContent(
    viewModel: LabsScreenViewModel,
    onboarding: Boolean = false,
    onShowTrays: () -> Unit = {},
) {
    val betaFlagsController = LocalFeatureFlags.current
    val allFlags by betaFlagsController.observe().collectAsStateWithLifecycle()
    val betaOverride by viewModel.betaOverride.collectAsStateWithLifecycle()
    val navigator = LocalCodeNavigator.current
    val isStaff by viewModel.isStaff.collectAsStateWithLifecycle()
    val coinbaseEnabled by viewModel.coinbaseEnabled.collectAsStateWithLifecycle()

    // Keep showing all flags even after toggling off override, until leaving the screen
    var showAllFlags by remember { mutableStateOf(betaOverride) }
    LaunchedEffect(betaOverride) {
        if (betaOverride) showAllFlags = true
    }

    val betaFlags = remember(allFlags, showAllFlags, onboarding, isStaff) {
        allFlags.filter { it.flag.isShownInLabs(showAllFlags = showAllFlags, isStaff = isStaff, onboarding = onboarding) }
    }

    val state = rememberLazyListState()
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .verticalScrollStateGradient(
                scrollState = state,
                isLongGradient = true,
            )
            .sheetResignmentBehavior(state),
        contentPadding = PaddingValues(bottom = CodeTheme.dimens.grid.x3),
    ) {
        if (showAllFlags) {
            item(contentType = "override_toggle") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .padding(top = CodeTheme.dimens.grid.x2),
                    shape = CodeTheme.shapes.medium,
                    color = CodeTheme.colors.surfaceVariant,
                ) {
                    ListRow(
                        title = stringResource(R.string.title_betaOverride),
                        subtitle = stringResource(R.string.subtitle_betaOverride),
                        subtitleMaxLines = Int.MAX_VALUE,
                        showDivider = false,
                        toggled = betaOverride,
                        onClick = { viewModel.disableBetaFeatures() },
                    ) { ListRowDefaults.Toggle(checked = betaOverride) }
                }
            }
        }

        if (showAllFlags) {
            item(contentType = "section_header") {
                ListSectionTitle(stringResource(R.string.title_settingsSectionFeatures))
            }
        }
        if (showAllFlags) {
            item(key = "enable_coinbase", contentType = "feature_flag") {
                Column(modifier = Modifier.animateItem()) {
                    SettingsSwitchRow(
                        modifier = Modifier.testTag("enable_coinbase"),
                        enabled = betaOverride,
                        title = stringResource(R.string.title_enableCoinbase),
                        subtitle = stringResource(R.string.subtitle_enableCoinbase),
                        checked = coinbaseEnabled,
                    ) {
                        viewModel.setCoinbaseEnabled(!coinbaseEnabled)
                    }
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset),
                        color = CodeTheme.colors.divider,
                        thickness = 0.5.dp
                    )
                }
            }
        }
        items(betaFlags, key = { it.flag.key }, contentType = { "feature_flag" }) { feature ->
            val showDivider = feature != betaFlags.last()
            if (feature.flag.isOptionFlag) {
                SettingsOptionRow(
                    modifier = Modifier.animateItem(),
                    title = feature.flag.title,
                    subtitle = feature.flag.message.takeIf { showAllFlags },
                    options = feature.flag.options,
                    selectedOption = feature.selectedOption ?: feature.flag.defaultOption,
                    showDivider = showDivider,
                    onOptionSelected = { optionKey ->
                        betaFlagsController.setOption(feature.flag, optionKey)
                    },
                )
            } else {
                ListRow(
                    modifier = Modifier.animateItem(),
                    title = feature.flag.title,
                    subtitle = feature.flag.message.takeIf { showAllFlags },
                    subtitleMaxLines = Int.MAX_VALUE,
                    showDivider = showDivider,
                    toggled = feature.enabled,
                    onClick = { betaFlagsController.set(feature.flag, !feature.enabled) },
                ) { ListRowDefaults.Toggle(checked = feature.enabled) }
            }
        }

        if (betaFlags.isEmpty()) {
            item(contentType = "empty_state") {
                Box(
                    // With nothing else in the list the empty state owns the viewport and centers in
                    // it; when the override sections are showing it just centers in the gap they
                    // leave, so it can't push them off screen.
                    modifier = if (showAllFlags) {
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = CodeTheme.dimens.grid.x10)
                    } else {
                        Modifier.fillParentMaxSize()
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
                    ) {
                        Text(
                            text = stringResource(R.string.title_labsAreEmpty),
                            style = CodeTheme.typography.textLarge,
                            color = CodeTheme.colors.textMain,
                            textAlign = TextAlign.Center,
                        )

                        Text(
                            text = stringResource(R.string.subtitle_labsAreEmpty),
                            style = CodeTheme.typography.textMedium,
                            color = CodeTheme.colors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }

        // Debug builds only, as on iOS: the prompt can't be owed again from a release build.
        if (BuildConfig.DEBUG && showAllFlags) {
            item(contentType = "section_header") {
                SectionHeader(
                    modifier = Modifier.padding(horizontal = CodeTheme.dimens.inset),
                    title = stringResource(R.string.title_settingsSectionPrompts)
                )
            }
            item(contentType = "list_item") {
                ListItem(
                    modifier = Modifier.testTag("reset_access_key_backup"),
                    headline = stringResource(R.string.action_resetAccessKeyBackup),
                    icon = rememberVectorPainter(Icons.Default.Key),
                ) {
                    viewModel.resetAccessKeyBackup()
                }
            }
        }

        if (showAllFlags && isStaff) {
            item(contentType = "section_header") {
                ListSectionTitle(stringResource(R.string.title_settingsSectionDeveloper))
            }
            item(contentType = "list_item") {
                ListRow(
                    title = stringResource(R.string.subtitle_settingsUserFlags),
                    showDivider = false,
                    onClick = { navigator.navigate(AppRoute.UserFlags) },
                    leading = { ListRowIcon(rememberVectorPainter(Icons.Default.Token)) },
                ) { ListRowDefaults.Chevron() }
            }
            item(contentType = "list_item") {
                ListItem(
                    headline = stringResource(R.string.action_resetPushPrompts),
                    icon = rememberVectorPainter(Icons.Default.NotificationsOff),
                ) {
                    viewModel.resetPushPrompts()
                }
            }

            item(contentType = "section_header") {
                ListSectionTitle(stringResource(R.string.title_settingsSectionContracts))
            }

            items(contractInfo(), key = { it.name }, contentType = { "contract_info" }) { info ->
                ContractInfoRow(info)
            }
        }

        if (BuildConfig.DEBUG && !onboarding) {
            item(contentType = "list_item") {
                ListRow(
                    title = "Tray Showcase",
                    showDivider = false,
                    onClick = onShowTrays,
                    leading = { ListRowIcon(rememberVectorPainter(Icons.Default.ViewAgenda)) },
                ) { ListRowDefaults.Chevron() }
            }
        }
    }
}

@Composable
private fun SettingsOptionRow(
    title: String,
    subtitle: String?,
    options: List<FlagOption>,
    selectedOption: String,
    showDivider: Boolean,
    onOptionSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The ListRow beside it, with a segmented control under the text: the same margin, padding,
    // title and divider, so a list mixing the two lines up.
    val dividerColor = CodeTheme.colors.rowSeparator
    Column(
        modifier = modifier
            .fillMaxWidth()
            .rowDivider(
                color = dividerColor,
                endInset = ListRowMetrics.dividerTrailingInset,
                show = showDivider,
            ) { ListRowMetrics.margin }
            .padding(horizontal = ListRowMetrics.margin)
            .padding(vertical = ListRowMetrics.verticalPadding),
        verticalArrangement = Arrangement.spacedBy(ListRowMetrics.subtitleGap),
    ) {
        Text(
            text = title,
            color = CodeTheme.colors.textMain,
            style = ListRowDefaults.titleStyle,
        )
        if (!subtitle.isNullOrEmpty()) {
            Text(
                text = subtitle,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
        }
        CodeSegmentedControl(
            options = options,
            selected = options.find { it.key == selectedOption },
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = CodeTheme.dimens.grid.x2),
            mapper = { option ->
                Text(text = option.label)
            },
            onSelectionChanged = { option ->
                onOptionSelected(option.key)
            },
        )
    }
}