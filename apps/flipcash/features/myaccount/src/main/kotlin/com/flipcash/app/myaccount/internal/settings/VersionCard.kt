package com.flipcash.app.myaccount.internal.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.frostedCardTint
import com.flipcash.app.theme.textMuted
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.tooling.preview.PreviewWrapper
import com.flipcash.app.theme.FlipcashThemeWrapper
import com.flipcash.core.R
import com.flipcash.shared.common.ui.profile.ProfileActionButton
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.CapsuleProgressBar
import com.getcode.ui.core.noRippleClickable

/**
 * The compact version card at the foot of You. Inline it is outlined, a 1dp row-separator stroke
 * with no fill, and takes the version-tap beta toggle ([onClick]); pinned (a
 * [VersionCardState.pinned] state) it draws its own glass over the list and takes no taps.
 */
@Composable
internal fun VersionCard(
    state: VersionCardState,
    versionName: String,
    versionCode: Int,
    releaseTrack: String,
    onClick: () -> Unit,
    onUpdate: () -> Unit,
    onRestart: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    val shape = if (state.pinned) RoundedCornerShape(12.dp) else CodeTheme.shapes.medium
    val surface = if (state.pinned) {
        Modifier.pinnedGlass(hazeState, shape)
    } else {
        Modifier
            .clip(shape)
            .border(1.dp, CodeTheme.colors.rowSeparator, shape)
            .noRippleClickable(onClick = onClick)
    }
    val build = stringResource(
        R.string.subtitle_versionCardBuild,
        versionCode,
        if (state == VersionCardState.Debug) "" else releaseTrack,
    )

    // Pinned heights and offsets are the Figma frames' (11455:184, 11455:198, 11479:13510).
    val hasBar = state is VersionCardState.Downloading || state is VersionCardState.Ready
    val pinnedHeight = if (state is VersionCardState.Ready) 78.dp else 70.dp
    val pinnedTop = when (state) {
        is VersionCardState.Downloading -> 15.dp
        is VersionCardState.Ready -> 11.dp
        else -> 0.dp
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(surface)
            // Inline, the frame's 70dp is a floor so larger text grows the card.
            .then(if (state.pinned) Modifier.height(pinnedHeight) else Modifier.heightIn(min = 70.dp)),
        contentAlignment = if (state.pinned) Alignment.TopStart else Alignment.CenterStart,
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (state.pinned) {
                    Modifier.padding(top = pinnedTop, start = 16.dp, end = 16.dp)
                } else {
                    Modifier.padding(horizontal = 16.dp, vertical = CodeTheme.dimens.grid.x3)
                },
            )
            .then(if (state.pinned && !hasBar) Modifier.fillMaxHeight() else Modifier),
        verticalArrangement = if (state.pinned && !hasBar) Arrangement.Center else Arrangement.Top,
    ) {
        Row(verticalAlignment = if (state is VersionCardState.Downloading) Alignment.Top else Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                val (title, caption, captionColor) = when (state) {
                    VersionCardState.Debug,
                    VersionCardState.UpToDate -> Triple(
                        stringResource(R.string.title_versionCard, versionName),
                        build,
                        CodeTheme.colors.textSecondary,
                    )
                    is VersionCardState.Available -> Triple(
                        stringResource(R.string.title_versionCard, versionName),
                        state.versionName?.let { stringResource(R.string.subtitle_versionAvailable, it) }
                            ?: stringResource(R.string.title_newVersionAvailable),
                        CodeTheme.colors.textSuccess,
                    )
                    is VersionCardState.Downloading -> Triple(
                        state.versionName?.let { stringResource(R.string.title_updateDownloading, it) }
                            ?: stringResource(R.string.title_updateDownloadingUnnamed),
                        build,
                        CodeTheme.colors.textSecondary,
                    )
                    is VersionCardState.Ready -> Triple(
                        state.versionName?.let { stringResource(R.string.title_updateReadyNamed, it) }
                            ?: stringResource(R.string.title_updateReady),
                        stringResource(R.string.subtitle_restartToFinishUpdating),
                        CodeTheme.colors.textSecondary,
                    )
                }
                Text(text = title, style = CodeTheme.typography.textSmall, color = CodeTheme.colors.textMain)
                Text(
                    modifier = Modifier.padding(top = CodeTheme.dimens.grid.x1),
                    text = caption,
                    style = CodeTheme.typography.caption,
                    color = captionColor,
                )
            }
            when (state) {
                VersionCardState.Debug -> Text(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(CodeTheme.colors.fillControl)
                        .padding(horizontal = CodeTheme.dimens.grid.x2, vertical = CodeTheme.dimens.grid.x1),
                    text = stringResource(R.string.label_debugBuild),
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textSecondary,
                )
                VersionCardState.UpToDate -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
                ) {
                    // The check is the shared asset, not the string's text character (D78).
                    Text(
                        text = stringResource(R.string.label_upToDate).removeSuffix("✓").trimEnd(),
                        style = CodeTheme.typography.caption,
                        color = CodeTheme.colors.textSecondary,
                    )
                    Icon(
                        modifier = Modifier.size(12.dp),
                        painter = painterResource(R.drawable.ic_check),
                        contentDescription = null,
                        tint = CodeTheme.colors.textSecondary,
                    )
                }
                is VersionCardState.Available -> ProfileActionButton(
                    modifier = Modifier.widthIn(min = 86.dp),
                    text = stringResource(R.string.action_update),
                    onClick = onUpdate,
                )
                is VersionCardState.Downloading -> Text(
                    text = "${(state.fraction * 100).toInt()}%",
                    style = CodeTheme.typography.caption,
                    color = CodeTheme.colors.textMuted(darkAlpha = 0.5f),
                )
                is VersionCardState.Ready -> ProfileActionButton(
                    modifier = Modifier.widthIn(min = 86.dp),
                    text = stringResource(R.string.action_restart),
                    onClick = onRestart,
                    contentColor = CodeTheme.colors.textSuccess,
                )
            }
        }
    }
    when (state) {
        is VersionCardState.Downloading -> CapsuleProgressBar(
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            fraction = state.fraction,
            // The text colour while partial: a green partial bar reads as done.
            color = CodeTheme.colors.textMain,
            height = 4.dp,
        )
        is VersionCardState.Ready -> CapsuleProgressBar(
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            fraction = 1f,
            color = CodeTheme.colors.success,
            height = 4.dp,
        )
        else -> Unit
    }
    }
}

/**
 * Figma pinned card: a frosted tint over a Haze blur ([frostedCardTint]: #1C1C1D at 62% in dark,
 * white at 80% in light) with a 1dp row-separator stroke (white 10% in dark).
 */
@Composable
private fun Modifier.pinnedGlass(hazeState: HazeState?, shape: Shape): Modifier {
    val tint = CodeTheme.colors.frostedCardTint
    val backdrop = CodeTheme.colors.backgroundMain
    val fill = if (hazeState != null) {
        val style = remember(backdrop) {
            HazeBlurStyle {
                blurRadius(24.dp)
                backgroundColor(backdrop)
                colorEffects(listOf(HazeColorEffect.tint(tint)))
            }
        }
        Modifier.hazeBlur(HazeInput.Sources(hazeState), style)
    } else {
        Modifier.background(tint.compositeOver(backdrop), shape)
    }
    return this.clip(shape).then(fill).border(1.dp, CodeTheme.colors.rowSeparator, shape)
}

@Preview
@PreviewWrapper(FlipcashThemeWrapper::class)
@Composable
private fun Preview_VersionCard() {
    Column(
        modifier = Modifier.padding(CodeTheme.dimens.inset),
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
    ) {
        listOf(
            VersionCardState.UpToDate,
            VersionCardState.Debug,
            VersionCardState.Available("2026.10.4"),
            VersionCardState.Downloading("2026.10.4", 0.62f),
            VersionCardState.Ready("2026.10.4"),
        ).forEach {
            VersionCard(it, "2026.10.3", 4824, "", onClick = {}, onUpdate = {}, onRestart = {})
        }
    }
}
