package com.flipcash.app.core.chrome

import android.content.ComponentName
import android.content.Context
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.core.net.toUri
import com.flipcash.app.theme.internal.FlipcashLightColors
import com.flipcash.core.R
import com.getcode.theme.Brand

object ChromeTabsUtils {
    /**
     * Opens [url] in a Custom Tab styled for the app's appearance: [isDark] is the app's, not the
     * system's, so a forced-dark release on a light system still opens a dark toolbar.
     */
    fun launchUrl(
        context: Context,
        url: String,
        isDark: Boolean,
        showBack: Boolean = false
    ) {
        val mCustomTabsServiceConnection: CustomTabsServiceConnection?
        var mClient: CustomTabsClient?
        var mCustomTabsSession: CustomTabsSession? = null
        mCustomTabsServiceConnection = object : CustomTabsServiceConnection() {
            override fun onCustomTabsServiceConnected(
                componentName: ComponentName,
                customTabsClient: CustomTabsClient
            ) {
                mClient = customTabsClient
                mClient?.warmup(0L)
                mCustomTabsSession = mClient?.newSession(null)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                mClient = null
            }
        }
        CustomTabsClient.bindCustomTabsService(
            context,
            "com.android.chrome",
            mCustomTabsServiceConnection
        )
        val builder: CustomTabsIntent.Builder = CustomTabsIntent.Builder(mCustomTabsSession)
            .setShowTitle(false)
            .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
            .setInstantAppsEnabled(false)
            .setColorSchemeParams(
                CustomTabsIntent.COLOR_SCHEME_DARK,
                CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(Brand.toAGColor())
                    .setNavigationBarDividerColor(Color.Transparent.toAGColor())
                    .setNavigationBarColor(Color.Transparent.toAGColor())
                    .build()
            )
            // Chrome would follow the system appearance; pin it to the app's instead.
            .setColorScheme(
                if (isDark) CustomTabsIntent.COLOR_SCHEME_DARK else CustomTabsIntent.COLOR_SCHEME_LIGHT
            )
            .setColorSchemeParams(
                CustomTabsIntent.COLOR_SCHEME_LIGHT,
                CustomTabColorSchemeParams.Builder()
                    .setToolbarColor(FlipcashLightColors.backgroundMain.toAGColor())
                    .setNavigationBarDividerColor(Color.Transparent.toAGColor())
                    .setNavigationBarColor(Color.Transparent.toAGColor())
                    .build()
            )

        if (showBack) {
            ContextCompat.getDrawable(
                context,
                R.drawable.ic_arrow_back
            )?.mutate()?.apply {
                // The arrow is drawn white; on the white light toolbar it takes the light ink.
                if (!isDark) setTint(FlipcashLightColors.textMain.toArgb())
            }?.toBitmap()?.let { backArrow ->
                builder.setCloseButtonIcon(backArrow)
            }
        }

        val customTabsIntent = builder.build()

        customTabsIntent.launchUrl(context, url.toUri())
    }
}

private fun Color.toAGColor() = toArgb().run {
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O){
        android.graphics.Color.argb(alpha, red, green, blue)
    } else {
        android.graphics.Color.argb(
            (alpha * 255).toInt(),
            (red * 255).toInt(),
            (green * 255).toInt(),
            (blue * 255).toInt()
        )
    }
}