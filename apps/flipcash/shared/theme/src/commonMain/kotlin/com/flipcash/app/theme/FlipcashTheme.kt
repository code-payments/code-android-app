package com.flipcash.app.theme

import androidx.compose.runtime.Composable
import com.flipcash.app.theme.internal.Flipcash2DesignSystem

/**
 * The Flipcash theme. Dark unless [darkTheme] says otherwise: the app stays dark for users until
 * redesign PR 16 follows the system appearance.
 */
@Composable
fun FlipcashTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    Flipcash2DesignSystem(darkTheme = darkTheme, content = content)
}
