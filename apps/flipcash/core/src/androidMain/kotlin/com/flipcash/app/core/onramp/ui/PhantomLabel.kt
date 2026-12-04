package com.flipcash.app.core.onramp.ui

import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.material3.ButtonColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.getcode.ui.components.button.FlipcashButtonDefaults
import com.getcode.ui.components.button.FlipcashButtonStyle

typealias AnnotatedButtonLabel = Pair<AnnotatedString, Map<String, InlineTextContent>>

@Composable
fun buildPhantomButtonLabel(
    prefix: String,
    isEnabled: Boolean = true,
    colors: ButtonColors = FlipcashButtonDefaults.colors(FlipcashButtonStyle.Filled),
): AnnotatedButtonLabel {
    return buildExternalWalletButtonLabel(prefix, OnRampProvider.Phantom, isEnabled = isEnabled, colors = colors)
}