package com.getcode.theme

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.getcode.utils.Log

/**
 * Whether this device can supply a wallpaper palette: Android 12 (API 31) and later. The accent
 * resolver checks it before any palette read, and Settings uses it to show the "Use device colors"
 * row; nothing else reads it.
 */
object DeviceColors {
    val isSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
}

/**
 * Reads the wallpaper accent palette: thirteen colours, T0 to T100 in the order of
 * [AccentPalette.Tones]. May throw, or return a short list; the resolver then draws the fixed blue
 * set. Called only on API 31+.
 */
fun interface AccentPaletteSource {
    fun read(context: Context): List<Color>
}

/** The platform's `system_accent1_*` palette. */
internal object SystemAccentPaletteSource : AccentPaletteSource {
    @RequiresApi(Build.VERSION_CODES.S)
    override fun read(context: Context): List<Color> =
        SystemAccent1Ids.map { Color(context.getColor(it)) }
}

/** `system_accent1_<n>` for T0 to T100: tone T is resource `n`, from 1000 down to 0. */
private val SystemAccent1Ids = intArrayOf(
    android.R.color.system_accent1_1000,
    android.R.color.system_accent1_900,
    android.R.color.system_accent1_800,
    android.R.color.system_accent1_700,
    android.R.color.system_accent1_600,
    android.R.color.system_accent1_500,
    android.R.color.system_accent1_400,
    android.R.color.system_accent1_300,
    android.R.color.system_accent1_200,
    android.R.color.system_accent1_100,
    android.R.color.system_accent1_50,
    android.R.color.system_accent1_10,
    android.R.color.system_accent1_0,
)

/**
 * The app's accent roles, light and dark: derived from the wallpaper palette when
 * [useDeviceColors] is on and the device supports it ([DeviceColors]), otherwise the fixed blue
 * set. The one place the app chooses between the two. `AppTheme` calls it once and provides the
 * result through [LocalAccentRoles]; screens read [CodeTheme.accentRoles].
 */
@Composable
fun rememberAccentRoles(useDeviceColors: Boolean): AccentRoles = rememberAccentRoles(
    useDeviceColors = useDeviceColors,
    supported = DeviceColors.isSupported,
    source = SystemAccentPaletteSource,
)

/**
 * [rememberAccentRoles] with the capability and the palette source passed in, so tests can run it
 * as an older device and count palette reads.
 *
 * Returns the fixed blue set before touching [source] when [supported] or [useDeviceColors] is
 * false. Otherwise reads the palette once per context and configuration: a wallpaper or theme
 * change that arrives as a new configuration reads it again without recreating the composition.
 * The appearance isn't a key; [CodeTheme.accentRoles] picks the column where it is read.
 */
@Composable
internal fun rememberAccentRoles(
    useDeviceColors: Boolean,
    supported: Boolean,
    source: AccentPaletteSource,
): AccentRoles {
    if (!supported || !useDeviceColors) return AccentRoles.Blue
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration, source) { readAccentRoles(context, source) }
}

/** Both columns derived from [source]'s palette, or the fixed blue set when the read fails. */
internal fun readAccentRoles(context: Context, source: AccentPaletteSource): AccentRoles {
    val colors = try {
        source.read(context)
    } catch (e: Exception) {
        Log.d("Accent palette read failed, drawing the fixed blue set: $e")
        return AccentRoles.Blue
    }
    val palette = AccentPalette.of(colors)
    if (palette == null) {
        Log.d("Accent palette has ${colors.size} colours or a translucent tone, drawing the fixed blue set")
        return AccentRoles.Blue
    }
    return AccentRoles.fromPalette(palette)
}
