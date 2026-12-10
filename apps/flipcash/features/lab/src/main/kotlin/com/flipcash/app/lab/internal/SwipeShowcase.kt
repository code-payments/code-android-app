package com.flipcash.app.lab.internal

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.getcode.navigation.scenes.InWindowBottomSheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.SlideToConfirm
import com.getcode.ui.components.SwipeCommit
import com.getcode.ui.components.SwipeControlFailure
import kotlinx.coroutines.delay

/**
 * Debug-only swipe showcase opened in a sheet from [com.flipcash.app.lab.DesignPlaygroundScreen].
 * Lets a developer feel `SlideToConfirm` across success, failure-with-retry, and disabled states.
 */
@Composable
internal fun SwipeShowcaseSheet(onDismiss: () -> Unit) {
    val sheetState = rememberInWindowSheetState()
    val scope = rememberCoroutineScope()

    val successCommit = remember { SwipeCommit() }
    val retryCommit = remember { SwipeCommit() }
    var retryAttempts by remember { mutableIntStateOf(0) }

    InWindowBottomSheet(
        state = sheetState,
        onDismissRequest = onDismiss,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(
                text = "Swipe Showcase",
                style = CodeTheme.typography.textLarge,
                color = CodeTheme.colors.textMain,
            )

            SlideToConfirm(
                onConfirm = {
                    successCommit.start(
                        scope = scope,
                        retries = false,
                        action = { delay(1_000) },
                    )
                },
                isLoading = successCommit.phase == SwipeCommit.Phase.Loading,
                isSuccess = successCommit.phase == SwipeCommit.Phase.Success,
                label = "Swipe to Send",
            )

            SlideToConfirm(
                onConfirm = {
                    retryCommit.start(
                        scope = scope,
                        retries = true,
                        action = {
                            retryAttempts += 1
                            delay(1_000)
                            if (retryAttempts % 2 == 1) throw SwipeControlFailure()
                        },
                    )
                },
                isLoading = retryCommit.phase == SwipeCommit.Phase.Loading,
                isSuccess = retryCommit.phase == SwipeCommit.Phase.Success,
                isFailure = retryCommit.phase == SwipeCommit.Phase.Failure,
                isWashed = retryCommit.isWashed,
                failureTrigger = retryCommit.failures,
                label = if (retryCommit.offersRetry) "Try Again" else "Swipe (fails once)",
            )

            SlideToConfirm(
                onConfirm = {},
                enabled = false,
                label = "Disabled",
            )
        }
    }
}
