package com.flipcash.app.messenger.internal

import androidx.activity.ComponentActivity
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.flipcash.app.messenger.internal.screens.components.MessageRow
import com.flipcash.app.messenger.internal.screens.components.TranscriptAvatarTag
import com.flipcash.services.models.chat.MessageContent
import com.flipcash.shared.chat.models.ChatAction
import com.flipcash.shared.chat.models.ChatListItem
import com.flipcash.shared.chat.models.LocalChatActionHandler
import com.flipcash.shared.chat.models.SenderIdentity
import com.flipcash.shared.chat.models.SeparatorConfig
import kotlinx.coroutines.flow.flowOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.time.Instant

/**
 * The transcript avatar is the only way into the group avatar tray, and a UI driver reaches it by
 * resource id, since the picture has no text. Deleting the tag, or moving it off the clickable
 * node, fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1100dp-xhdpi")
class TranscriptAvatarSelectorTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val noah =
        SenderIdentity(userId = listOf<Byte>(1), displayName = "Noah Parker", picture = null)
    private val start = Instant.fromEpochMilliseconds(1_700_000_000_000)

    private fun bubble(id: Long, sender: SenderIdentity?, isFromSelf: Boolean) =
        ChatListItem.ContentBubble(
            messageId = id,
            contentIndex = 0,
            content = MessageContent.Text("hello $id"),
            isFromSelf = isFromSelf,
            timestamp = start,
            sender = sender,
        )

    private fun render(items: List<ChatListItem>, actions: MutableList<ChatAction>) {
        composeRule.setContent {
            ScreenshotTheme(dark = false) {
                CompositionLocalProvider(LocalChatActionHandler provides { actions += it }) {
                    val messages = flowOf(PagingData.from(items)).collectAsLazyPagingItems()
                    // A real lazy list, as the screen has: a plain Column that reads the
                    // paging items re-invalidates itself on every load hint and never idles.
                    LazyColumn(
                        modifier = Modifier.width(360.dp).height(600.dp).padding(16.dp),
                        reverseLayout = true,
                    ) {
                        items(count = messages.itemCount) { index ->
                            val item = messages[index] ?: return@items
                            MessageRow(
                                index = index,
                                item = item,
                                messages = messages,
                                separatorConfig = SeparatorConfig.DayOnly,
                                otherReadPointer = null,
                                selecting = false,
                                focused = true,
                                raised = false,
                                animateInsertion = false,
                                showsSenderGutter = true,
                            )
                        }
                    }
                }
            }
        }
        repeat(20) { composeRule.mainClock.advanceTimeByFrame() }
    }

    @Test
    fun anOtherMembersAvatarIsMatchableByIdAndOpensTheirProfileStep() {
        val actions = mutableListOf<ChatAction>()
        render(listOf(bubble(2, noah, isFromSelf = false), ChatListItem.DateSeparator(start)), actions)

        composeRule.onAllNodesWithTag(TranscriptAvatarTag, useUnmergedTree = true)[0].performClick()

        assertEquals(listOf<ChatAction>(ChatAction.ViewMemberProfile(noah.userId)), actions)
    }

    @Test
    fun yourOwnRowDrawsNoAvatarToMatch() {
        render(listOf(bubble(2, sender = null, isFromSelf = true), ChatListItem.DateSeparator(start)), mutableListOf())

        composeRule.onAllNodesWithTag(TranscriptAvatarTag, useUnmergedTree = true).assertCountEquals(0)
    }
}
