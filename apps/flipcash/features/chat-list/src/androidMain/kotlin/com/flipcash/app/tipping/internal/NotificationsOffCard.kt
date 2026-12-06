package com.flipcash.app.tipping.internal

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_dismiss
import com.flipcash.core.resources.subtitle_notificationsOffCard
import com.flipcash.core.resources.title_notificationStatusOff
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.WarningCard
import org.jetbrains.compose.resources.stringResource

/**
 * The view model behind the "Notifications are off" card (spec B4), with the system setting read on
 * every resume. Call it from the screen, not from the card: the card is a lazy row, composed only
 * while on screen, and the resume check has to run while it is scrolled away too.
 */
@Composable
internal fun rememberNotificationsCard(): NotificationsCardViewModel {
    val viewModel = hiltViewModel<NotificationsCardViewModel>()
    val context = LocalContext.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        viewModel.onResumed(NotificationManagerCompat.from(context).areNotificationsEnabled())
    }
    return viewModel
}

/**
 * The "Notifications are off" card as a list row. Tapping it opens the app's notification settings;
 * the X hides it until the cadence's dismissal wait has passed. Whether it shows is
 * [NotificationsCardViewModel.isVisible], which the caller reads.
 */
@Composable
internal fun NotificationsOffCard(
    viewModel: NotificationsCardViewModel,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    WarningCard(
        // The row insets iOS gives the card: the screen inset at the sides, 8 above and below.
        modifier = modifier.padding(horizontal = CodeTheme.dimens.inset, vertical = 8.dp),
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

private fun Context.openAppNotificationSettings() {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
}
