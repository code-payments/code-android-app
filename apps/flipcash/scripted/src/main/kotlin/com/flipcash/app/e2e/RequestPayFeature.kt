package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.chat.v1.ChatService
import com.codeinc.flipcash.gen.chat.v1.Model as Chat
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.messaging.v1.MessagingService
import com.codeinc.flipcash.gen.messaging.v1.Model as Messaging
import com.codeinc.flipcash.gen.paymentrequest.v1.Model as Payment
import com.codeinc.flipcash.gen.paymentrequest.v1.PaymentrequestService as Requests
import com.codeinc.flipcash.gen.profile.v1.Model as Profile
import com.codeinc.flipcash.gen.resolver.v1.Model as Resolver
import com.codeinc.flipcash.gen.resolver.v1.ResolverService
import com.codeinc.opencode.gen.common.v1.Model.SolanaAccountId
import com.codeinc.opencode.gen.common.v1.Model.Signature
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.flipcash.app.e2e.payment.PaymentLedger
import com.flipcash.app.e2e.payment.SUBMIT_INTENT_PAYMENT
import com.flipcash.app.e2e.payment.admit
import com.flipcash.app.e2e.payment.serverParameters
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.solana.extensions.deriveVirtualMachineAccount
import com.getcode.opencode.internal.solana.extensions.deriveVmOmnibusAddress
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import com.google.protobuf.ByteString
import com.google.protobuf.Timestamp
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.math.BigDecimal
import java.time.Instant
import javax.inject.Inject
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement

@Module
@InstallIn(SingletonComponent::class)
internal interface RequestPayModule {
    @Binds
    @IntoSet
    fun feature(feature: RequestPayFeature): ScriptedFeature
}

@Serializable
private data class RequestPaySeed(
    val id: String,
    val title: String,
    val isPrivate: Boolean,
    val rules: List<String>,
    val createdAt: String,
    val members: List<Member>,
    val request: Request,
    val creatorOwner: String,
    val vmAuthority: String,
    val sendLimitUsd: Float,
    val payingDwellMs: Long,
) {
    @Serializable
    data class Member(val userId: String, val displayName: String)

    @Serializable
    data class Request(val id: String, val creatorId: String, val amountUsd: String)
}

internal class RequestPayFeature @Inject constructor() : ScriptedFeature {
    override val id = "request-pay"

    override fun ScriptedCalls.register() {
        val group = Json.decodeFromJsonElement<RequestPaySeed>(seed)
        require(!group.isPrivate && group.rules.isEmpty())
        val chatId = Common.ChatId.newBuilder().setValue(group.id.asBytes()).build()
        val requestId = Payment.PaymentRequestId.newBuilder().setValue(group.request.id.asBytes()).build()
        val creator = userId(group.request.creatorId.hexBytes())
        val created = Timestamp.newBuilder().setSeconds(Instant.parse(group.createdAt).epochSecond).build()
        val message = Messaging.Message.newBuilder()
            .setMessageId(Messaging.MessageId.newBuilder().setValue(1))
            .setSenderId(creator)
            .addContent(Messaging.Content.newBuilder().setWidget(
                Messaging.WidgetContent.newBuilder().setPaymentRequest(
                    Messaging.PaymentRequestWidget.newBuilder().setPaymentRequestId(requestId),
                ),
            ))
            .setTs(created).setEventSequence(1).setUnreadSeq(1).build()
        val metadata = Chat.Metadata.newBuilder()
            .setChatId(chatId).setType(Chat.ChatType.GROUP).setTitle(group.title)
            .setLastMessage(message).setLastActivity(created).setLatestEventSequence(1)
            .setRosterSummary(Chat.RosterSummary.newBuilder().setMemberCount(group.members.size.toLong()).setVersion(1))
            .addAllMembers(group.members.map { member ->
                val user = userId(member.userId.hexBytes())
                state.profiles[user] = member.displayName
                Chat.Member.newBuilder().setUserId(user).setJoinedAt(created)
                    .setUserProfile(Profile.UserProfile.newBuilder().setUserId(user).setDisplayName(member.displayName))
                    .build()
            }).build()
        registerGroup(metadata, message)

        val amount = group.request.amountUsd.toDouble()
        val ticket = Payment.PaymentRequestMetadata.newBuilder()
            .setPaymentRequestId(requestId).setCreator(creator).setCreatedAt(created).setVersion(1)
            .setStatus(Payment.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_OPEN)
            .setPayerSummary(Payment.PayerSummary.newBuilder().setPayerCount(1).setNativeAmountDue(amount))
            .setGroupChat(Payment.GroupChatPaymentRequest.newBuilder().setChatId(chatId)
                .setCollection(Payment.Collection.newBuilder().setCurrency("usd")
                    .setFixed(Payment.Collection.FixedAmount.newBuilder().setNativeAmount(amount))))
            .build()
        val ledger = PaymentLedger(
            chatId = chatId.value,
            requestId = requestId.value,
            creatorOwner = PublicKey(group.creatorOwner.hexBytes().toList()),
            vmAuthority = PublicKey(group.vmAuthority.hexBytes().toList()),
            quarks = BigDecimal(group.request.amountUsd).movePointRight(USDF_DECIMALS).longValueExact(),
            nativeAmount = amount,
            payingDwellMs = group.payingDwellMs,
        ).also { state.featureState = it }
        val viewer = Payment.Payer.newBuilder().setUserId(state.user).setNativeAmountDue(amount)
            .setUnpaid(Payment.Payer.Unpaid.getDefaultInstance()).build()
        // The collection stays open for other members. Both payer sections share the new version.
        val paidTicket = ticket.toBuilder().setVersion(2)
            .setPayerSummary(ticket.payerSummary.toBuilder().setPaidCount(1).setNativeAmountPaid(amount))
            .build()
        val paidViewer by lazy {
            viewer.toBuilder().setNativeAmountPaid(amount).setPaid(
                Payment.Paid.newBuilder().setPaidAt(now())
                    .setIntent(Common.IntentId.newBuilder().setValue(checkNotNull(ledger.paidIntentId))),
            ).build()
        }
        fun currentTicket() = if (ledger.paidBy == state.user) paidTicket else ticket
        fun currentViewer() = if (ledger.paidBy == state.user) paidViewer else viewer

        reply("flipcash.paymentrequest.v1.PaymentRequest/GetChatPaymentRequests") {
            val query = Requests.GetChatPaymentRequestsRequest.parseFrom(request)
            require(query.chatId == chatId)
            Requests.GetChatPaymentRequestsResponse.newBuilder().apply {
                if (query.section == Requests.GetChatPaymentRequestsRequest.Section.OPEN) addPaymentRequests(currentTicket())
            }.build().toByteArray()
        }
        reply("flipcash.paymentrequest.v1.PaymentRequest/GetPaymentRequest") {
            require(Requests.GetPaymentRequestRequest.parseFrom(request).paymentRequestId == requestId)
            Requests.GetPaymentRequestResponse.newBuilder().setPaymentRequest(currentTicket()).setCallerPayer(currentViewer())
                .build().toByteArray()
        }
        reply("flipcash.paymentrequest.v1.PaymentRequest/GetPayers") {
            val query = Requests.GetPayersRequest.parseFrom(request)
            require(query.paymentRequestId == requestId)
            val payer = currentViewer()
            val section = if (payer.hasPaid()) Requests.GetPayersRequest.Section.PAID else Requests.GetPayersRequest.Section.UNPAID
            Requests.GetPayersResponse.newBuilder().setVersion(currentTicket().version).apply {
                if (query.section == section) addPayers(payer)
            }.build().toByteArray()
        }
        reply("flipcash.paymentrequest.v1.PaymentRequest/GetPaymentIntentId") {
            require(Requests.GetPaymentIntentIdRequest.parseFrom(request).paymentRequestId == requestId)
            Requests.GetPaymentIntentIdResponse.newBuilder()
                .setPaymentIntentId(Common.IntentId.newBuilder().setValue(ledger.issue())).build().toByteArray()
        }
        reply("flipcash.resolver.v1.Resolver/Resolve") {
            require(ResolverService.ResolveRequest.parseFrom(request).identifier.userId == creator)
            ResolverService.ResolveResponse.newBuilder().setResolution(
                Resolver.Resolution.newBuilder().setAddress(Common.PublicKey.newBuilder().setValue(group.creatorOwner.asBytes())),
            ).build().toByteArray()
        }
        reply("ocp.transaction.v1.Transaction/GetLimits") {
            val limit = group.sendLimitUsd
            Transaction.GetLimitsResponse.newBuilder().putSendLimitsByCurrency(
                "usd", Transaction.SendLimit.newBuilder().setNextTransaction(limit)
                    .setMaxPerTransaction(limit).setMaxPerDay(limit).build(),
            ).build().toByteArray()
        }
        reply("ocp.currency.v1.Currency/GetMints") { usdfWithVm(group.vmAuthority) }
        hold("ocp.currency.v1.Currency/StreamLiveMintData") {
            val rate = Currency.VerifiedCoreMintFiatExchangeRate.newBuilder()
                .setExchangeRate(Currency.CoreMintFiatExchangeRate.newBuilder()
                    .setCurrencyCode("usd").setExchangeRate(1.0).setTimestamp(now()))
                .setSignature(Signature.newBuilder().setValue(ByteString.copyFrom(ByteArray(64))))
                .build()
            (state.featureState as PaymentLedger).recordServedRate(rate)
            Currency.StreamLiveMintDataResponse.newBuilder().setData(
                Currency.StreamLiveMintDataResponse.LiveData.newBuilder().setCoreMintFiatExchangeRates(
                    Currency.VerifiedCoreMintFiatExchangeRateBatch.newBuilder().addExchangeRates(rate),
                ),
            ).build().toByteArray()
        }
        // A public payment's SubmitIntent stream; the conversation is in payment/PaymentConversation.
        reply(SUBMIT_INTENT_PAYMENT, admit = { ledger.admit(request, state.owner) }) {
            serverParameters(checkNotNull(ledger.admitted))
        }
    }

    private fun ScriptedCalls.registerGroup(chat: Chat.Metadata, message: Messaging.Message) {
        val batch = Messaging.MessageBatch.newBuilder().addMessages(message).build()
        reply("flipcash.chat.v1.Chat/GetGroupChatFeed") {
            val query = ChatService.GetGroupChatFeedRequest.parseFrom(request)
            ChatService.GetGroupChatFeedResponse.newBuilder().apply {
                if (query.folder == Chat.ChatFolder.INBOX) addChats(chat)
            }.build().toByteArray()
        }
        reply("flipcash.chat.v1.Chat/GetChat") {
            require(ChatService.GetChatRequest.parseFrom(request).chatId == chat.chatId)
            ChatService.GetChatResponse.newBuilder().setMetadata(chat).build().toByteArray()
        }
        reply("flipcash.chat.v1.Chat/GetRoster") {
            require(ChatService.GetRosterRequest.parseFrom(request).chatId == chat.chatId)
            ChatService.GetRosterResponse.newBuilder().addAllMembers(chat.membersList)
                .setRosterSummary(chat.rosterSummary).build().toByteArray()
        }
        reply("flipcash.chat.v1.Chat/GetPinnedMessages") {
            require(ChatService.GetPinnedMessagesRequest.parseFrom(request).chatId == chat.chatId)
            ChatService.GetPinnedMessagesResponse.getDefaultInstance().toByteArray()
        }
        reply("flipcash.chat.v1.Chat/SampleChatters") {
            require(ChatService.SampleChattersRequest.parseFrom(request).chatId == chat.chatId)
            ChatService.SampleChattersResponse.getDefaultInstance().toByteArray()
        }
        reply("flipcash.messaging.v1.Messaging/GetReactionSummaries") {
            require(MessagingService.GetReactionSummariesRequest.parseFrom(request).chatId == chat.chatId)
            MessagingService.GetReactionSummariesResponse.getDefaultInstance().toByteArray()
        }
        reply("flipcash.messaging.v1.Messaging/AdvancePointer") {
            require(MessagingService.AdvancePointerRequest.parseFrom(request).chatId == chat.chatId)
            MessagingService.AdvancePointerResponse.getDefaultInstance().toByteArray()
        }
        reply("flipcash.messaging.v1.Messaging/GetMessages") {
            val query = MessagingService.GetMessagesRequest.parseFrom(request)
            require(query.chatId == chat.chatId)
            MessagingService.GetMessagesResponse.newBuilder().apply {
                if (query.options.hasPagingToken()) result = MessagingService.GetMessagesResponse.Result.NOT_FOUND
                else setMessages(batch)
            }.build().toByteArray()
        }
        reply("flipcash.messaging.v1.Messaging/GetDelta") {
            val query = MessagingService.GetDeltaRequest.parseFrom(request)
            require(query.chatId == chat.chatId)
            MessagingService.GetDeltaResponse.newBuilder().setLatestSequence(message.eventSequence).apply {
                if (query.afterSequence < message.eventSequence) setMessages(batch)
            }.build().toByteArray()
        }
    }

    @OptIn(InternalOpenCodeApi::class)
    private fun usdfWithVm(vmAuthority: String): ByteArray {
        val authority = PublicKey(vmAuthority.hexBytes().toList())
        val vm = PublicKey.deriveVirtualMachineAccount(Mint.usdf, authority, 21u).publicKey
        val omnibus = PublicKey.deriveVmOmnibusAddress(vm).publicKey
        val mint = Currency.Mint.newBuilder().setAddress(Mint.usdf.accountId())
            .setDecimals(USDF_DECIMALS).setName("USDF").setSymbol("USDF")
            .setVmMetadata(Currency.VmMetadata.newBuilder().setAuthority(authority.accountId())
                .setVm(vm.accountId()).setOmnibus(omnibus.accountId()).setLockDurationInDays(21))
        return Currency.GetMintsResponse.newBuilder().putMetadataByAddress(Mint.usdf.base58(), mint.build())
            .build().toByteArray()
    }

    private fun now() = Instant.now().let { Timestamp.newBuilder().setSeconds(it.epochSecond).setNanos(it.nano).build() }
    private fun PublicKey.accountId() = SolanaAccountId.newBuilder().setValue(ByteString.copyFrom(bytes.toByteArray())).build()
    private fun String.asBytes() = ByteString.copyFrom(hexBytes())

    private companion object {
        const val USDF_DECIMALS = 6
    }
}
