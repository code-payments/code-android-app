package com.flipcash.app.tipping

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.flipcash.app.theme.FlipcashPreview
import com.flipcash.app.tipping.internal.components.AVATAR_TAG
import com.flipcash.app.tipping.internal.components.TipChatRow
import com.flipcash.services.models.chat.ChatId
import com.flipcash.shared.chat.ui.ConversationReference
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.time.Clock

/**
 * The chat list's column (iOS RecipientRowMetrics): a 52dp avatar 20 from the edge, the title 12
 * past it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ChatListRowMetricsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `a chat row puts its title past a 52dp avatar column`() {
        composeRule.setContent {
            FlipcashPreview {
                Column(Modifier.width(360.dp)) {
                    TipChatRow(
                        chat = ConversationReference(
                            chatId = ChatId(byteArrayOf(1)),
                            displayName = "Grace Hopper",
                            lastMessagePreview = "Hi",
                            lastActivity = Clock.System.now(),
                        ),
                        onClick = {},
                    )
                }
            }
        }
        val avatar = composeRule.onNodeWithTag(AVATAR_TAG, useUnmergedTree = true)
        avatar.assertWidthIsEqualTo(52.dp)
        assertEquals(20.dp, avatar.getBoundsInRoot().left)
        val chatTitle = composeRule.onNodeWithText("Grace Hopper", useUnmergedTree = true).getBoundsInRoot().left
        assertEquals(84.dp, chatTitle)
    }
}
