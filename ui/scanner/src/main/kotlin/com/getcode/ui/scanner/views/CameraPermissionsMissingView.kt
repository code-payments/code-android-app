package com.getcode.ui.scanner.views

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.scanner.R

@Composable
fun CameraPermissionsMissingView(
    modifier: Modifier = Modifier,
    backgroundColor: Color = CodeTheme.colors.backgroundMain,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier.background(backgroundColor),
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.fillMaxWidth(0.85f)) {
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 30.dp),
                style = CodeTheme.typography.textMedium.copy(textAlign = TextAlign.Center),
                text = stringResource(R.string.subtitle_allowCameraAccess)
            )
            FlipcashButton(
                onClick = onClick,
                modifier = Modifier.align(Alignment.CenterHorizontally),
                text = stringResource(id = R.string.action_allowCameraAccess),
                size = FlipcashButtonSize.Compact,
            )
        }
    }

}