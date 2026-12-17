package com.flipcash.app.menu

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flipcash.features.menu.R
import com.getcode.theme.CodeTheme

/** The camera badge's sizes: on You's 112dp avatar, and on the Money avatar's 44dp ring. */
enum class OwnProfilePhotoBadgeSize(val disc: Dp, val icon: Dp, val border: Dp) {
    You(disc = 36.dp, icon = 20.dp, border = 3.dp),
    Money(disc = 20.dp, icon = 12.dp, border = 2.dp),
}

/**
 * The camera badge on an avatar with no photo (D38, D76): the glyph in the page colour on a
 * main-text disc, ringed in the page colour so it reads as cut out of the avatar. Mirrors iOS
 * `ProfilePhotoBadge`. It draws only; the caller decides whether it takes a tap.
 */
@Composable
fun OwnProfilePhotoBadge(size: OwnProfilePhotoBadgeSize, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .testTag("you-photo-badge")
            .size(size.disc)
            .clip(CircleShape)
            .background(CodeTheme.colors.textMain)
            .border(size.border, CodeTheme.colors.backgroundMain, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_central_camera_1),
            contentDescription = null,
            tint = CodeTheme.colors.backgroundMain,
            modifier = Modifier.size(size.icon),
        )
    }
}
