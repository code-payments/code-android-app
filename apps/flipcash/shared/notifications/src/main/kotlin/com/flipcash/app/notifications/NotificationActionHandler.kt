package com.flipcash.app.notifications

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import com.flipcash.app.auth.AuthManager
import com.flipcash.app.contacts.ContactResolver
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.notifications.R
import com.getcode.utils.TraceType
import com.getcode.utils.trace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds

/**
 * What [NotificationActionReceiver] does with a tapped action, kept apart from the receiver so it
 * runs without Hilt in a test.
 */
internal class NotificationActionHandler(
    private val context: Context,
    private val authManager: AuthManager,
    private val userManager: UserManager,
    private val chatCoordinator: ChatCoordinator,
    private val contactResolver: ContactResolver,
    private val notificationManager: NotificationManagerCompat,
) {

    suspend fun handle(intent: Intent) {
        val chatIdHex = intent.getStringExtra(NotificationActionReceiver.KEY_CHAT_ID_HEX) ?: return
        val chatId = ChatId(chatIdHex)

        // Offline, a send or a mark-as-read can wait on the network for longer than the receiver
        // may run. A reply cut off here fails like any other, and the reply action comes back.
        withTimeoutOrNull(ACTION_TIMEOUT) { act(intent, chatId) } ?: run {
            trace(tag = TAG, message = "Gave up on ${intent.action}: it did not finish in $ACTION_TIMEOUT", type = TraceType.Error)
            if (intent.action == NotificationActionReceiver.ACTION_REPLY) repost(intent, chatId, reply = null)
        }
    }

    private suspend fun act(intent: Intent, chatId: ChatId) {
        if (!awaitSession()) {
            trace(tag = TAG, message = "Gave up on ${intent.action}: sign-in did not finish", type = TraceType.Error)
            // The reply field shows a spinner until the notification is posted again.
            if (intent.action == NotificationActionReceiver.ACTION_REPLY) repost(intent, chatId, reply = null)
            return
        }

        when (intent.action) {
            NotificationActionReceiver.ACTION_REPLY -> handleReply(intent, chatId)
            NotificationActionReceiver.ACTION_MARK_READ -> chatCoordinator.markAsRead(chatId)
        }
    }

    /**
     * Whether there is a signed-in session to act in, waiting up to [SESSION_TIMEOUT] for one.
     * [AuthManager.init] calls back only when sign-in succeeds, so without the bound a failed soft
     * login, or no account on the device, waited forever.
     */
    private suspend fun awaitSession(): Boolean {
        if (userManager.accountCluster != null) return true
        return withTimeoutOrNull(SESSION_TIMEOUT) {
            suspendCancellableCoroutine { continuation ->
                authManager.init { if (continuation.isActive) continuation.resume(Unit) }
            }
        } != null
    }

    private suspend fun handleReply(intent: Intent, chatId: ChatId) {
        val replyText = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(NotificationActionReceiver.KEY_TEXT_REPLY)
            ?.toString()
            ?: return

        val sent = try {
            chatCoordinator.sendMessage(chatId, replyText)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
        sent.onFailure {
            trace(tag = TAG, message = "Reply send failed: ${it.message}", type = TraceType.Error)
        }

        // Posted on failure too: it ends the spinner and puts the reply action back to try again.
        repost(intent, chatId, reply = replyText.takeIf { sent.isSuccess })
    }

    /**
     * Posts the chat's notification again, adding [reply] as the viewer's line when it was sent.
     * Keeps the tap target and group of the notification on screen.
     */
    private fun repost(intent: Intent, chatId: ChatId, reply: String?) {
        val notificationId = intent.getIntExtra(NotificationActionReceiver.KEY_NOTIFICATION_ID, chatId.hashCode())
        val active = notificationManager.activeNotifications
            .firstOrNull { it.id == notificationId }
            ?.notification

        val selfPerson = buildSelfPerson(context, userManager.profile, contactResolver)
        val style = active?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
            // Nothing on screen to restore when the reply did not send.
            ?: if (reply != null) NotificationCompat.MessagingStyle(selfPerson) else return

        if (reply != null) style.addMessage(reply, System.currentTimeMillis(), selfPerson)

        val updated = NotificationCompat.Builder(context, active?.channelId ?: NotificationChannels.CHANNEL_CHAT)
            .setSmallIcon(R.drawable.flipcash_logo)
            .setColor(context.getColor(R.color.notification_color))
            .setStyle(style)
            .setContentIntent(active?.contentIntent)
            .setGroup(active?.group)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
            // An update for the viewer's own action, so it must not sound again.
            .setOnlyAlertOnce(true)
            .addAction(ChatNotificationActions.reply(context, chatId, notificationId))
            .addAction(ChatNotificationActions.markAsRead(context, chatId))
            .setAutoCancel(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) return

        notificationManager.notify(notificationId, updated)
    }

    private companion object {
        const val TAG = "NotificationActionReceiver"

        // Inside the roughly 10 seconds the goAsync() docs give a receiver before it is treated as
        // not responding.
        val ACTION_TIMEOUT = 9.seconds

        // A soft login slower than this gives up, and the reply can be sent again. It ends before
        // ACTION_TIMEOUT so its own failure is the one traced.
        val SESSION_TIMEOUT = 8.seconds
    }
}
