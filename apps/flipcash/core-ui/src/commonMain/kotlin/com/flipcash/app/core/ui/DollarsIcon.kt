package com.flipcash.app.core.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.ic_coin_dollars
import com.flipcash.core.resources.ic_coin_dollars_light
import com.getcode.theme.CodeTheme
import org.jetbrains.compose.resources.painterResource

/** Tags the bundled Dollars coin that stands in for a Dollars icon the token cache has no image for. */
const val DOLLARS_FALLBACK_ICON_TAG = "dollars-fallback-icon"

/**
 * The Dollars logo. [image] is what the token cache holds for the Dollars mint; `Token.usdf` is a
 * constant built with no image, so it can't be the source, and an empty URL would draw [TokenIcon]'s
 * person placeholder. With no usable [image], or one that fails to load (offline, a dead URL), this draws
 * the gold Dollars coin the app bundles ([ConversionGraphic]'s), in the rendition drawn for the page's
 * brightness.
 */
@Composable
fun DollarsIcon(image: Any?, modifier: Modifier = Modifier) {
    var failed by remember(image) { mutableStateOf(false) }
    val usable = image != null && !(image is String && image.isBlank()) && !failed
    if (usable) {
        AsyncImage(
            modifier = Modifier.clip(CircleShape).then(modifier),
            model = ImageRequest.Builder(LocalPlatformContext.current)
                .data(image)
                .crossfade(false)
                .build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onError = { failed = true },
        )
    } else {
        Box(modifier = Modifier.clip(CircleShape).then(modifier)) {
            Image(
                modifier = Modifier.fillMaxSize().testTag(DOLLARS_FALLBACK_ICON_TAG),
                painter = painterResource(
                    if (CodeTheme.colors.isDark) Res.drawable.ic_coin_dollars else Res.drawable.ic_coin_dollars_light,
                ),
                contentDescription = null,
                contentScale = ContentScale.Crop,
            )
        }
    }
}
