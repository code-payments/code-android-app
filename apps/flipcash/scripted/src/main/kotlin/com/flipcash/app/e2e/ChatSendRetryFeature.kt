package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.chat.v1.ChatService
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.messaging.v1.MessagingService
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import java.time.Instant
import com.codeinc.flipcash.gen.chat.v1.Model as ChatModel
import com.codeinc.flipcash.gen.messaging.v1.Model as MessagingModel
import com.codeinc.flipcash.gen.profile.v1.Model as ProfileModel
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import javax.inject.Inject
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

@Module
@InstallIn(SingletonComponent::class)
internal interface ChatSendRetryModule {
    @Binds
    @IntoSet
    fun feature(feature: ChatSendRetryFeature): ScriptedFeature
}

internal class ChatSendRetryFeature @Inject constructor() : ScriptedFeature {
    override val id = "chat-send-retry"

    override fun ScriptedCalls.register() {
        val chat = try {
            Json.decodeFromJsonElement<Chat>(seed)
        } catch (_: IllegalArgumentException) {
            throw ScriptedViolation("invalid chat seed")
        }
        if (chat.isPrivate || chat.rules.isNotEmpty()) {
            throw ScriptedViolation("the chat must be non-private with no rules")
        }
        val session = Session(chat, state)
        state.featureState = session
        with(session) { registerChat() }
    }
}

@Serializable
private data class Chat(
    val id: String,
    val title: String,
    val isPrivate: Boolean,
    val rules: List<String>,
    val createdAt: String,
    val members: List<Member>,
    val messages: List<Message>,
)

@Serializable
private data class Member(val userId: String, val displayName: String)

@Serializable
private data class Message(val id: Long, val senderId: String, val text: String, val sentAt: String)

private class Session(private val chat: Chat, private val state: ScriptedState) {
    private val chatId = ByteString.copyFrom(chat.id.hexBytes())
    private val history = seededMessages().toMutableList()
    private val latestSequence get() = history.size.toLong()
    private var firstClientMessageId: ByteString? = null
    private var firstContent: List<MessagingModel.Content>? = null
    var retryAllowed = false

    init {
        Instant.parse(chat.createdAt)
        chat.members.forEach { state.profiles[userId(it.userId.hexBytes())] = it.displayName }
    }

    fun ScriptedCalls.registerChat() {
        reply("flipcash.chat.v1.Chat/GetGroupChatFeed") {
            val parsed = ChatService.GetGroupChatFeedRequest.parseFrom(request)
            val builder = ChatService.GetGroupChatFeedResponse.newBuilder()
                .setResult(ChatService.GetGroupChatFeedResponse.Result.OK)
            if (parsed.folder == ChatModel.ChatFolder.INBOX) builder.addChats(chatMetadata())
            builder.build().toByteArray()
        }

        reply("flipcash.chat.v1.Chat/GetChat") {
            val parsed = ChatService.GetChatRequest.parseFrom(request)
            requireChat(parsed.chatId)
            ChatService.GetChatResponse.newBuilder()
                .setResult(ChatService.GetChatResponse.Result.OK)
                .setMetadata(chatMetadata())
                .build().toByteArray()
        }

        reply("flipcash.messaging.v1.Messaging/GetMessages") {
            val parsed = MessagingService.GetMessagesRequest.parseFrom(request)
            requireChat(parsed.chatId)
            val olderPage = parsed.queryCase == MessagingService.GetMessagesRequest.QueryCase.OPTIONS &&
                parsed.options.hasPagingToken()
            val builder = MessagingService.GetMessagesResponse.newBuilder()
            if (olderPage) {
                // The app reads an empty page as NOT_FOUND, not as an empty OK.
                builder.result = MessagingService.GetMessagesResponse.Result.NOT_FOUND
            } else {
                builder.result = MessagingService.GetMessagesResponse.Result.OK
                builder.setMessages(
                    MessagingModel.MessageBatch.newBuilder().addAllMessages(history.reversed()),
                )
            }
            builder.build().toByteArray()
        }

        reply("flipcash.messaging.v1.Messaging/GetDelta") {
            val parsed = MessagingService.GetDeltaRequest.parseFrom(request)
            requireChat(parsed.chatId)
            val changed = history.filter { it.eventSequence > parsed.afterSequence }
            MessagingService.GetDeltaResponse.newBuilder()
                .setResult(MessagingService.GetDeltaResponse.Result.OK)
                .setLatestSequence(latestSequence)
                .apply {
                    if (changed.isNotEmpty()) {
                        setMessages(MessagingModel.MessageBatch.newBuilder().addAllMessages(changed))
                    }
                }
                .build().toByteArray()
        }

        failOnce("flipcash.messaging.v1.Messaging/SendMessage", admit = {
            val parsed = MessagingService.SendMessageRequest.parseFrom(request)
            requireChat(parsed.chatId)
            val clientId = parsed.clientMessageId.value
            if (clientId.isEmpty) throw ScriptedViolation("SendMessage carries no client message id")
            if (parsed.contentCount == 0) throw ScriptedViolation("SendMessage carries no content")
            val first = firstClientMessageId
            if (first == null) {
                firstClientMessageId = clientId
                firstContent = parsed.contentList
            } else {
                if (first != clientId) throw ScriptedViolation("SendMessage changed client message id")
                if (firstContent != parsed.contentList) throw ScriptedViolation("SendMessage changed content")
                if (!retryAllowed) throw ScriptedViolation("SendMessage sent before the user's retry")
            }
        }) {
            val parsed = MessagingService.SendMessageRequest.parseFrom(request)
            val nextId = (history.maxOfOrNull { it.messageId.value } ?: 0L) + 1
            val message = MessagingModel.Message.newBuilder()
                .setMessageId(MessagingModel.MessageId.newBuilder().setValue(nextId))
                .setSenderId(state.user)
                .addAllContent(parsed.contentList)
                .setTs(timestamp(Instant.now()))
                .setEventSequence(latestSequence + 1)
                .setClientMessageId(parsed.clientMessageId)
                .build()
            history += message
            MessagingService.SendMessageResponse.newBuilder()
                .setResult(MessagingService.SendMessageResponse.Result.OK)
                .setMessage(message)
                .build().toByteArray()
        }
    }

    private fun requireChat(id: Common.ChatId) {
        if (id.value != chatId) throw ScriptedViolation("request names a chat the scenario does not have")
    }

    private fun seededMessages(): List<MessagingModel.Message> =
        chat.messages.mapIndexed { index, message ->
            MessagingModel.Message.newBuilder()
                .setMessageId(MessagingModel.MessageId.newBuilder().setValue(message.id))
                .setSenderId(userId(message.senderId.hexBytes()))
                .addContent(
                    MessagingModel.Content.newBuilder()
                        .setText(MessagingModel.TextContent.newBuilder().setText(message.text)),
                )
                .setTs(timestamp(Instant.parse(message.sentAt)))
                .setEventSequence((index + 1).toLong())
                .setUnreadSeq((index + 1).toLong())
                .build()
        }

    private fun chatMetadata(): ChatModel.Metadata {
        val lastMessage = history.lastOrNull()
        val builder = ChatModel.Metadata.newBuilder()
            .setChatId(Common.ChatId.newBuilder().setValue(chatId))
            .setType(ChatModel.ChatType.GROUP)
            .setTitle(chat.title)
            .setIsPrivate(chat.isPrivate)
            .setUseE2Ee(false)
            .addAllMembers(
                chat.members.map { member ->
                    ChatModel.Member.newBuilder()
                        .setUserId(userId(member.userId.hexBytes()))
                        .setUserProfile(
                            ProfileModel.UserProfile.newBuilder()
                                .setUserId(userId(member.userId.hexBytes()))
                                .setDisplayName(state.profiles.getValue(userId(member.userId.hexBytes()))),
                        )
                        .setJoinedAt(timestamp(Instant.parse(chat.createdAt)))
                        .build()
                },
            )
            .setLatestEventSequence(latestSequence)
            .setRosterSummary(
                ChatModel.RosterSummary.newBuilder()
                    .setMemberCount(chat.members.size.toLong())
                    .setVersion(1),
            )
        if (lastMessage != null) {
            builder.setLastMessage(lastMessage).setLastActivity(lastMessage.ts)
        } else {
            builder.setLastActivity(timestamp(Instant.parse(chat.createdAt)))
        }
        return builder.build()
    }

    private fun timestamp(instant: Instant): Timestamp =
        Timestamp.newBuilder().setSeconds(instant.epochSecond).setNanos(instant.nano).build()
}

internal fun ScriptedResponder.allowRetry(allowed: Boolean = true) = withState {
    (featureState as Session).retryAllowed = allowed
}

/**
 * Dispatches the user's retry gesture and opens the gate only inside it. [dispatch] runs the
 * given block on the UI thread and returns once it has run; the block opens the gate at the
 * moment [click] is invoked, so nothing queued ahead of it can pass for the retry, and closes
 * it again if [click] returns false or throws. A click that did not run, returned false or
 * threw fails here, on the caller's thread, never on the UI thread.
 */
internal fun ScriptedResponder.retryTap(dispatch: (() -> Unit) -> Unit, click: () -> Boolean) {
    var clicked = false
    var failure: Throwable? = null
    dispatch {
        allowRetry()
        try {
            clicked = click()
        } catch (e: Throwable) {
            failure = e
        }
        if (!clicked) allowRetry(false)
    }
    failure?.let { throw it }
    check(clicked) { "the retry click did not dispatch" }
}
