package com.flipcash.app.withdrawal.v2

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.bars.BottomBarContainer
import com.getcode.ui.components.bars.rememberBarManager
import com.getcode.util.resources.AndroidSettingsHelper
import com.getcode.util.resources.LocalSystemSettings

/**
 * The whole Withdraw v2 flow in the app's own theme, with the tray host. It is public only so the
 * strict debug entry in the app module can show it: nothing in the release app links to it until
 * the Money entry points switch (D4). [onExit] leaves Withdraw.
 */
@Composable
fun WithdrawFlowEntry(onExit: () -> Unit) {
    // MainActivity provides the system settings; a standalone host has to, or Reduce Motion reads as off.
    val context: Context = LocalContext.current
    val settings = remember(context) { AndroidSettingsHelper(context) }
    CompositionLocalProvider(LocalSystemSettings provides settings) {
        FlipcashTheme(darkTheme = true) {
            Box(modifier = Modifier.fillMaxSize().background(CodeTheme.colors.backgroundMain)) {
                Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
                    WithdrawFlowScreen(onExit = onExit)
                }
                BottomBarContainer(rememberBarManager().barMessages)
            }
        }
    }
}
