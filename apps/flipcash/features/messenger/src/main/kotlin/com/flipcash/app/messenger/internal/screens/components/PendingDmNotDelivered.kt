package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.testTag
import com.flipcash.features.messenger.R
import com.getcode.theme.CodeTheme

internal const val PENDING_DM_NOT_DELIVERED_TAG = "pending_dm_not_delivered"

/**
 * The line above the composer after a first send could not start the chat. The draft is still in
 * the field; tapping the line sends it again under the same idempotency key (see PendingDmStart).
 * It fades with no movement, so there is nothing to drop for reduced motion.
 */
@Composable
internal fun PendingDmNotDelivered(
    visible: Boolean,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(NOT_DELIVERED_FADE_MILLIS)),
        exit = fadeOut(tween(NOT_DELIVERED_FADE_MILLIS)),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag(PENDING_DM_NOT_DELIVERED_TAG)
                .clickable(role = Role.Button, onClick = onRetry)
                .padding(horizontal = CodeTheme.dimens.inset, vertical = CodeTheme.dimens.grid.x2),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Text(
                text = stringResource(R.string.label_chatReceipt_notSent),
                style = CodeTheme.typography.caption.copy(fontWeight = FontWeight.Bold),
                color = CodeTheme.colors.textError,
            )
        }
    }
}

private const val NOT_DELIVERED_FADE_MILLIS = 100
