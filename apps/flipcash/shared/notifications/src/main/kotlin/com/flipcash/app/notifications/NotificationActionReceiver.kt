package com.flipcash.app.notifications

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.flipcash.app.auth.AuthManager
import com.flipcash.app.contacts.ContactResolver
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.services.user.UserManager
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_REPLY = "com.flipcash.app.notifications.ACTION_REPLY"
        const val ACTION_MARK_READ = "com.flipcash.app.notifications.ACTION_MARK_READ"
        const val KEY_CHAT_ID_HEX = "chat_id_hex"
        const val KEY_NOTIFICATION_ID = "notification_id"
        const val KEY_TEXT_REPLY = "key_text_reply"
    }

    @Inject lateinit var authManager: AuthManager
    @Inject lateinit var userManager: UserManager
    @Inject lateinit var chatCoordinator: ChatCoordinator
    @Inject lateinit var contactResolver: ContactResolver
    @Inject lateinit var notificationManager: NotificationManagerCompat

    override fun onReceive(context: Context, intent: Intent) {
        val handler = NotificationActionHandler(
            context = context,
            authManager = authManager,
            userManager = userManager,
            chatCoordinator = chatCoordinator,
            contactResolver = contactResolver,
            notificationManager = notificationManager,
        )
        val pendingResult = goAsync()

        GlobalScope.launch {
            try {
                handler.handle(intent)
            } catch (e: Exception) {
                trace(tag = "NotificationActionReceiver", message = "Action failed: ${e.message}", type = TraceType.Error)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
