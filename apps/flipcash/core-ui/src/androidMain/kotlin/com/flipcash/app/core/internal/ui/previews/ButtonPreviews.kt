package com.flipcash.app.core.internal.ui.previews

import android.R
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.paint
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.onramp.ui.buildExternalWalletButtonLabel
import com.flipcash.app.core.ui.buildNotifyButtonLabel
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.services.internal.model.thirdparty.OnRampProvider
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonStyle


@Composable
private fun Buttons() {
    val styles = listOf(
        "Filled" to FlipcashButtonStyle.Filled,
        "Subtle" to FlipcashButtonStyle.Subtle,
        "Filled05" to FlipcashButtonStyle.Filled05,
        "TextLink" to FlipcashButtonStyle.TextLink,
    )
    for ((name, style) in styles) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            FlipcashButton(
                modifier = Modifier.weight(1f),
                onClick = {},
                text = name,
                style = style,
            )
            FlipcashButton(
                modifier = Modifier.weight(1f),
                onClick = {},
                text = name,
                style = style,
                enabled = false,
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        FlipcashButton(
            modifier = Modifier.weight(1f),
            onClick = {},
            text = "Loading",
            enabled = false,
            isLoading = true,
        )
        FlipcashButton(
            modifier = Modifier.weight(1f),
            onClick = {},
            text = "Success",
            enabled = false,
            isSuccess = true,
        )
    }

    with(
        buildExternalWalletButtonLabel(
            "Confirm in",
            provider = OnRampProvider.Phantom,
        )
    ) {
        FlipcashButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {},
            text = first,
            inlineContent = second,
        )
    }

    with(
        buildExternalWalletButtonLabel(
            "Confirm in",
            provider = OnRampProvider.Phantom,
            isEnabled = false,
        )
    ) {
        FlipcashButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {},
            enabled = false,
            text = first,
            inlineContent = second,
        )
    }

    with(buildNotifyButtonLabel()) {
        FlipcashButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = {},
            enabled = false,
            text = first,
            inlineContent = second,
        )
    }
}

@Preview
@Composable
private fun ButtonPreviewsOnBackground() {
    FlipcashPreview {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .background(CodeTheme.colors.backgroundMain),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Buttons()
        }
    }
}

@Preview
@Composable
private fun ButtonPreviewsOnBrandLight() {
    FlipcashPreview {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .background(CodeTheme.colors.brandLight),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Buttons()
        }
    }
}

@Preview
@Composable
private fun ButtonPreviewsOnSuccess() {
    FlipcashPreview {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .background(CodeTheme.colors.bannerSuccess),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Buttons()
        }
    }
}

@Preview
@Composable
private fun ButtonPreviewsOnImage() {
    FlipcashPreview {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .paint(
                    painter = painterResource(R.drawable.ic_menu_always_landscape_portrait),
                    contentScale = ContentScale.Crop
                ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Buttons()
        }
    }
}