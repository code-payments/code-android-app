package com.getcode.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.ui.theme.CodeToggleSwitch
import com.getcode.util.resources.icons.CentralIcon
import org.jetbrains.compose.resources.painterResource

/** The colour treatment of a row's title and leading icon. */
enum class ListRowTone {
    /** Title in textMain, icon at half strength. */
    Standard,

    /** Title and icon in textError, the icon at full strength so the red reads as a warning. */
    Destructive,
}

/**
 * The row's metrics, fixed dp so a group of rows lines up with iOS's `ListRowMetrics` on every
 * window size. Shared by [ListRow] and [ListSectionTitle].
 */
object ListRowMetrics {
    /** Screen-edge inset on both sides. */
    val margin = 20.dp
    /** The smallest a single-line row can be. */
    val minHeight = 60.dp
    /** Space above and below the text. */
    val verticalPadding = 20.dp
    /** Width and height of the leading slot; the title starts after it. */
    val leadingSlot = 30.dp
    /** Space between the leading slot, the text and the trailing accessory. */
    val gap = 12.dp
    /** Space between the title and the subtitle. */
    val subtitleGap = 2.dp
    /** Space between trailing accessories, such as a beta badge and the chevron. */
    val trailingGap = 8.dp
    /** How far before the trailing edge the divider stops. */
    val dividerTrailingInset = 20.dp
    /** The size of an icon in the leading slot. */
    val iconSize = 20.dp
    /** The opacity of an icon in the leading slot. */
    const val iconOpacity = 0.5f
    /** The diameter of a flag in the leading slot. */
    val flagSize = 28.dp
    /** The width of the ring around a flag, in rowSeparator (iOS `strokeBorder(lineWidth: 1)`). */
    val flagRingWidth = 1.dp
    /** The size of the trailing chevron. */
    val chevronSize = 16.dp
    /** The opacity of the trailing chevron, over textSecondary. */
    const val chevronOpacity = 0.6f
    /** Space above a section title. */
    val sectionTop = 24.dp
    /** Space between a section title and its first row. */
    val sectionBottom = 0.dp
    /** The opacity of a section title, over textMain. */
    const val sectionOpacity = 0.5f
    /** The opacity of a row that can't act right now (Material's disabled alpha; iOS uses 0.4). */
    const val disabledOpacity = 0.38f
}

/** The tone of the row a leading or trailing accessory sits in. */
val LocalListRowTone = compositionLocalOf { ListRowTone.Standard }

/**
 * A tappable list row: a fixed leading slot, a title with an optional one-line subtitle, and a
 * trailing accessory, with a ripple across the full row and a hairline divider that starts at the
 * text and stops [ListRowMetrics.dividerTrailingInset] before the trailing edge.
 *
 * The row is a button by default. Pass [selected] for one choice among several (a radio button
 * to accessibility), or [toggled] for an on/off setting whose trailing switch only displays the
 * state (a switch to accessibility); a tap anywhere runs [onClick] either way. A row that can't act
 * right now passes [enabled] = false: it dims and swallows the tap, and [subtitle] says why.
 *
 * [leading] draws in a [ListRowMetrics.leadingSlot] square with the title colour as the content
 * colour; use [ListRowIcon] or a 28dp flag. Leave it null and the title starts at the margin.
 */
@Composable
fun ListRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleMaxLines: Int = 1,
    tone: ListRowTone = ListRowTone.Standard,
    enabled: Boolean = true,
    showDivider: Boolean = true,
    selected: Boolean? = null,
    toggled: Boolean? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    val titleColor = when (tone) {
        ListRowTone.Standard -> CodeTheme.colors.textMain
        ListRowTone.Destructive -> CodeTheme.colors.textError
    }
    val dividerColor = CodeTheme.colors.rowSeparator
    val hasLeading = leading != null
    val action = when {
        selected != null -> Modifier.selectable(
            selected = selected,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = onClick,
        )
        toggled != null -> Modifier.toggleable(
            value = toggled,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = { onClick() },
        )
        else -> Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(action)
            .alpha(if (enabled) 1f else ListRowMetrics.disabledOpacity)
            .rowDivider(
                color = dividerColor,
                endInset = ListRowMetrics.dividerTrailingInset,
                show = showDivider,
            ) {
                ListRowMetrics.margin +
                    if (hasLeading) ListRowMetrics.leadingSlot + ListRowMetrics.gap else 0.dp
            }
            .heightIn(min = ListRowMetrics.minHeight)
            .padding(horizontal = ListRowMetrics.margin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ListRowMetrics.gap),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides titleColor,
            LocalListRowTone provides tone,
        ) {
            if (leading != null) {
                Box(Modifier.size(ListRowMetrics.leadingSlot), contentAlignment = Alignment.Center) {
                    leading()
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = ListRowMetrics.verticalPadding),
                verticalArrangement = Arrangement.spacedBy(ListRowMetrics.subtitleGap),
            ) {
                Text(text = title, style = ListRowDefaults.titleStyle, color = titleColor)
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        text = subtitle,
                        style = CodeTheme.typography.textSmall,
                        color = CodeTheme.colors.textSecondary,
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // Centred in the row rather than padded with the text, so a 32dp switch or a 48dp target
        // never makes its row taller than its neighbours.
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(ListRowMetrics.trailingGap),
            ) {
                CompositionLocalProvider(LocalListRowTone provides tone) { trailing() }
            }
        }
    }
}

/** A leading-slot Central [icon] at the row's icon size, tinted in the row's title colour. */
@Composable
fun ListRowIcon(icon: CentralIcon) {
    ListRowIcon(painterResource(icon.res))
}

/**
 * A leading-slot icon from a [painter], for a glyph the Central set doesn't have. It is tinted in
 * the row's title colour, at half strength unless the row is destructive.
 */
@Composable
fun ListRowIcon(painter: Painter) {
    val tone = LocalListRowTone.current
    Image(
        painter = painter,
        contentDescription = null,
        modifier = Modifier
            .size(ListRowMetrics.iconSize)
            .alpha(if (tone == ListRowTone.Destructive) 1f else ListRowMetrics.iconOpacity),
        colorFilter = ColorFilter.tint(LocalContentColor.current),
    )
}

/** The title above a group of [ListRow]s: textSmall in textMain at half strength, a heading. */
@Composable
fun ListSectionTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = CodeTheme.typography.textSmall,
        color = CodeTheme.colors.textMain.copy(alpha = ListRowMetrics.sectionOpacity),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = ListRowMetrics.margin)
            .padding(top = ListRowMetrics.sectionTop, bottom = ListRowMetrics.sectionBottom)
            .semantics { heading() },
    )
}

/** Trailing accessories and text styles for [ListRow]. */
object ListRowDefaults {
    /** The row title: 16sp Medium, iOS ListRow's `.default(size: 16, weight: .medium)`. */
    val titleStyle
        @Composable get() = CodeTheme.typography.textMedium.copy(fontWeight = FontWeight.Medium)

    /** The trailing chevron of a row that pushes somewhere: Central chevronRightMedium, 16dp. */
    @Composable
    fun Chevron(modifier: Modifier = Modifier) {
        FlipcashIcon(
            icon = CentralIcon.chevronRightMedium,
            modifier = modifier,
            size = ListRowMetrics.chevronSize,
            tint = CodeTheme.colors.textSecondary.copy(alpha = ListRowMetrics.chevronOpacity),
        )
    }

    /**
     * A trailing M3 switch that only displays [checked]: pair it with `ListRow(toggled = …)`, whose
     * tap does the toggling, so the row and the switch are one target.
     */
    @Composable
    fun Toggle(checked: Boolean, enabled: Boolean = true) {
        CodeToggleSwitch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Preview
@Composable
private fun ListRowPreview() {
    DesignSystem {
        Column(Modifier.background(CodeTheme.colors.backgroundMain)) {
            ListSectionTitle("Security")
            ListRow("Access Key", onClick = {}, leading = { ListRowIcon(CentralIcon.key1) }) {
                ListRowDefaults.Chevron()
            }
            ListRow(
                "Require Biometrics",
                onClick = {},
                subtitle = "Set up a fingerprint first",
                enabled = false,
                toggled = false,
                leading = { ListRowIcon(CentralIcon.lock) },
            ) { ListRowDefaults.Toggle(checked = false, enabled = false) }
            ListRow(
                "Delete Account",
                onClick = {},
                tone = ListRowTone.Destructive,
                showDivider = false,
                leading = { ListRowIcon(CentralIcon.trashCan) },
            )
        }
    }
}
