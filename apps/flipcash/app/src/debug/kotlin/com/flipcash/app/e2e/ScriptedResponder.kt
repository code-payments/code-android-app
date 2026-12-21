package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.account.v1.FlipcashAccountService
import com.codeinc.flipcash.gen.chat.v1.ChatService
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.messaging.v1.MessagingService
import com.codeinc.flipcash.gen.profile.v1.ProfileService
import com.codeinc.opencode.gen.account.v1.OcpAccountService
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import io.grpc.Status
import java.time.Instant
import com.codeinc.flipcash.gen.chat.v1.Model as ChatModel
import com.codeinc.flipcash.gen.messaging.v1.Model as MessagingModel
import com.codeinc.flipcash.gen.profile.v1.Model as ProfileModel
import com.codeinc.opencode.gen.common.v1.Model as OcpCommonModel

/** What the scripted server does with one call. */
sealed interface ScriptedReply {
    /** The call-log outcome for this reply. */
    val outcome: String

    /** Answers with these serialized response bytes, then ends the call OK. */
    class Response(val bytes: ByteArray) : ScriptedReply {
        override val outcome = "ok"
    }

    /** Fails the call with a status the scenario's script names. */
    class Failure(val code: Status.Code) : ScriptedReply {
        override val outcome = code.name.lowercase()
    }

    /** Accepts the call and never completes it. */
    data object Hold : ScriptedReply {
        override val outcome = "held"
    }

    /** An allowlisted method: answers UNIMPLEMENTED. */
    data object Unimplemented : ScriptedReply {
        override val outcome = "unimplemented"
    }

    /** A method neither scripted nor allowlisted, in a record run: answers UNIMPLEMENTED. */
    data object Unscripted : ScriptedReply {
        override val outcome = "unscripted"
    }

    /** A call the scenario forbids. The caller logs it and stops the app. */
    class Violation(val reason: String) : ScriptedReply {
        override val outcome = "violation"
    }

    /** A forbidden call answered PERMISSION_DENIED instead of stopping the app. Logged as a violation. */
    class Refused(val reason: String) : ScriptedReply {
        override val outcome = "violation"
    }
}

/**
 * Answers a scenario's calls. [respond] depends only on the scenario, the allowlist and a
 * per-method call counter, so unit tests call it directly; only the server that calls it
 * stops the app on a violation. Ported from the iOS `ScriptedResponder`.
 */
class ScriptedResponder(
    val scenario: ScriptedScenario,
    allowlist: ScriptedAllowlist,
    /** A record run answers an unlisted method UNIMPLEMENTED instead of stopping, so the log lists what is unscripted. */
    val isRecording: Boolean,
) {
    private val allowlisted = allowlist.unimplemented.toSet()
    private val lock = Any()
    private val calls = HashMap<String, Int>()
    private var firstClientMessageId: ByteString? = null
    private var retryAllowed = false

    /**
     * Opens the gate on a second SendMessage. The test calls it right before the user's retry tap;
     * until then a second send fails the run, so an automatic resend cannot pass for the retry.
     */
    fun allowRetry() = synchronized(lock) { retryAllowed = true }

    /**
     * Dispatches the user's retry gesture and opens the gate only inside it. [dispatch] runs the
     * given block on the UI thread and returns once it has run; the block opens the gate at the
     * moment [click] is invoked, so nothing queued ahead of it can pass for the retry, and closes
     * it again if [click] returns false or throws. A click that did not run, returned false or
     * threw fails here, on the caller's thread, never on the UI thread.
     */
    fun retryTap(dispatch: (() -> Unit) -> Unit, click: () -> Boolean) {
        var clicked = false
        var failure: Throwable? = null
        dispatch {
            allowRetry()
            try {
                clicked = click()
            } catch (e: Throwable) {
                failure = e
            }
            if (!clicked) synchronized(lock) { retryAllowed = false }
        }
        failure?.let { throw it }
        check(clicked) { "the retry click did not dispatch" }
    }

    init {
        if (allowlist.scenario != scenario.id) {
            throw ScriptedViolation("allowlist is for ${allowlist.scenario}, not ${scenario.id}")
        }
        val overlap = allowlisted.intersect(scenario.calls.keys)
        if (overlap.isNotEmpty()) throw ScriptedViolation("allowlist repeats scripted methods: $overlap")
    }

    /** Whether the server answers [method] itself. A call to any other method is unlisted. */
    fun isRegistered(method: String): Boolean = method in scenario.calls || method in allowlisted

    /**
     * Answers the next call of [method], counting from 1 across the run.
     *
     * @param request the client's first message, serialized.
     */
    fun respond(method: String, request: ByteArray): ScriptedReply {
        val entry = scenario.calls[method]
        if (entry == null) {
            return when {
                method in allowlisted -> ScriptedReply.Unimplemented
                isRecording -> ScriptedReply.Unscripted
                else -> ScriptedReply.Violation("$method is neither scripted nor allowlisted")
            }
        }
        if (entry.reply == "hold") return ScriptedReply.Hold

        return try {
            val call = admit(method, entry.reply, request)
            val script = entry.script
            if (script != null) {
                if (call > script.size) {
                    return ScriptedReply.Violation("$method call $call is past its script of ${script.size}")
                }
                val step = script[call - 1]
                if (step != "ok") return ScriptedReply.Failure(statusOf(step)!!)
            }
            ScriptedReply.Response(answer(entry.reply, request, call))
        } catch (refusal: ScriptedRefusal) {
            ScriptedReply.Refused(refusal.reason)
        } catch (violation: ScriptedViolation) {
            ScriptedReply.Violation(violation.reason)
        } catch (e: Exception) {
            ScriptedReply.Violation("$method request does not decode: ${e.message}")
        }
    }

    /** Checks what a request must carry before its call counts, then counts it. Runs before the script. */
    private fun admit(method: String, reply: String, request: ByteArray): Int = when (reply) {
        "openAccountsOnly" -> {
            // Accepts only the open-accounts intent a login submits, without verifying it, so no
            // payment can look like it went through.
            val parsed = OcpTransactionService.SubmitIntentRequest.parseFrom(request)
            val isOpenAccounts = parsed.requestCase == OcpTransactionService.SubmitIntentRequest.RequestCase.SUBMIT_ACTIONS &&
                parsed.submitActions.metadata.typeCase == OcpTransactionService.Metadata.TypeCase.OPEN_ACCOUNTS
            if (!isOpenAccounts) throw ScriptedRefusal("SubmitIntent accepts only open-accounts intents")
            nextCall(method)
        }

        "echo" -> {
            // A retry must resend the message it retries, so every call carries the first one's
            // client message id. Capture and compare happen under the counter's lock.
            val parsed = MessagingService.SendMessageRequest.parseFrom(request)
            requireChat(parsed.chatId)
            val clientId = parsed.clientMessageId.value
            if (clientId.isEmpty) throw ScriptedViolation("SendMessage carries no client message id")
            synchronized(lock) {
                val first = firstClientMessageId
                if (first == null) {
                    firstClientMessageId = clientId
                } else if (first != clientId) {
                    throw ScriptedViolation("SendMessage client message id differs from the first call's")
                }
                // The retry is the user's gesture; one the app made on its own is a violation.
                if (first != null && !retryAllowed) {
                    throw ScriptedViolation("SendMessage was sent again before the user's retry")
                }
                countCall(method)
            }
        }

        else -> nextCall(method)
    }

    private fun nextCall(method: String): Int = synchronized(lock) { countCall(method) }

    /** Call with [lock] held. */
    private fun countCall(method: String): Int {
        val call = (calls[method] ?: 0) + 1
        calls[method] = call
        return call
    }

    // region Replies

    private fun answer(reply: String, request: ByteArray, call: Int): ByteArray = when (reply) {
        "unauthenticatedFlags" -> {
            FlipcashAccountService.GetUnauthenticatedUserFlagsRequest.parseFrom(request)
            FlipcashAccountService.GetUnauthenticatedUserFlagsResponse.newBuilder()
                .setResult(FlipcashAccountService.GetUnauthenticatedUserFlagsResponse.Result.OK)
                .setUserFlags(FlipcashAccountService.UserFlags.getDefaultInstance())
                .build().toByteArray()
        }

        // Android's login stays on the landing screen until the account reads as registered.
        "registeredUserFlags" -> {
            FlipcashAccountService.GetUserFlagsRequest.parseFrom(request)
            FlipcashAccountService.GetUserFlagsResponse.newBuilder()
                .setResult(FlipcashAccountService.GetUserFlagsResponse.Result.OK)
                .setUserFlags(FlipcashAccountService.UserFlags.newBuilder().setIsRegisteredAccount(true))
                .build().toByteArray()
        }

        "login" -> {
            FlipcashAccountService.LoginRequest.parseFrom(request)
            FlipcashAccountService.LoginResponse.newBuilder()
                .setResult(FlipcashAccountService.LoginResponse.Result.OK)
                .setUserId(userId(scenario.userIdBytes))
                .build().toByteArray()
        }

        "profile" -> {
            val parsed = ProfileService.GetProfileRequest.parseFrom(request)
            val member = scenario.chat.members.firstOrNull { it.userId.hexBytes().contentEquals(parsed.userId.value.toByteArray()) }
            ProfileService.GetProfileResponse.newBuilder()
                .setResult(ProfileService.GetProfileResponse.Result.OK)
                .setUserProfile(
                    ProfileModel.UserProfile.newBuilder()
                        .setUserId(parsed.userId)
                        .setDisplayName(member?.displayName ?: scenario.account.displayName),
                )
                .build().toByteArray()
        }

        // admit() already refused anything but open-accounts.
        "openAccountsOnly" -> OcpTransactionService.SubmitIntentResponse.newBuilder()
            .setSuccess(
                OcpTransactionService.SubmitIntentResponse.Success.newBuilder()
                    .setCode(OcpTransactionService.SubmitIntentResponse.Success.Code.OK),
            )
            .build().toByteArray()

        "balance" -> {
            // The same balance on every poll. The account address is the owner's key.
            val parsed = OcpAccountService.GetTokenAccountInfosRequest.parseFrom(request)
            val owner = parsed.owner
            OcpAccountService.GetTokenAccountInfosResponse.newBuilder()
                .setResult(OcpAccountService.GetTokenAccountInfosResponse.Result.OK)
                .putTokenAccountInfos(
                    USDF_BASE58,
                    OcpAccountService.TokenAccountInfo.newBuilder()
                        .setAddress(owner)
                        .setOwner(owner)
                        .setAuthority(owner)
                        .setMint(usdfMint())
                        .setAccountType(OcpCommonModel.AccountType.PRIMARY)
                        .setBalanceSource(OcpAccountService.TokenAccountInfo.BalanceSource.BALANCE_SOURCE_BLOCKCHAIN)
                        // Unset reads as an unlocked timelock, and the app swaps its stack for AppRestricted.
                        .setManagementState(OcpAccountService.TokenAccountInfo.ManagementState.MANAGEMENT_STATE_LOCKED)
                        .setBlockchainState(OcpAccountService.TokenAccountInfo.BlockchainState.BLOCKCHAIN_STATE_EXISTS)
                        .setBalance(scenario.balance.usdfQuarks)
                        .build(),
                )
                .build().toByteArray()
        }

        "usdfMint" -> {
            OcpCurrencyService.GetMintsRequest.parseFrom(request)
            OcpCurrencyService.GetMintsResponse.newBuilder()
                .setResult(OcpCurrencyService.GetMintsResponse.Result.OK)
                .putMetadataByAddress(
                    USDF_BASE58,
                    OcpCurrencyService.Mint.newBuilder()
                        .setAddress(usdfMint())
                        .setDecimals(6)
                        .setName("USDF")
                        .setSymbol("USDF")
                        .build(),
                )
                .build().toByteArray()
        }

        "groupFeed" -> {
            val parsed = ChatService.GetGroupChatFeedRequest.parseFrom(request)
            val builder = ChatService.GetGroupChatFeedResponse.newBuilder()
                .setResult(ChatService.GetGroupChatFeedResponse.Result.OK)
            if (parsed.folder == ChatModel.ChatFolder.INBOX) builder.addChats(chatMetadata())
            builder.build().toByteArray()
        }

        "emptyFeed" -> {
            ChatService.GetDmChatFeedRequest.parseFrom(request)
            ChatService.GetDmChatFeedResponse.newBuilder()
                .setResult(ChatService.GetDmChatFeedResponse.Result.OK)
                .build().toByteArray()
        }

        "chat" -> {
            val parsed = ChatService.GetChatRequest.parseFrom(request)
            requireChat(parsed.chatId)
            ChatService.GetChatResponse.newBuilder()
                .setResult(ChatService.GetChatResponse.Result.OK)
                .setMetadata(chatMetadata())
                .build().toByteArray()
        }

        "messages" -> {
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
                    MessagingModel.MessageBatch.newBuilder().addAllMessages(seededMessages().reversed()),
                )
            }
            builder.build().toByteArray()
        }

        "unchanged" -> {
            val parsed = MessagingService.GetDeltaRequest.parseFrom(request)
            requireChat(parsed.chatId)
            MessagingService.GetDeltaResponse.newBuilder()
                .setResult(MessagingService.GetDeltaResponse.Result.OK)
                .setLatestSequence(latestSequence)
                .build().toByteArray()
        }

        "echo" -> {
            val parsed = MessagingService.SendMessageRequest.parseFrom(request)
            val nextId = (scenario.chat.messages.maxOfOrNull { it.id } ?: 0L) + 1
            MessagingService.SendMessageResponse.newBuilder()
                .setResult(MessagingService.SendMessageResponse.Result.OK)
                .setMessage(
                    MessagingModel.Message.newBuilder()
                        .setMessageId(MessagingModel.MessageId.newBuilder().setValue(nextId))
                        .setSenderId(userId(scenario.userIdBytes))
                        .addAllContent(parsed.contentList)
                        .setTs(timestamp(Instant.now()))
                        .setEventSequence(latestSequence + 1)
                        .setClientMessageId(parsed.clientMessageId),
                )
                .build().toByteArray()
        }

        else -> throw ScriptedViolation("no answer for reply $reply")
    }

    private fun requireChat(chatId: Common.ChatId) {
        if (!chatId.value.toByteArray().contentEquals(scenario.chatIdBytes)) {
            throw ScriptedViolation("request names a chat the scenario does not have")
        }
    }

    private val latestSequence: Long get() = scenario.chat.messages.size.toLong()

    private fun seededMessages(): List<MessagingModel.Message> =
        scenario.chat.messages.mapIndexed { index, message ->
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
        val chat = scenario.chat
        val lastMessage = seededMessages().lastOrNull()
        val builder = ChatModel.Metadata.newBuilder()
            .setChatId(Common.ChatId.newBuilder().setValue(ByteString.copyFrom(scenario.chatIdBytes)))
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
                                .setDisplayName(member.displayName),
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

    // endregion

    private companion object {
        /** The USDF mint, base58 (the map key the balance and mint replies use). */
        const val USDF_BASE58 = "5AMAA9JV9H97YYVxx8F6FsCMmTwXSuTTQneiup4RYAUQ"

        fun usdfMint(): OcpCommonModel.SolanaAccountId =
            OcpCommonModel.SolanaAccountId.newBuilder()
                .setValue(ByteString.copyFrom(com.getcode.vendor.Base58.decode(USDF_BASE58)))
                .build()

        fun userId(bytes: ByteArray): Common.UserId =
            Common.UserId.newBuilder().setValue(ByteString.copyFrom(bytes)).build()

        fun timestamp(instant: Instant): Timestamp =
            Timestamp.newBuilder().setSeconds(instant.epochSecond).setNanos(instant.nano).build()
    }
}
