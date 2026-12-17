package com.flipcash.app.myaccount

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import com.flipcash.app.core.android.IntentUtils
import com.flipcash.app.core.chrome.ChromeTabsUtils
import com.flipcash.app.myaccount.internal.help.SettingsHelpContent
import com.flipcash.app.myaccount.internal.help.SettingsHelpRow
import com.flipcash.app.myaccount.internal.help.SettingsHelpViewModel
import com.flipcash.app.myaccount.internal.help.openMailDraft
import com.flipcash.features.myaccount.R
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.TopScrollEdge
import com.getcode.ui.theme.CodeScaffold
import com.getcode.ui.theme.ScaffoldBarPlacement
import com.getcode.utils.TraceManager
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Help settings page: Contact Support and Share App Logs, then Terms of Service and Privacy
 * Policy. The Application Logs viewer stays on Advanced.
 */
@Composable
fun SettingsHelpScreen() {
    val navigator = LocalCodeNavigator.current
    val viewModel = hiltViewModel<SettingsHelpViewModel>()
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val isDark = CodeTheme.colors.isDark
    val listState = rememberLazyListState()
    val hazeState = rememberHazeState()
    var exportingLogs by remember { mutableStateOf(false) }

    CodeScaffold(
        barPlacement = ScaffoldBarPlacement.Overlay,
        topBar = {
            AppBarWithTitle(
                title = { AppBarDefaults.Title(text = stringResource(R.string.title_settingsHelp)) },
                titleAlignment = Alignment.Start,
                leftIcon = { AppBarDefaults.UpNavigation { navigator.pop() } },
            )
        },
    ) { barPadding ->
        val topPadding = barPadding.calculateTopPadding()
        Box(modifier = Modifier.fillMaxSize()) {
            SettingsHelpContent(
                exportingLogs = exportingLogs,
                topPadding = topPadding,
                listState = listState,
                modifier = Modifier.hazeSource(hazeState),
                onRow = { row ->
                    when (row) {
                        SettingsHelpRow.ContactSupport ->
                            viewModel.supportContact.start(open = context::openMailDraft)
                        SettingsHelpRow.ShareAppLogs -> if (!exportingLogs) {
                            exportingLogs = true
                            scope.launch {
                                try {
                                    // Reading the log file is disk work; the share sheet starts back on main.
                                    val logFile = withContext(Dispatchers.IO) { TraceManager.getLogFile() }
                                    if (logFile != null) {
                                        context.startActivity(IntentUtils.shareFile(context, logFile, "text/plain"))
                                    }
                                } finally {
                                    exportingLogs = false
                                }
                            }
                        }
                        SettingsHelpRow.Terms, SettingsHelpRow.Privacy -> row.url?.let { url ->
                            ChromeTabsUtils.launchUrl(context, resources.getString(url), isDark = isDark)
                        }
                    }
                },
            )
            TopScrollEdge(hazeState = hazeState, listState = listState, height = topPadding)
        }
    }
}
