package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.flipcash.shared.chat.ui.ChatMenuDefaults
import com.getcode.theme.CodeTheme

/**
 * The chat's backdrop: what sits [behind] a raised message, or the expanded request deck, is
 * darkened and blurred. Applied to each surface that goes behind, rather than drawn as a layer over
 * them, so the thing raised in front stays sharp wherever it sits in the tree.
 *
 * The dim is black at [BACKDROP_DIM] over what the surface draws, on every API level; it carries
 * the backdrop on its own. The blur is a light frost on top of it where the platform has one (API
 * 31+); below that `Modifier.blur` draws nothing and the dim reads the same (iOS chat v2's 0.1
 * material and 33% dim). The dim lands only where the surface draws, so a floating bar darkens its
 * controls and not the gap around them, and rows never stripe where their gaps meet.
 *
 * [animationSpec] runs 0 (sharp) to 1 (behind); a caller pairing the backdrop with a transition of
 * its own passes that transition's spec so the two move together.
 */
@Composable
internal fun Modifier.chatBackdrop(
    behind: Boolean,
    animationSpec: AnimationSpec<Float> = spring(),
): Modifier {
    val fraction by animateFloatAsState(
        targetValue = if (behind) 1f else 0f,
        animationSpec = animationSpec,
        label = "chatBackdrop",
    )
    val dim = CodeTheme.colors.scrim.copy(alpha = BACKDROP_DIM)
    // Unbounded: the rectangle treatment would clip the blur at each surface's own edges and leave
    // a hard seam between neighbouring rows.
    return blur(BACKDROP_BLUR * fraction, BlurredEdgeTreatment.Unbounded)
        // Offscreen only while dimming, so SrcAtop has the surface's own pixels to land on; at rest
        // the surface draws straight through, unclipped.
        .graphicsLayer {
            compositingStrategy = if (fraction > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
        .drawWithContent {
            drawContent()
            if (fraction > 0f) drawRect(dim, alpha = fraction, blendMode = BlendMode.SrcAtop)
        }
}

/**
 * The request deck's backdrop. In, it keeps the pace of the spring sharedBounds moves the card on.
 * Out, it runs stiffer: the pill lands in the app bar, which is behind the backdrop, and on the
 * matching spring the blur's tail would still be on the pill for a moment after it settles.
 */
internal fun deckBackdropSpec(expanded: Boolean): AnimationSpec<Float> =
    spring(stiffness = if (expanded) Spring.StiffnessMediumLow else Spring.StiffnessMedium)

private val BACKDROP_BLUR = 8.dp

/** How much black the backdrop lays over what is behind (iOS `ChatBackdrop.dimAlpha`). */
internal const val BACKDROP_DIM = ChatMenuDefaults.ScrimAlpha
