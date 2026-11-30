package com.flipcash.app.notifications

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import com.flipcash.app.auth.AuthManager
import com.flipcash.app.contacts.ContactResolver
import com.flipcash.services.models.chat.ChatId
import com.flipcash.services.user.UserManager
import com.flipcash.shared.chat.ChatCoordinator
import com.flipcash.shared.notifications.R
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
@OptIn(ExperimentalStdlibApi::class)
class NotificationActionHandlerTest {

    private val context = RuntimeEnvironment.getApplication()
    private val notificationManager = NotificationManagerCompat.from(context)
    private val chatId = ChatId(ByteArray(32) { 7 })
    private val notificationId = 42

    private val authManager = mockk<AuthManager>()
    private val userManager = mockk<UserManager>()
    private val chatCoordinator = mockk<ChatCoordinator>()
    private val contactResolver = mockk<ContactResolver>()

    private val handler = NotificationActionHandler(
        context = context,
        authManager = authManager,
        userManager = userManager,
        chatCoordinator = chatCoordinator,
        contactResolver = contactResolver,
        notificationManager = notificationManager,
    )

    init {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        every { userManager.accountCluster } returns mockk()
        every { userManager.profile } returns null
        every { contactResolver.resolveOwnPhotoBytes(any()) } returns null
    }

    @Test
    fun `a reply that fails to send re-posts the notification so it can be retried`() = runTest {
        postIncomingMessage()
        coEvery { chatCoordinator.sendMessage(chatId, "hi", any(), any()) } returns
            Result.failure(IllegalStateException("offline"))

        handler.handle(replyIntent("hi"))

        // Re-posting is what ends the system's sending spinner on the reply field. The reply is
        // not added, and the reply action is back so it can be sent again.
        val reposted = activeNotification()
        assertEquals(listOf("hello"), messagesOf(reposted))
        assertEquals(listOf(context.getString(R.string.notification_action_reply), context.getString(R.string.notification_action_mark_as_read)), reposted.actions.map { it.title.toString() })
    }

    @Test
    fun `a reply that sends keeps the notification's tap target`() = runTest {
        val tapTarget = postIncomingMessage()
        coEvery { chatCoordinator.sendMessage(chatId, "hi", any(), any()) } returns Result.success(mockk())

        handler.handle(replyIntent("hi"))

        val reposted = activeNotification()
        assertEquals(listOf("hello", "hi"), messagesOf(reposted))
        assertSame(tapTarget, reposted.contentIntent)
    }

    @Test
    fun `an action gives up when sign-in never finishes`() = runTest(timeout = 10.seconds) {
        // AuthManager.init calls back only on success. A failed soft login, or no account on the
        // device, never calls it, so the receiver's pending broadcast was never finished.
        every { userManager.accountCluster } returns null
        every { authManager.init(any()) } just runs
        postIncomingMessage()

        handler.handle(replyIntent("hi"))

        coVerify(exactly = 0) { chatCoordinator.sendMessage(any(), any(), any(), any()) }
        // A reply typed before sign-in gave up still needs its spinner stopped.
        assertEquals(2, activeNotification().actions.size)
    }

    @Test
    fun `a reply whose send never returns gives up and can be sent again`() = runTest(timeout = 10.seconds) {
        // Offline, a send can wait on the network for longer than the receiver may run.
        coEvery { chatCoordinator.sendMessage(chatId, "hi", any(), any()) } coAnswers { awaitCancellation() }
        postIncomingMessage()

        handler.handle(replyIntent("hi"))

        val reposted = activeNotification()
        assertEquals(listOf("hello"), messagesOf(reposted))
        assertEquals(2, reposted.actions.size)
    }

    /** Posts an incoming message the way [NotificationService] does, and returns its tap target. */
    private fun postIncomingMessage(): PendingIntent {
        val tapTarget = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        val style = NotificationCompat.MessagingStyle(Person.Builder().setName("me").build())
            .addMessage("hello", 1_000L, Person.Builder().setName("them").setKey("them").build())
        val notification = NotificationCompat.Builder(context, NotificationChannels.CHANNEL_CHAT)
            .setSmallIcon(R.drawable.flipcash_logo)
            .setStyle(style)
            .setContentIntent(tapTarget)
            .build()
        notificationManager.notify(notificationId, notification)
        return tapTarget
    }

    private fun replyIntent(text: String): Intent {
        val intent = Intent(NotificationActionReceiver.ACTION_REPLY).apply {
            putExtra(NotificationActionReceiver.KEY_CHAT_ID_HEX, chatId.bytes.toHexString())
            putExtra(NotificationActionReceiver.KEY_NOTIFICATION_ID, notificationId)
        }
        val results = Bundle().apply { putCharSequence(NotificationActionReceiver.KEY_TEXT_REPLY, text) }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionReceiver.KEY_TEXT_REPLY).build()),
            intent,
            results,
        )
        return intent
    }

    private fun activeNotification(): Notification =
        notificationManager.activeNotifications.single { it.id == notificationId }.notification

    private fun messagesOf(notification: Notification): List<String> =
        NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
            ?.messages.orEmpty().map { it.text.toString() }
}
