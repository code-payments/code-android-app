package com.flipcash.app.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import org.jetbrains.compose.resources.painterResource
import androidx.compose.ui.unit.dp
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.ic_device_frame
import com.flipcash.core.resources.ic_screen_frame
import com.getcode.theme.CodeTheme
import com.flipcash.core.resources.ic_device_frame_light

@Composable
fun ScreenFrame(
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopCenter,
    contents: @Composable () -> Unit,
) {
    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        Image(
            painter = painterResource(Res.drawable.ic_screen_frame),
            contentDescription = "",
        )
        Box(
            modifier = Modifier
                .matchParentSize()
                .clip(RoundedCornerShape(35.dp)),
            contentAlignment = contentAlignment,
        ) {
            contents()
        }
    }
}

@Composable
fun DeviceFrame(
    modifier: Modifier = Modifier,
    clipToFrame: Boolean = true,
    contentAlignment: Alignment = Alignment.TopCenter,
    contents: @Composable () -> Unit,
) {
    Box(modifier = modifier, contentAlignment = Alignment.TopCenter) {
        Image(
            // In light the bezel fades out at the bottom instead of darkening (iOS's DeviceFrame-light).
            painter = painterResource(
                if (CodeTheme.colors.isDark) Res.drawable.ic_device_frame else Res.drawable.ic_device_frame_light
            ),
            contentDescription = "",
        )
        // Inner viewport clipped to frame edge
        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(top = 10.dp)
                .then(
                    if (clipToFrame) Modifier.clip(RoundedCornerShape(42.dp)) else Modifier
                ),
            contentAlignment = contentAlignment,
        ) {
            contents()
        }
    }
}