package com.flipcash.app.accesskey

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale

/** Width over height of the exported Access Key image, as on iOS. */
private const val AccessKeyImageAspectRatio = 0.607f

/**
 * The Access Key image as every screen that shows it lays it out: as wide as its height allows at
 * the iOS aspect ratio, cropped to fill, and faded in once [bitmap] is ready. Give it the height to
 * fill with [modifier], for example `Modifier.weight(1f)` in a column.
 *
 * [scale] is read at draw time, for the long-press zoom on the screens that have one.
 */
@Composable
fun AccessKeyImage(
    bitmap: Bitmap?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    scale: () -> Float = { 1f },
) {
    val isVisible = remember { MutableTransitionState(false) }
    LaunchedEffect(bitmap) {
        isVisible.targetState = bitmap != null
    }

    Column(
        modifier = modifier
            .aspectRatio(AccessKeyImageAspectRatio, matchHeightConstraintsFirst = true)
            .fillMaxWidth(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AnimatedVisibility(
            visibleState = isVisible,
            enter = fadeIn(animationSpec = tween(300, 0)),
            exit = fadeOut(animationSpec = tween(300, 0)),
        ) {
            bitmap?.let {
                Image(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .graphicsLayer {
                            val s = scale()
                            scaleX = s
                            scaleY = s
                        },
                    bitmap = it.asImageBitmap(),
                    contentScale = ContentScale.Crop,
                    contentDescription = contentDescription,
                )
            }
        }
    }
}
