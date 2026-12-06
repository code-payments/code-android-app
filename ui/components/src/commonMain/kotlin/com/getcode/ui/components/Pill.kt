package com.getcode.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.material.LocalContentColor
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import com.getcode.theme.CodeTheme
import com.getcode.theme.onPillGround
import com.getcode.theme.pillGround

@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    backgroundColor: Color = CodeTheme.colors.pillGround,
    contentColor: Color = CodeTheme.colors.onPillGround,
    shape: CornerBasedShape = CircleShape,
    textStyle: TextStyle = CodeTheme.typography.caption,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = CodeTheme.dimens.grid.x2,
        vertical = CodeTheme.dimens.grid.x1
    )
) {
    Pill(
        modifier = modifier,
        backgroundColor = backgroundColor,
        contentColor = contentColor,
        contentPadding = contentPadding,
        shape = shape,
        content = {
            Text(
                text = text,
                style = textStyle,
                color = contentColor
            )
        }
    )
}

@Composable
fun Pill(
    modifier: Modifier = Modifier,
    backgroundColor: Color = CodeTheme.colors.pillGround,
    contentColor: Color = CodeTheme.colors.onPillGround,
    shape: CornerBasedShape = CircleShape,
    contentPadding: PaddingValues = PaddingValues(
        horizontal = CodeTheme.dimens.grid.x2,
        vertical = CodeTheme.dimens.grid.x1
    ),
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .wrapContentSize()
            .clip(shape)
            .background(backgroundColor)
            .padding(contentPadding)
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            content()
        }
    }
}