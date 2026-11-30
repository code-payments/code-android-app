package com.flipcash.app.notifications

import androidx.core.app.NotificationCompat
import com.flipcash.services.models.chat.ChatId
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Android Auto and Wear OS find a notification's reply and mark-read actions by semantic action. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class ChatNotificationActionsTest {

    private val context = RuntimeEnvironment.getApplication()
    private val chatId = ChatId(ByteArray(32) { 7 })

    @Test
    fun `the reply action is marked as a reply that opens no screen`() {
        val action = ChatNotificationActions.reply(context, chatId, notificationId = 42)

        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_REPLY, action.semanticAction)
        assertFalse(action.showsUserInterface)
    }

    @Test
    fun `the mark-as-read action is marked as such and opens no screen`() {
        val action = ChatNotificationActions.markAsRead(context, chatId)

        assertEquals(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ, action.semanticAction)
        assertFalse(action.showsUserInterface)
    }
}
