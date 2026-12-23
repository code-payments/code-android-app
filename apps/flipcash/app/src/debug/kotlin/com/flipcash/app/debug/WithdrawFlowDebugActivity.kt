package com.flipcash.app.debug

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.flipcash.app.e2e.ScriptedMode
import com.flipcash.app.withdrawal.v2.WithdrawFlowEntry
import com.getcode.manager.BottomBarManager
import dagger.hilt.android.AndroidEntryPoint

/**
 * The only way into the Withdraw v2 flow until the Money entry points switch (D4). It opens for
 * one thing: an armed, strict, non-manual, non-recording withdrawal run against the in-process
 * server with a live channel ([ScriptedMode.isServingWithdrawal]). Anything else, including a
 * plain debug install, finishes at once without showing a screen.
 */
@AndroidEntryPoint
class WithdrawFlowDebugActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)
        if (!ScriptedMode.isServingWithdrawal) {
            finish()
            return
        }
        BottomBarManager.clear()
        setContent { WithdrawFlowEntry(onExit = ::finish) }
    }
}
