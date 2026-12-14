package com.flipcash.app.myaccount.internal.appearance

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.appsettings.AppearanceOverride
import com.flipcash.app.appsettings.AppearanceSettings
import com.flipcash.core.R
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.CodeTheme
import com.getcode.theme.DeviceColors
import com.getcode.theme.accentRoles
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.ui.theme.CodeToggleSwitch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.cancellation.CancellationException

internal const val AppearanceThemePickerTag = "appearance-theme-picker"
internal const val AppearancePreviewTag = "appearance-preview"
internal const val AppearanceDeviceColorsTag = "appearance-device-colors"
internal const val AppearanceSaveTag = "appearance-save"

/**
 * The Appearance tray, presented in place over whatever opened it. It takes no navigation
 * arguments, so any screen with a row for it can host it; [onDismiss] runs once the tray is down.
 *
 * A pick previews at once across the app and the tray stays open, so the result shows behind it.
 * Save stores it and closes the tray. Leaving any other way (the X, a scrim tap, a drag, Back, or
 * the host taking the tray down) drops it.
 */
@Composable
internal fun AppearanceTray(
    onDismiss: () -> Unit,
    viewModel: AppearanceTrayViewModel = hiltViewModel(),
) {
    val stored by viewModel.settings.collectAsStateWithLifecycle()
    val settings = stored ?: AppearanceSettings()
    val canSave by viewModel.canSave.collectAsStateWithLifecycle()
    val controlsEnabled by viewModel.controlsEnabled.collectAsStateWithLifecycle()
    val sheet = rememberInWindowSheetState()
    val activity = LocalActivity.current
    // Leaving composition is every way the tray goes down. A recreated activity composes it again,
    // and keeps the draft.
    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.discard() }
    }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    // The sheet and a Save can both finish a close; the host hears of one.
    val dismissOnce = remember {
        var dismissed = false
        {
            if (!dismissed) {
                dismissed = true
                currentOnDismiss()
            }
        }
    }
    LaunchedEffect(viewModel, sheet) {
        viewModel.saved.collect {
            // Not dismiss(): a finger on the sheet can refuse it or pull its slide back, and the tray
            // would stay up with its controls held. hide() leaves the host to be told, so tell it.
            try {
                sheet.hide()
            } catch (_: CancellationException) {
                // A drag took the slide over. A teardown of this effect still ends it here.
                currentCoroutineContext().ensureActive()
            }
            dismissOnce()
        }
    }
    InWindowTraySheet(state = sheet, onDismissRequest = dismissOnce) {
        AppearanceTrayCard(
            theme = settings.theme,
            deviceColors = settings.deviceColors,
            deviceColorsSupported = DeviceColors.isSupported,
            onThemeSelected = viewModel::selectTheme,
            onDeviceColorsChanged = viewModel::setDeviceColors,
            canSave = canSave,
            onSave = viewModel::save,
            controlsEnabled = controlsEnabled,
            // The X closes the way a drag or the scrim does; onDismiss runs once it has settled.
            onClose = { sheet.dismiss() },
        )
    }
}

private enum class AppearanceStep { Only }

/**
 * The tray card: "Appearance" level with the X, the theme picker, and on API 31+ the preview and the
 * "Use device colors" switch, over a full-width Save that is off until [canSave]. No subtitle.
 * [deviceColorsSupported] is [DeviceColors.isSupported] in the app; below it the preview and switch
 * are not composed. The picker and the switch take no input while [controlsEnabled] is false.
 */
@Composable
internal fun AppearanceTrayCard(
    theme: AppearanceOverride,
    deviceColors: Boolean,
    deviceColorsSupported: Boolean,
    onThemeSelected: (AppearanceOverride) -> Unit,
    onDeviceColorsChanged: (Boolean) -> Unit,
    canSave: Boolean,
    onSave: () -> Unit,
    onClose: () -> Unit,
    controlsEnabled: Boolean = true,
) {
    val title = stringResource(R.string.title_appearance)
    val save = stringResource(R.string.action_save)
    val flow = rememberTrayFlow(AppearanceStep.Only)
    TrayStack(
        flow = flow,
        onClose = onClose,
        actions = { listOf(TrayAction(title = save, enabled = canSave, testTag = AppearanceSaveTag, onClick = onSave)) },
        headerTitle = { title },
    ) {
        TrayPage(title = null) {
            Column(verticalArrangement = Arrangement.spacedBy(AppearanceTrayGap)) {
                AppearanceThemePicker(
                    selected = theme,
                    onSelected = onThemeSelected,
                    enabled = controlsEnabled,
                )
                if (deviceColorsSupported) {
                    AppearancePreview()
                    DeviceColorsRow(
                        checked = deviceColors,
                        onCheckedChange = onDeviceColorsChanged,
                        enabled = controlsEnabled,
                    )
                }
            }
        }
    }
}

/**
 * System, Light and Dark as a Material 3 Expressive connected button group: equal widths, one
 * selected, each segment a radio button to accessibility. Neutral colours, the ones
 * `CodeSegmentedControl` uses, not the accent. The selected segment also has an `action` outline,
 * white in dark and black in light. A press keeps the segment's resting shape, so the ripple is the
 * only press feedback: no morph and no scale. Disabled, it looks the same: it is only off for the
 * length of a save.
 *
 * At large text sizes a third of a narrow tray can't fit "System" at full size (verify saw "Syst…" at
 * 200%), so each label sits on a slim inset and steps its size down only as far as it must to be
 * drawn whole. At normal sizes it fits at full size and nothing changes.
 */
@Composable
internal fun AppearanceThemePicker(
    selected: AppearanceOverride,
    onSelected: (AppearanceOverride) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val options = AppearanceOverride.entries
    val defaultPadding = ToggleButtonDefaults.contentPaddingFor(ToggleButtonDefaults.MinHeight)
    val contentPadding = PaddingValues(
        start = SegmentLabelInset,
        top = defaultPadding.calculateTopPadding(),
        end = SegmentLabelInset,
        bottom = defaultPadding.calculateBottomPadding(),
    )
    val labelStyle = CodeTheme.typography.textMedium
    val selectedBorder = BorderStroke(CodeTheme.dimens.border, CodeTheme.colors.action)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .selectableGroup()
            .testTag(AppearanceThemePickerTag),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
    ) {
        options.forEachIndexed { index, option ->
            val checked = option == selected
            val connected = when (index) {
                0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
            }
            val shapes = ToggleButtonShapes(
                shape = connected.shape,
                pressedShape = if (checked) connected.checkedShape else connected.shape,
                checkedShape = connected.checkedShape,
            )
            val container = CodeTheme.colors.backgroundRow
            val content = CodeTheme.colors.textSecondary
            val checkedContainer = CodeTheme.colors.fillControl
            val checkedContent = CodeTheme.colors.textMain
            ToggleButton(
                checked = checked,
                // Tapping the selected segment keeps it selected, as a radio button does.
                onCheckedChange = { onSelected(option) },
                modifier = Modifier
                    .weight(1f)
                    .semantics { role = Role.RadioButton },
                enabled = enabled,
                shapes = shapes,
                // Material has one disabled pair for both states, so it follows `checked` here.
                colors = ToggleButtonDefaults.colors(
                    containerColor = container,
                    contentColor = content,
                    disabledContainerColor = if (checked) checkedContainer else container,
                    disabledContentColor = if (checked) checkedContent else content,
                    checkedContainerColor = checkedContainer,
                    checkedContentColor = checkedContent,
                ),
                border = selectedBorder.takeIf { checked },
                contentPadding = contentPadding,
            ) {
                Text(
                    text = option.label(),
                    style = labelStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = TextAutoSize.StepBased(
                        minFontSize = CodeTheme.typography.textHeading.fontSize,
                        maxFontSize = labelStyle.fontSize,
                    ),
                )
            }
        }
    }
}

@Composable
private fun AppearanceOverride.label(): String = stringResource(
    when (this) {
        AppearanceOverride.System -> R.string.label_appearanceSystem
        AppearanceOverride.Light -> R.string.label_appearanceLight
        AppearanceOverride.Dark -> R.string.label_appearanceDark
    }
)

/**
 * A decorative sample of what the switch recolours: one sent bubble and the viewer's own reaction
 * pill, in the accent roles the app draws now. It takes no input and TalkBack skips it.
 */
@Composable
private fun AppearancePreview() {
    val roles = CodeTheme.accentRoles
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // The page ground, as in chat: the pill's fill is translucent and its count and ring
            // only meet their contrast minimums over it.
            .background(CodeTheme.colors.backgroundMain, RoundedCornerShape(PreviewCardRadius))
            .padding(PreviewCardPadding)
            // Decorative: TalkBack skips it; the tag stays so tests can find it.
            .clearAndSetSemantics { testTag = AppearancePreviewTag },
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(PreviewPillGap),
    ) {
        Text(
            text = stringResource(R.string.label_appearancePreviewMessage),
            style = CodeTheme.typography.textMedium,
            color = roles.sentText,
            modifier = Modifier
                .background(roles.sentFill, RoundedCornerShape(PreviewBubbleRadius))
                .padding(horizontal = PreviewBubbleHorizontal, vertical = PreviewBubbleVertical),
        )
        Text(
            text = "❤️ 1",
            style = CodeTheme.typography.textSmall,
            color = roles.pillCount,
            modifier = Modifier
                .background(roles.pillFill, CircleShape)
                .border(PreviewPillRing, roles.pillRing, CircleShape)
                .padding(horizontal = PreviewPillHorizontal, vertical = PreviewPillVertical),
        )
    }
}

/** "Use device colors": the whole row toggles and reads as a switch; the switch only shows the state. */
@Composable
private fun DeviceColorsRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit, enabled: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = DeviceColorsRowMinHeight)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .testTag(AppearanceDeviceColorsTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppearanceTrayGap),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.title_useDeviceColors),
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
            Text(
                text = stringResource(R.string.subtitle_useDeviceColors),
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
            )
        }
        CodeToggleSwitch(checked = checked, onCheckedChange = null)
    }
}

/** Between the picker, the preview and the switch row (design A3a). */
private val AppearanceTrayGap = 16.dp
private val SegmentLabelInset = 8.dp
private val DeviceColorsRowMinHeight = 48.dp
private val PreviewCardRadius = 16.dp
private val PreviewCardPadding = 16.dp
private val PreviewBubbleRadius = 18.dp
private val PreviewBubbleHorizontal = 14.dp
private val PreviewBubbleVertical = 8.dp
private val PreviewPillGap = 6.dp
private val PreviewPillRing = 1.5.dp
private val PreviewPillHorizontal = 8.dp
private val PreviewPillVertical = 2.dp
