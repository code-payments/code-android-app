package com.flipcash.app.internal.ui

import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.flipcash.app.appsettings.AppearanceStore
import com.getcode.theme.SystemBarIconsState
import kotlinx.coroutines.launch

/**
 * Runs [showContent] once [store] has loaded, with the system bars already in the stored
 * appearance, and holds the activity's first draw until then, so no frame is drawn in the other
 * appearance. The launch splash stays up meanwhile.
 *
 * The draw is released by the published value itself. A value published already, as in a recreated
 * activity, is taken as it is: [AppearanceStore.load] would wait behind a running save and leave the
 * released window empty. That value may be the save's draft; the app follows the store from then on.
 * The first value is published on the main thread as [AppearanceStore.load] returns, so no frame
 * falls between it and [showContent].
 */
internal fun ComponentActivity.showInStoredAppearance(
    store: AppearanceStore,
    systemBarIcons: SystemBarIconsState,
    showContent: () -> Unit,
) {
    val content = findViewById<View>(android.R.id.content)
    content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            if (store.settings.value == null) return false
            content.viewTreeObserver.removeOnPreDrawListener(this)
            return true
        }
    })
    lifecycleScope.launch {
        val appearance = store.settings.value ?: store.load()
        val isDark = resolveAppIsDark(appearance.theme, osIsDark)
        applySystemBarsAppearance(lightStatusBarIcons = isDark)
        systemBarIcons.appIsDark = isDark
        showContent()
    }
}
