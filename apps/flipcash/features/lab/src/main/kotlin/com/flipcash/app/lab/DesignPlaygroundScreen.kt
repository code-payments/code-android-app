package com.flipcash.app.lab

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.flipcash.app.lab.internal.SwipeShowcaseSheet
import com.flipcash.app.lab.internal.TrayShowcaseHost
import com.flipcash.app.lab.internal.TrayShowcaseKind
import com.flipcash.features.lab.BuildConfig
import com.getcode.navigation.core.LocalCodeNavigator
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.components.ListRow
import com.getcode.ui.components.ListRowDefaults
import com.getcode.ui.components.ListSectionTitle
import com.getcode.ui.core.verticalScrollStateGradient
import com.getcode.ui.utils.sheetResignmentBehavior

/**
 * The debug-only Design Playground, pushed from Beta Features: each showcase tray and the swipe
 * showcase, opened over a plain screen. Mirrors iOS's `DesignPlaygroundScreen`. Copy is
 * placeholder English: debug only.
 */
@Composable
fun DesignPlaygroundScreen() {
    if (!BuildConfig.DEBUG) return

    val navigator = LocalCodeNavigator.current
    var activeTray by remember { mutableStateOf<TrayShowcaseKind?>(null) }
    var showsSwipeShowcase by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AppBarWithTitle(
                title = "Design Playground",
                titleAlignment = Alignment.CenterHorizontally,
                onBackIconClicked = { navigator.navigateBack() },
            )

            val listState = rememberLazyListState()
            val trays = TrayShowcaseKind.entries
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScrollStateGradient(
                        scrollState = listState,
                        isLongGradient = true,
                    )
                    .sheetResignmentBehavior(listState),
                contentPadding = PaddingValues(bottom = CodeTheme.dimens.grid.x3),
            ) {
                item(contentType = "section_header") {
                    ListSectionTitle("Tray Showcase")
                }
                itemsIndexed(
                    items = trays,
                    key = { _, kind -> kind.tag },
                    contentType = { _, _ -> "tray_row" },
                ) { index, kind ->
                    ListRow(
                        modifier = Modifier.testTag("tray-showcase-${kind.tag}"),
                        title = kind.label,
                        showDivider = index < trays.lastIndex,
                        onClick = { activeTray = kind },
                    ) { ListRowDefaults.Chevron() }
                }

                item(contentType = "section_header") {
                    ListSectionTitle("Swipe Showcase")
                }
                item(contentType = "swipe_row") {
                    ListRow(
                        modifier = Modifier.testTag("swipe-showcase"),
                        title = "Swipe to Send",
                        showDivider = false,
                        onClick = { showsSwipeShowcase = true },
                    ) { ListRowDefaults.Chevron() }
                }
            }
        }

        // Each showcase tray comes up over this screen, as it would over any other.
        activeTray?.let { kind ->
            TrayShowcaseHost(
                kind = kind,
                onDismiss = { activeTray = null },
            )
        }

        // The swipe showcase comes up in a sheet, as the send screen does.
        if (showsSwipeShowcase) {
            SwipeShowcaseSheet(onDismiss = { showsSwipeShowcase = false })
        }
    }
}
