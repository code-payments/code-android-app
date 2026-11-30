package com.flipcash.app.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.notifications.R

/**
 * The reply and mark-as-read actions on a chat notification. The first post and every re-post
 * from [NotificationActionHandler] build them here, so they stay the same.
 */
internal object ChatNotificationActions {

    @OptIn(ExperimentalStdlibApi::class)
    fun reply(context: Context, chatId: ChatId, notificationId: Int): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT_REPLY)
            .setLabel(context.getString(R.string.notification_action_reply))
            .build()

        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_REPLY
            putExtra(NotificationActionReceiver.KEY_CHAT_ID_HEX, chatId.bytes.toHexString())
            putExtra(NotificationActionReceiver.KEY_NOTIFICATION_ID, notificationId)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            chatId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )

        return NotificationCompat.Action.Builder(
            R.drawable.ic_reply,
            context.getString(R.string.notification_action_reply),
            pendingIntent,
        )
            .addRemoteInput(remoteInput)
            // Android Auto and Wear OS look an action up by its semantic action.
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
    }

    @OptIn(ExperimentalStdlibApi::class)
    fun markAsRead(context: Context, chatId: ChatId): NotificationCompat.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_MARK_READ
            putExtra(NotificationActionReceiver.KEY_CHAT_ID_HEX, chatId.bytes.toHexString())
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            chatId.hashCode() + 1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Action.Builder(
            R.drawable.ic_mark_read,
            context.getString(R.string.notification_action_mark_as_read),
            pendingIntent,
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }
}
