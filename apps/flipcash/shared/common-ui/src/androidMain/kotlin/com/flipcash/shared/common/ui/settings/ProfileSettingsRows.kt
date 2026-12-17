package com.flipcash.shared.common.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flipcash.app.core.AppRoute
import com.flipcash.core.R
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.ListRow
import com.getcode.ui.components.ListRowDefaults
import com.getcode.ui.components.ListRowIcon
import com.getcode.ui.components.ListRowMetrics
import com.getcode.ui.components.ListSectionTitle
import com.getcode.ui.components.rowDivider
import com.getcode.util.resources.icons.CentralIcon

/** Metrics the You and Settings pages add on top of [ListRowMetrics]. */
object ProfileSettingsMetrics {
    /** Width of the label column in a [ListValueRow], so values line up down the page. */
    val valueRowLabelWidth = 152.dp

    /**
     * Text scale at or above which every [ListValueRow] puts its label above its value, like the
     * iOS row at accessibility sizes. iOS switches between xxxLarge (about 1.35x) and AX1 (about
     * 1.65x); 1.5 is the Android step between them.
     */
    const val stackedValueRowFontScale = 1.5f

    /** Space between a group's last row and its [ListSectionFooter]. */
    val footerTop = 4.dp
}

/**
 * The five Settings pages You links to, in the order the rows appear, each with its row title,
 * leading icon and the route it pushes.
 */
enum class SettingsCategory(val route: AppRoute.Menu) {
    Account(AppRoute.Menu.SettingsAccount),
    Privacy(AppRoute.Menu.SettingsPrivacy),
    Notifications(AppRoute.Menu.SettingsNotifications),
    Help(AppRoute.Menu.SettingsHelp),
    Advanced(AppRoute.Menu.SettingsAdvanced);

    /** The row title on You, which is also the title of the page the row opens. */
    val title: String
        @Composable get() = stringResource(
            when (this) {
                Account -> R.string.title_settingsSectionAccount
                Privacy -> R.string.title_settingsSectionPrivacy
                Notifications -> R.string.title_notificationStatus
                Help -> R.string.title_settingsHelp
                Advanced -> R.string.title_advancedFeatures
            }
        )

    /** The row's leading icon, tinted by [ListRowIcon]. */
    @Composable
    fun Icon() {
        when (this) {
            Account -> ListRowIcon(CentralIcon.circlePerson)
            Privacy -> ListRowIcon(rememberVectorPainter(ProfileSettingsIcons.ShieldCheck))
            Notifications -> ListRowIcon(CentralIcon.bell2)
            Help -> ListRowIcon(rememberVectorPainter(ProfileSettingsIcons.Help))
            Advanced -> ListRowIcon(CentralIcon.settingsGear2)
        }
    }
}

/** The Settings section on You: its title, then one row per [SettingsCategory]. */
@Composable
fun SettingsCategorySection(
    onOpen: (SettingsCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        ListSectionTitle(stringResource(R.string.title_settings))
        val categories = SettingsCategory.entries
        categories.forEachIndexed { index, category ->
            SettingsCategoryRow(
                category = category,
                onClick = { onOpen(category) },
                showDivider = index != categories.lastIndex,
            )
        }
    }
}

/** One row of [SettingsCategorySection]: icon, title and a chevron. */
@Composable
fun SettingsCategoryRow(
    category: SettingsCategory,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
) {
    ListRow(
        title = category.title,
        onClick = onClick,
        modifier = modifier,
        showDivider = showDivider,
        leading = { category.Icon() },
    ) {
        ListRowDefaults.Chevron()
    }
}

/**
 * A row that shows a setting's current value: [label] in a fixed-width column in textSecondary,
 * then [value] in textMain on one line, then a chevron. Edit Profile uses it for Name, Username and
 * Minimum to Chat. A label wider than its column wraps inside it. From
 * [ProfileSettingsMetrics.stackedValueRowFontScale] up, the label takes the full width and wraps,
 * with the value on one line under it. The divider runs the row's width inside the screen margins.
 */
@Composable
fun ListValueRow(
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = true,
) {
    val textStyle = ListRowDefaults.titleStyle
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .rowDivider(
                color = CodeTheme.colors.rowSeparator,
                endInset = ListRowMetrics.margin,
                show = showDivider,
            ) { ListRowMetrics.margin }
            .heightIn(min = ListRowMetrics.minHeight)
            .padding(horizontal = ListRowMetrics.margin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ListRowMetrics.trailingGap),
    ) {
        val stacked = LocalDensity.current.fontScale >= ProfileSettingsMetrics.stackedValueRowFontScale
        val valueText: @Composable (Modifier) -> Unit = { valueModifier ->
            Text(
                text = value,
                style = textStyle,
                color = CodeTheme.colors.textMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = valueModifier,
            )
        }
        if (stacked) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = ListRowMetrics.verticalPadding),
                verticalArrangement = Arrangement.spacedBy(ListRowMetrics.subtitleGap),
            ) {
                Text(text = label, style = textStyle, color = CodeTheme.colors.textSecondary)
                valueText(Modifier.fillMaxWidth())
            }
        } else {
            Text(
                text = label,
                style = textStyle,
                color = CodeTheme.colors.textSecondary,
                modifier = Modifier.width(ProfileSettingsMetrics.valueRowLabelWidth),
            )
            valueText(Modifier.weight(1f))
        }
        ListRowDefaults.Chevron()
    }
}

/**
 * The hairline above the first [ListValueRow] of a group, inside the screen margins, matching the
 * rows' own dividers.
 */
@Composable
fun ListGroupTopDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .rowDivider(
                color = CodeTheme.colors.rowSeparator,
                endInset = ListRowMetrics.margin,
            ) { ListRowMetrics.margin }
            .padding(top = 1.dp),
    )
}

/**
 * The note under a group of rows: 14/20 regular in textSecondary, wrapping, inside the screen
 * margins, [ProfileSettingsMetrics.footerTop] below the group.
 */
@Composable
fun ListSectionFooter(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = CodeTheme.typography.textSmall.copy(fontWeight = FontWeight.Normal, lineHeight = 20.sp),
        color = CodeTheme.colors.textSecondary,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ListRowMetrics.margin)
            .padding(top = ProfileSettingsMetrics.footerTop),
    )
}

/**
 * A row's trailing count, such as the number of blocked people: 16 semibold in textSecondary. Put
 * it before [ListRowDefaults.Chevron] in a [ListRow]'s trailing slot.
 */
@Composable
fun ListRowCount(count: Int, modifier: Modifier = Modifier) {
    Text(
        text = count.toString(),
        style = CodeTheme.typography.textMedium,
        color = CodeTheme.colors.textSecondary,
        maxLines = 1,
        modifier = modifier,
    )
}

@Preview
@Composable
private fun ProfileSettingsRowsPreview() {
    DesignSystem {
        Column(Modifier.background(CodeTheme.colors.backgroundMain)) {
            SettingsCategorySection(onOpen = {})
            ListRow(title = stringResource(R.string.title_blockedPeople), onClick = {}) {
                ListRowCount(3)
                ListRowDefaults.Chevron()
            }
            ListGroupTopDivider(Modifier.padding(top = 24.dp))
            ListValueRow(label = stringResource(R.string.label_editProfileName), value = "Ted", onClick = {})
            ListValueRow(label = stringResource(R.string.title_username), value = "@ted", onClick = {})
            ListSectionFooter(stringResource(R.string.description_profileLinkFooter, "ted"))
        }
    }
}
