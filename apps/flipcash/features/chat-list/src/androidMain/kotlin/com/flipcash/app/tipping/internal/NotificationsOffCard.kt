package com.flipcash.app.tipping.internal

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_dismiss
import com.flipcash.core.resources.subtitle_notificationsOffCard
import com.flipcash.core.resources.title_notificationStatusOff
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.WarningCard
import org.jetbrains.compose.resources.stringResource

/**
 * The "Notifications are off" card (spec B4). Tapping it opens the app's notification settings; the
 * X hides it until the cadence's dismissal wait has passed. It draws nothing while notifications
 * are on or the Access Key prompt is holding push asks.
 */
@Composable
internal fun NotificationsOffCard(modifier: Modifier = Modifier) {
    val viewModel = hiltViewModel<NotificationsCardViewModel>()
    val context = LocalContext.current
    val visible by viewModel.isVisible.collectAsStateWithLifecycle()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onResumed(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Box(Modifier.padding(horizontal = CodeTheme.dimens.inset, vertical = CodeTheme.dimens.grid.x1)) {
            WarningCard(
                title = stringResource(Res.string.title_notificationStatusOff),
                subtitle = stringResource(Res.string.subtitle_notificationsOffCard),
                dismissLabel = stringResource(Res.string.action_dismiss),
                onClick = {
                    viewModel.onTapped()
                    context.openAppNotificationSettings()
                },
                onDismiss = viewModel::dismiss,
            )
        }
    }
}

private fun Context.openAppNotificationSettings() {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
}
