package com.flipcash.app.messenger.internal.screens

import com.flipcash.shared.chat.ui.ChatStyle
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.features.messenger.R
import com.getcode.theme.CodeTheme
import com.getcode.theme.bolded
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.tray.Tray
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayIcon
import com.getcode.ui.components.tray.TrayMetrics
import com.getcode.util.resources.icons.CentralIcon

/** Which chat kind the learn-more tray explains. */
internal enum class E2eeSheetKind { Dm, Group, PrivateGroup }

/**
 * What end-to-end encryption does and doesn't cover, opened from the profile footer, as a tray:
 * the lock, the kind's title and summary, its Encrypted and Not Encrypted lists, and Got It. One
 * layout for every kind, with the DM's, the public group's and the private group's own words
 * (nodes 10416:1533, 10557:1412, 11210:71).
 */
@Composable
internal fun E2eeLearnMoreSheet(
    kind: E2eeSheetKind,
    onDismiss: () -> Unit,
) {
    val isEncrypted = kind != E2eeSheetKind.Group
    val title = if (isEncrypted) R.string.title_e2eeSheet_dm else R.string.title_e2eeSheet_group
    val subtitle = when (kind) {
        E2eeSheetKind.Dm -> R.string.subtitle_e2eeSheet_dm
        E2eeSheetKind.Group -> R.string.subtitle_e2eeSheet_group
        E2eeSheetKind.PrivateGroup -> R.string.subtitle_e2eeSheet_privateGroup
    }
    val encrypted = if (isEncrypted) {
        listOf(R.string.item_e2eeSheet_allMessageText, R.string.item_e2eeSheet_allMedia)
    } else {
        listOf(R.string.item_e2eeSheet_messagesAndMediaInDms)
    }
    val notEncrypted = when (kind) {
        E2eeSheetKind.Dm -> listOf(
            R.string.item_e2eeSheet_payments,
            R.string.item_e2eeSheet_reactions,
            R.string.item_e2eeSheet_publicGroupChats,
            R.string.item_e2eeSheet_beforeEncryption,
        )
        E2eeSheetKind.Group -> listOf(
            R.string.item_e2eeSheet_publicGroupChatsIncludingThis,
            R.string.item_e2eeSheet_payments,
        )
        E2eeSheetKind.PrivateGroup -> listOf(
            R.string.item_e2eeSheet_groupDetails,
            R.string.item_e2eeSheet_groupMembers,
            R.string.item_e2eeSheet_reactions,
            R.string.item_e2eeSheet_payments,
        )
    }
    // Central's lock for an encrypted chat; Central has no open lock, so a public group takes the
    // Material one, tinted as the tray's mark (iOS uses SF's for the same gap).
    val icon = if (isEncrypted) {
        TrayIcon.Central(CentralIcon.lock)
    } else {
        TrayIcon.Image(rememberVectorPainter(Icons.Outlined.LockOpen), tinted = true)
    }

    Tray(
        title = stringResource(title),
        message = stringResource(subtitle),
        icon = icon,
        onClose = onDismiss,
        actions = listOf(TrayAction(stringResource(R.string.action_gotIt), testTag = "e2ee_got_it", onClick = onDismiss)),
        modifier = Modifier.testTag("e2ee_learn_more_${kind.name}"),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(SectionGap)) {
            SheetSection(
                header = R.string.header_e2eeSheet_encrypted,
                items = encrypted,
                isEncrypted = true,
            )
            SheetSection(
                header = R.string.header_e2eeSheet_notEncrypted,
                items = notEncrypted,
                isEncrypted = false,
            )
        }
    }
}

/**
 * One list on the tray: a small caps [header] over [items], each after a Central bullet, a
 * success check for what [isEncrypted] covers and a quiet minus for what it doesn't (iOS's).
 */
@Composable
private fun SheetSection(
    @StringRes header: Int,
    items: List<Int>,
    isEncrypted: Boolean,
) {
    // iOS's 15 pt items one step down the M3 scale, as its 17 pt body is bodyLarge.
    val itemStyle = MaterialTheme.typography.bodyMedium
    // Sized in sp so the bullet grows with the text, and centred on the item's first line at any
    // font scale.
    val (bulletSize, bulletTop) = with(LocalDensity.current) {
        val size = BulletSize.toDp()
        size to ((itemStyle.lineHeight.toDp() - size) / 2).coerceAtLeast(0.dp)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(CodeTheme.colors.backgroundRow, RoundedCornerShape(TrayMetrics.RowRadius))
            .padding(TrayMetrics.RowInset),
        verticalArrangement = Arrangement.spacedBy(ItemGap),
    ) {
        Text(
            text = stringResource(header),
            style = MaterialTheme.typography.labelSmall.bolded(),
            color = CodeTheme.colors.textSecondary,
        )
        for (item in items) {
            Row(horizontalArrangement = Arrangement.spacedBy(BulletGap)) {
                FlipcashIcon(
                    icon = if (isEncrypted) CentralIcon.circleCheck else CentralIcon.circleMinus,
                    size = bulletSize,
                    // The success green in dark; its deeper text shade in light, as iOS's.
                    tint = if (!isEncrypted) {
                        CodeTheme.colors.textSecondary
                    } else if (CodeTheme.colors.isDark) {
                        CodeTheme.colors.success
                    } else {
                        CodeTheme.colors.textSuccess
                    },
                    modifier = Modifier.padding(top = bulletTop),
                )
                Text(
                    text = stringResource(item),
                    style = itemStyle,
                    color = ChatStyle.ink(ItemAlpha),
                )
            }
        }
    }
}

// iOS's section spacing; no shared token covers it.
private val SectionGap = 12.dp
private val ItemGap = 12.dp
private val BulletGap = 10.dp
private val BulletSize = 18.sp
// iOS's item strength: a step under the title, brighter than the header.
private const val ItemAlpha = 0.9f

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_E2eeSheet_Dm() {
    E2eeLearnMoreSheet(kind = E2eeSheetKind.Dm, onDismiss = {})
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_E2eeSheet_Group() {
    E2eeLearnMoreSheet(kind = E2eeSheetKind.Group, onDismiss = {})
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_E2eeSheet_PrivateGroup() {
    E2eeLearnMoreSheet(kind = E2eeSheetKind.PrivateGroup, onDismiss = {})
}
