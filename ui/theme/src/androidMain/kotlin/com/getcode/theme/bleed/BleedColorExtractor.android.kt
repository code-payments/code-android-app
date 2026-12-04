package com.getcode.theme.bleed

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.max
import kotlin.math.roundToInt

// A hardware bitmap (Coil's default) can't be read on the CPU, and a full-size software copy of a
// 12 MP cover is 48 MB.
internal actual fun ImageBitmap.readable(maxWidth: Int): ImageBitmap {
    val bitmap = asAndroidBitmap()
    return if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.softwareCopy(maxWidth).asImageBitmap() else this
}

/**
 * A software copy of this bitmap no wider than [maxWidth]. A wider one is drawn down on the GPU first,
 * so only the small result is ever allocated on the CPU.
 */
internal fun Bitmap.softwareCopy(maxWidth: Int): Bitmap {
    if (width <= maxWidth) return argbCopy()
    val height = max(1, (height.toDouble() * maxWidth / width).roundToInt())
    val picture = Picture()
    picture.beginRecording(maxWidth, height)
        .drawBitmap(this, null, Rect(0, 0, maxWidth, height), Paint(Paint.FILTER_BITMAP_FLAG))
    picture.endRecording()
    // A picture of a hardware bitmap can only be drawn into a hardware bitmap.
    val drawn = Bitmap.createBitmap(picture, maxWidth, height, Bitmap.Config.HARDWARE)
    return try {
        drawn.argbCopy()
    } finally {
        drawn.recycle()
    }
}

private fun Bitmap.argbCopy(): Bitmap =
    checkNotNull(copy(Bitmap.Config.ARGB_8888, false)) { "A bitmap couldn't be copied to ARGB_8888" }
