package com.flipcash.app.myaccount.internal.help

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.features.myaccount.R
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.ListRow
import com.getcode.ui.components.ListRowDefaults
import com.getcode.ui.components.ListRowMetrics

/** The Help page's rows, in two groups: support first, then the legal pages. */
internal enum class SettingsHelpRow(@StringRes val title: Int) {
    ContactSupport(R.string.action_contactSupport),
    ShareAppLogs(R.string.action_shareAppLogs),
    Terms(R.string.title_termsOfService),
    Privacy(R.string.title_privacyPolicy),
    ;

    /** The web page a legal row opens, as the signed-out screen links it; null for the support rows. */
    @get:StringRes
    val url: Int?
        get() = when (this) {
            Terms -> R.string.app_tos
            Privacy -> R.string.app_privacy_policy
            ContactSupport, ShareAppLogs -> null
        }

    companion object {
        val groups: List<List<SettingsHelpRow>> = listOf(
            listOf(ContactSupport, ShareAppLogs),
            listOf(Terms, Privacy),
        )
    }
}

@Composable
internal fun SettingsHelpContent(
    exportingLogs: Boolean,
    topPadding: Dp,
    onRow: (SettingsHelpRow) -> Unit,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(
            top = topPadding,
            bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        ),
    ) {
        SettingsHelpRow.groups.forEachIndexed { groupIndex, rows ->
            item(key = "gap_$groupIndex", contentType = "gap") {
                // Frame 2.4: the first row sits 12 below the bar, and the groups 24 apart.
                Spacer(Modifier.height(if (groupIndex == 0) ListRowMetrics.gap else ListRowMetrics.sectionTop))
            }
            itemsIndexed(rows, key = { _, row -> row.name }, contentType = { _, _ -> "row" }) { index, row ->
                val exporting = row == SettingsHelpRow.ShareAppLogs && exportingLogs
                ListRow(
                    title = stringResource(row.title),
                    onClick = { onRow(row) },
                    enabled = !exporting,
                    showDivider = index < rows.lastIndex,
                    trailing = {
                        if (exporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(ListRowMetrics.iconSize),
                                color = CodeTheme.colors.textSecondary,
                                strokeWidth = 2.dp,
                            )
                        } else {
                            ListRowDefaults.Chevron()
                        }
                    },
                )
            }
        }
    }
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_SettingsHelpContent() {
    SettingsHelpContent(exportingLogs = false, topPadding = 0.dp, onRow = {})
}
