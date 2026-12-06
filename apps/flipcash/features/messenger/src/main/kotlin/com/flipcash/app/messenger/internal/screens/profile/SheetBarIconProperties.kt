package com.flipcash.app.messenger.internal.screens.profile

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalSystemBarIcons

/**
 * The `properties` for a Material3 `ModalBottomSheet` that keep the system bars' icons in its own
 * dialog window in step with the app. Read it in the sheet's scheme, where the sheet is called.
 *
 * The window's status bar is over the scrim over the screen beneath, so it takes that screen's
 * resolved icons (light over a cover photo or a dark page, dark over a light one); its navigation
 * bar is over the sheet, so it takes the sheet's scheme (light in a sheet that stays dark). M3
 * applies these to the dialog's window on every recomposition of the sheet, so they hold where a
 * write from the sheet's content would be overwritten.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun sheetBarIconProperties(): ModalBottomSheetProperties {
    val sheetDark = CodeTheme.colors.isDark
    val lightStatus = LocalSystemBarIcons.current?.lightStatusBarIcons ?: sheetDark
    return ModalBottomSheetProperties(
        // `isAppearanceLight*Bars` asks for dark icons, for a light backdrop.
        isAppearanceLightStatusBars = !lightStatus,
        isAppearanceLightNavigationBars = !sheetDark,
    )
}
