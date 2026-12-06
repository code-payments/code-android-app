package com.getcode.theme.bleed

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.ImageBitmap
import com.getcode.theme.LocalCodeColors
import kotlinx.coroutines.withContext

/**
 * Provides [BleedPalette.current] for [image] to [content] in the current appearance, computing its
 * colour off the main thread and caching it under [key], which must change whenever the image's
 * pixels do. Until [key]'s colour resolves, or with a null [key] or [image], [content] keeps the
 * last colour this provider resolved, or the placeholder palette if none has; a resolve then fades
 * the palette in. Draws nothing itself.
 *
 * With [readNow], an [image] not yet cached is read on the spot rather than off the main thread, so
 * the first frame already has its colour and nothing fades: for a tiny image only, such as a cover's
 * decoded BlurHash standing in until its bytes load.
 */
@Composable
fun ProvideBleedPalette(
    key: String?,
    image: ImageBitmap?,
    settings: BleedSettings = BleedSettings.Default,
    cache: BleedColorCache = BleedColorCache.Shared,
    readNow: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = LocalCodeColors.current
    if (readNow && key != null && image != null) {
        // Before the read below, so the colour lands in the same frame.
        remember(key, image) { cache.seed(key, image) }
    }
    // The last colour this subtree resolved, held while a better image for the same subject (a
    // blurhash giving way to the real bytes) is still being read.
    var heldColor by remember { mutableStateOf<BleedRgb?>(null) }
    val color = key?.let { cache.color(it) } ?: heldColor
    val target = color?.let { cache.palette(it, settings, colors.isDark) } ?: BleedPalette.placeholder(colors)

    LaunchedEffect(key, image) {
        if (key == null || image == null) return@LaunchedEffect
        cache.resolve(key, image)?.let { heldColor = it }
    }

    CompositionLocalProvider(LocalBleedPalette provides fadedPalette(target, key), content = content)
}

/**
 * [target], faded in over iOS's 0.25 s ease-out when [key]'s colour resolves, even with animations
 * off. As on iOS, a switch to a key whose colour is already cached, and an appearance change, apply
 * at once: the new image and the rest of the screen change on that frame too.
 */
@Composable
private fun fadedPalette(target: BleedPalette, key: String?): BleedPalette {
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    var toKey by remember { mutableStateOf(key) }
    val progress = remember { Animatable(1f) }

    val fades = target.backgroundRgb != to.backgroundRgb && target.isDark == to.isDark && key == toKey
    LaunchedEffect(target, key) {
        toKey = key
        if (target == to) return@LaunchedEffect
        from = if (fades) BleedPalette.lerp(from, to, progress.value) else target
        to = target
        progress.snapTo(0f)
        if (fades) {
            // A colour fade, not movement, so it keeps its duration when animations are off.
            withContext(FullDurationScale) { progress.animateTo(1f, tween(durationMillis = 250, easing = EaseOut)) }
        } else {
            progress.snapTo(1f)
        }
    }

    return when {
        target != to && !fades -> target
        progress.value >= 1f -> to
        else -> BleedPalette.lerp(from, to, progress.value)
    }
}

private object FullDurationScale : MotionDurationScale {
    override val scaleFactor = 1f
}
