package com.flipcash.app.tipping

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tipping.internal.components.TipChatRow
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ui.ConversationReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

/**
 * Renders the top of the chat list (the Archived row over chats read and unread, a long preview,
 * and an older chat) to `build/screenshots/chat_list_rows.png`, to set beside iOS's
 * TipConversationsScreen. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h900dp-xhdpi")
class ChatListRowsScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun rendersArchivedRowOverChats() {
        val now = Clock.System.now()
        val rows = listOf(
            ConversationReference(
                chatId = ChatId(byteArrayOf(1)),
                displayName = "Grace Hopper",
                lastMessagePreview = "Sent you $5.00 in Dollars",
                lastActivity = now,
                unreadCount = 2,
            ),
            ConversationReference(
                chatId = ChatId(byteArrayOf(2)),
                title = "Dinner Club",
                isGroup = true,
                lastMessagePreview = "Chloe: the place on 5th has a table at eight if everyone can make it, otherwise Thursday",
                lastActivity = now - 3.days,
            ),
            ConversationReference(
                chatId = ChatId(byteArrayOf(3)),
                displayName = "Moony",
                lastMessagePreview = "Agreed!",
                lastActivity = now - 40.days,
            ),
        )
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashPreview(showBackground = true) {
                Column(Modifier.width(360.dp)) {
                    ArchivedRow(count = 3, onClick = {})
                    rows.forEachIndexed { i, chat ->
                        TipChatRow(chat = chat, showDivider = i < rows.lastIndex, onClick = {})
                    }
                }
            }
        }
        repeat(10) { composeRule.mainClock.advanceTimeByFrame() }
        capture("chat_list_rows.png")
    }

    private fun capture(name: String) {
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val outDir = File("build/screenshots").apply { mkdirs() }
        val file = File(outDir, name)
        file.outputStream().use { bitmap.trimmed().compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath}")
    }

    private fun Bitmap.trimmed(): Bitmap {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        var left = width; var top = height; var right = -1; var bottom = -1
        for (y in 0 until height) for (x in 0 until width) {
            if (pixels[y * width + x] ushr 24 == 0) continue
            if (x < left) left = x
            if (x > right) right = x
            if (y < top) top = y
            if (y > bottom) bottom = y
        }
        if (right < left || bottom < top) return this
        return Bitmap.createBitmap(this, left, top, right - left + 1, bottom - top + 1)
    }
}
