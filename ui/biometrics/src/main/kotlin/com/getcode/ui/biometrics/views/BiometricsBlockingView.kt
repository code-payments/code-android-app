package com.getcode.ui.biometrics.views

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.getcode.theme.CodeTheme
import com.getcode.ui.biometrics.BiometricsState
import com.getcode.ui.biometrics.R
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonSize

@Composable
fun BiometricsBlockingView(
    modifier: Modifier = Modifier,
    state: BiometricsState,
) {
    AnimatedVisibility(
        visible = state.isLocked,
        enter = fadeIn(),
        exit = fadeOut()
    ) {
        Surface(
            modifier = modifier,
            color = CodeTheme.colors.brand.copy(alpha = 0.87f),
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                FlipcashButton(
                    onClick = { state.request() },
                    text = stringResource(id = R.string.action_unlockCode),
                    size = FlipcashButtonSize.Compact,
                )
            }
        }
    }
}