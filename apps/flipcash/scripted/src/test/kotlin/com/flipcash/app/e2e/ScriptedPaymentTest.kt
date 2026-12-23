package com.flipcash.app.e2e

import com.codeinc.flipcash.gen.account.v1.FlipcashAccountService
import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.paymentrequest.v1.Model as Payment
import com.codeinc.flipcash.gen.paymentrequest.v1.PaymentrequestService as Requests
import com.codeinc.flipcash.gen.paymentrequest.v1.PaymentrequestService.GetPayersRequest.Section
import com.codeinc.opencode.gen.account.v1.OcpAccountService
import com.codeinc.opencode.gen.common.v1.Model.Signature
import com.codeinc.opencode.gen.currency.v1.OcpCurrencyService as Currency
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentRequest
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService.SubmitIntentResponse
import com.flipcash.app.e2e.payment.PaymentLedger
import com.flipcash.app.e2e.payment.SUBMIT_INTENT_PAYMENT
import com.flipcash.app.e2e.payment.releasePayment
import com.flipcash.services.models.buildRequestedPaymentMetadata
import com.flipcash.services.models.chat.ChatId
import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.manager.VerifiedState
import com.getcode.opencode.internal.network.api.intents.IntentTransfer
import com.getcode.opencode.internal.network.extensions.newInstance
import com.getcode.opencode.internal.network.extensions.requestToSubmitActions
import com.getcode.opencode.internal.network.extensions.requestToSubmitSignatures
import com.getcode.opencode.internal.solana.extensions.newInstance
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.VmMetadata
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.solana.intents.ServerParameter
import com.getcode.opencode.solana.keys.TimelockDerivedAccounts
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString
import com.google.protobuf.MessageLite
import io.grpc.CallOptions
import io.grpc.MethodDescriptor
import io.grpc.Status
import io.grpc.stub.ClientCallStreamObserver
import io.grpc.stub.ClientCalls
import io.grpc.stub.ClientResponseObserver
import io.grpc.stub.ServerCallStreamObserver
import io.grpc.stub.StreamObserver
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(InternalOpenCodeApi::class)
class ScriptedPaymentTest {
    private val log = Files.createTempFile("request-pay", ".log").toFile()
    private val armed = ScriptedArming({ File("src/main/assets", it).readText() }, log).arm("request-pay")
    private val responder = armed.resolve(setOf(RequestPayFeature()))
    /** Every reason the server would stop the app for. A payment path must never add one. */
    private val violations = CopyOnWriteArrayList<String>()
    private val server = ScriptedServer(armed) { violations += it }
    private val ledger = responder.withState { featureState as PaymentLedger }
    private val requestId = Payment.PaymentRequestId.newBuilder().setValue(ledger.requestId).build()
    private val chatId = Common.ChatId.newBuilder().setValue(ledger.chatId).build()
    private val signer = Ed25519.createKeyPair()
    private val requests = "flipcash.paymentrequest.v1.PaymentRequest/"
    private val rates = "ocp.currency.v1.Currency/StreamLiveMintData"

    private class Replies : StreamObserver<ByteArray> {
        val messages = mutableListOf<ByteArray>()
        @Volatile var status: Status.Code? = null
        /** Makes the next write throw, as grpc does once the client cancelled. */
        @Volatile var cancelled = false
        override fun onNext(value: ByteArray) {
            if (cancelled) throw Status.CANCELLED.asRuntimeException()
            messages += value
        }
        override fun onError(t: Throwable) { status = Status.fromThrowable(t).code }
        override fun onCompleted() { status = Status.Code.OK }
    }

    /** A server call that records what the server writes after the client cancelled it. */
    private class CancellableCall : ServerCallStreamObserver<ByteArray>() {
        val replies = Replies()
        val afterCancel = mutableListOf<String>()
        @Volatile private var closedByClient = false
        private var onCancel: Runnable? = null

        /** As grpc does on a client cancel: mark the call cancelled, then run the cancel handler. */
        fun cancel() {
            closedByClient = true
            onCancel?.run()
        }

        private fun note(call: String) {
            if (closedByClient) afterCancel += call
        }

        override fun onNext(value: ByteArray) { note("onNext"); replies.onNext(value) }
        override fun onError(t: Throwable) { note("onError ${Status.fromThrowable(t).code}"); replies.onError(t) }
        override fun onCompleted() { note("onCompleted"); replies.onCompleted() }
        override fun isCancelled() = closedByClient
        override fun setOnCancelHandler(onCancelHandler: Runnable) { onCancel = onCancelHandler }
        override fun isReady() = true
        override fun setOnReadyHandler(onReadyHandler: Runnable) = Unit
        override fun disableAutoInboundFlowControl() = Unit
        override fun request(count: Int) = Unit
        override fun setMessageCompression(enable: Boolean) = Unit
        override fun setCompression(compression: String) = Unit
    }

    private val replies = Replies()
    private val stream = server.handle(SUBMIT_INTENT, replies)

    @AfterTest
    fun close() {
        stream.onCompleted()
        server.shutdown()
        log.delete()
        assertEquals(emptyList(), violations)
    }

    @Test
    fun `request-pay cannot override a second method on the base allowlist`() {
        val arming = ScriptedArming({ path ->
            val text = File("src/main/assets", path).readText()
            if (path == "e2e/scripted-base.allow.json") {
                text.replace("ocp.currency.v1.Currency/Discover", requests + "GetPaymentRequest")
            } else text
        }, log)
        val error = assertFailsWith<ScriptedViolation> { arming.arm("request-pay") }
        assertEquals("allowlist repeats scripted methods", error.reason)
    }

    private fun call(method: String, request: MessageLite): ByteArray {
        val out = Replies()
        server.handle(method, out).onNext(request.toByteArray())
        assertEquals(Status.Code.OK, out.status, method)
        return out.messages.single()
    }

    private fun rate(): Currency.VerifiedCoreMintFiatExchangeRate {
        val out = Replies()
        server.handle(rates, out)
        assertNull(out.status)
        assertEquals("$rates held", armed.log.lines().last())
        val data = Currency.StreamLiveMintDataResponse.parseFrom(out.messages.single()).data
        return data.coreMintFiatExchangeRates.exchangeRatesList.single()
    }

    private fun issue() = Requests.GetPaymentIntentIdResponse.parseFrom(call(
        requests + "GetPaymentIntentId",
        Requests.GetPaymentIntentIdRequest.newBuilder().setPaymentRequestId(requestId).build(),
    )).paymentIntentId.value

    private val intent by lazy {
        call("flipcash.account.v1.Account/Login", FlipcashAccountService.LoginRequest.newBuilder()
            .setAuth(Common.Auth.newBuilder().setKeyPair(Common.Auth.KeyPair.newBuilder()
                .setPubKey(Common.PublicKey.newBuilder().setValue(ByteString.copyFrom(signer.publicKeyBytes)))))
            .build())
        val vm = Currency.GetMintsResponse.parseFrom(call(
            "ocp.currency.v1.Currency/GetMints", Currency.GetMintsRequest.getDefaultInstance(),
        )).metadataByAddressMap.values.single().vmMetadata
        val token = Token.usdf.copy(vmMetadata = VmMetadata(
            PublicKey(vm.vm.value.toByteArray().toList()),
            PublicKey(vm.authority.value.toByteArray().toList()),
            vm.lockDurationInDays,
        ))
        IntentTransfer.create(
            amount = LocalFiat.fromUsd(Fiat(quarks = 10_000_000L)),
            mint = Mint.usdf,
            sourceCluster = AccountCluster.newInstance(DerivedKey(DerivePath.primary, signer), token),
            destination = TimelockDerivedAccounts.newInstance(ledger.creatorOwner, token).vault.publicKey,
            destinationOwner = ledger.creatorOwner,
            verifiedState = VerifiedState(rate(), null),
            appMetadata = buildRequestedPaymentMetadata(ChatId(chatId.value.toByteArray()), requestId.value.toByteArray()),
            intentId = PublicKey(issue().toByteArray().toList()),
        )
    }
    private val original by lazy { intent.requestToSubmitActions(signer) }

    private fun signatures(on: StreamObserver<ByteArray> = stream, out: Replies = replies): SubmitIntentRequest {
        on.onNext(original.toByteArray())
        val params = SubmitIntentResponse.parseFrom(out.messages.first()).serverParameters
        intent.apply(params.serverParametersList.map { ServerParameter.newInstance(it) })
        return intent.requestToSubmitSignatures()
    }

    private fun balance() = OcpAccountService.GetTokenAccountInfosResponse.parseFrom(call(
        "ocp.account.v1.Account/GetTokenAccountInfos", OcpAccountService.GetTokenAccountInfosRequest.getDefaultInstance(),
    )).tokenAccountInfosMap.values.single().balance

    private fun payers(section: Section) = Requests.GetPayersResponse.parseFrom(call(
        requests + "GetPayers",
        Requests.GetPayersRequest.newBuilder().setPaymentRequestId(requestId).setSection(section).build(),
    ))

    private fun ticket() = Requests.GetPaymentRequestResponse.parseFrom(call(
        requests + "GetPaymentRequest",
        Requests.GetPaymentRequestRequest.newBuilder().setPaymentRequestId(requestId).build(),
    ))

    @Test
    fun `shipping encoder pays once and only after release`() {
        val actions = original
        // Reopening the stream and issuing another id invalidate neither earlier value.
        rate()
        issue()
        assertNull(ledger.releaseAfterMs)
        stream.onNext(signatures().toByteArray())
        assertNull(replies.status)
        assertEquals(1, replies.messages.size)
        assertFalse(armed.log.lines().any { it.startsWith(SUBMIT_INTENT_PAYMENT) })
        assertEquals(25_000_000L, balance())
        // A collection owes nothing: no caller row or unpaid payer until someone contributes.
        val unpaid = ticket()
        assertFalse(unpaid.hasCallerPayer())
        assertEquals(Payment.PayerSummary.getDefaultInstance(), unpaid.paymentRequest.payerSummary)
        assertEquals(0, payers(Section.UNPAID).payersCount)
        assertEquals(0, payers(Section.PAID).payersCount)
        assertEquals(0, openRequests().paymentRequestsCount)

        responder.releasePayment()
        responder.releasePayment()
        assertEquals(Status.Code.OK, replies.status)
        assertEquals(2, replies.messages.size)
        assertTrue(SubmitIntentResponse.parseFrom(replies.messages.last()).hasSuccess())
        assertEquals(1, armed.log.lines().count { it == "$SUBMIT_INTENT_PAYMENT ok" })
        assertEquals(15_000_000L, balance())
        val read = ticket()
        assertEquals(
            Payment.PayerSummary.newBuilder().setPayerCount(1).setPaidCount(1).setNativeAmountPaid(10.0).build(),
            read.paymentRequest.payerSummary,
        )
        assertEquals(10.0, read.callerPayer.nativeAmountPaid)
        assertEquals(0.0, read.callerPayer.nativeAmountDue)
        assertEquals(actions.submitActions.id.value, read.callerPayer.paid.intent.value)
        assertEquals(0, payers(Section.UNPAID).payersCount)
        val paid = payers(Section.PAID)
        assertEquals(2L, paid.version)
        assertEquals(paid.version, read.paymentRequest.version)
        assertEquals(read.callerPayer, paid.payersList.single())
        // With no ends_at, OPEN never lists it: the widget message is the way in.
        assertEquals(0, openRequests().paymentRequestsCount)
    }

    private fun openRequests() = Requests.GetChatPaymentRequestsResponse.parseFrom(call(
        requests + "GetChatPaymentRequests", Requests.GetChatPaymentRequestsRequest.newBuilder()
            .setChatId(chatId).setSection(Requests.GetChatPaymentRequestsRequest.Section.OPEN).build(),
    ))

    @Test
    fun `a rejected second stream leaves the held payment's release`() {
        stream.onNext(signatures().toByteArray())
        // The same valid SubmitActions on a second stream is refused, not a script violation.
        for (second in listOf(original, payment { setIsWithdrawal(true) })) {
            val out = Replies()
            server.handle(SUBMIT_INTENT, out).apply { onNext(second.toByteArray()); onCompleted() }
            assertEquals(Status.Code.PERMISSION_DENIED, out.status)
        }
        assertNull(replies.status)
        responder.releasePayment()
        assertEquals(Status.Code.OK, replies.status)
        assertEquals(15_000_000L, balance())
        assertEquals(listOf("violation", "violation", "ok"), payments())
    }

    @Test
    fun `Success that fails to reach the client commits nothing`() {
        stream.onNext(signatures().toByteArray())
        replies.cancelled = true
        responder.releasePayment()
        assertUnpaid()
    }

    @Test
    fun `a stream cancelled while held stays unpaid after release`() {
        stream.onNext(signatures().toByteArray())
        replies.cancelled = true
        stream.onError(Status.CANCELLED.asException())
        responder.releasePayment()
        assertUnpaid()
    }

    @Test
    fun `a payment that failed to deliver can be retried and pays once`() {
        stream.onNext(signatures().toByteArray())
        replies.cancelled = true
        responder.releasePayment()
        assertUnpaid()
        val out = Replies()
        val retry = server.handle(SUBMIT_INTENT, out)
        retry.onNext(signatures(retry, out).toByteArray())
        responder.releasePayment()
        assertEquals(Status.Code.OK, out.status)
        assertEquals(15_000_000L, balance())
        assertEquals(listOf("violation", "ok"), payments())
    }

    @Test
    fun `another issued id after settlement is refused`() {
        stream.onNext(signatures().toByteArray())
        responder.releasePayment()
        assertEquals(Status.Code.OK, replies.status)
        val fresh = issue()
        val out = Replies()
        server.handle(SUBMIT_INTENT, out).onNext(changed { setId(id.toBuilder().setValue(fresh)) }.toByteArray())
        assertEquals(Status.Code.PERMISSION_DENIED, out.status)
        assertEquals(15_000_000L, balance())
        assertEquals(listOf("ok", "violation"), payments())
    }

    private object Bytes : MethodDescriptor.Marshaller<ByteArray> {
        override fun stream(value: ByteArray): InputStream = value.inputStream()
        override fun parse(stream: InputStream): ByteArray = stream.readBytes()
    }

    /** Signs, half-closes and optionally cancels over the real in-process transport, then releases. */
    private fun halfClosed(cancel: Boolean, beforeRelease: () -> Unit = {}): Status.Code {
        val channel = server.channelBuilder().build()
        val method = MethodDescriptor.newBuilder(Bytes, Bytes)
            .setType(MethodDescriptor.MethodType.BIDI_STREAMING).setFullMethodName(SUBMIT_INTENT).build()
        val received = LinkedBlockingQueue<ByteArray>()
        val status = CompletableFuture<Status.Code>()
        lateinit var call: ClientCallStreamObserver<ByteArray>
        ClientCalls.asyncBidiStreamingCall(channel.newCall(method, CallOptions.DEFAULT), object : ClientResponseObserver<ByteArray, ByteArray> {
            override fun beforeStart(requestStream: ClientCallStreamObserver<ByteArray>) { call = requestStream }
            override fun onNext(value: ByteArray) { received += value }
            override fun onError(t: Throwable) { status.complete(Status.fromThrowable(t).code) }
            override fun onCompleted() { status.complete(Status.Code.OK) }
        })
        call.onNext(original.toByteArray())
        val params = SubmitIntentResponse.parseFrom(received.poll(5, TimeUnit.SECONDS)).serverParameters
        intent.apply(params.serverParametersList.map { ServerParameter.newInstance(it) })
        call.onNext(intent.requestToSubmitSignatures().toByteArray())
        call.onCompleted()
        // Let the server read the signatures and the half-close, so the cancel lands after both.
        Thread.sleep(300)
        if (cancel) call.cancel("client cancelled", null).also { Thread.sleep(300) }
        beforeRelease()
        responder.releasePayment()
        return status.get(5, TimeUnit.SECONDS).also { channel.shutdownNow() }
    }

    @Test
    fun `a payment run's held price stream is never pinged`() {
        val pinging = ScriptedServer(armed, pingMillis = 20) { violations += it }
        try {
            val out = Replies()
            pinging.handle(rates, out)
            val opening = out.messages.size
            Thread.sleep(200)
            assertEquals(opening, out.messages.size)
            assertEquals(0 to 0, pinging.openLiveStreams)
        } finally {
            pinging.shutdown()
        }
    }

    @Test
    fun `half-closing after the signatures still settles on release`() {
        assertEquals(Status.Code.OK, halfClosed(cancel = false))
        assertEquals(15_000_000L, balance())
        assertEquals(listOf("ok"), payments())
    }

    @Test
    fun `a cancel after the half-close leaves the payment unpaid`() {
        assertEquals(Status.Code.CANCELLED, halfClosed(cancel = true))
        assertNull(ledger.paidBy)
        assertEquals(25_000_000L, balance())
        assertEquals(listOf("violation"), payments())
    }

    @Test
    fun `a retry before the release after a cancel past the half-close pays once`() {
        assertEquals(Status.Code.CANCELLED, halfClosed(cancel = true) { stream.onNext(signatures().toByteArray()) })
        assertEquals(Status.Code.OK, replies.status)
        assertEquals(15_000_000L, balance())
        assertEquals(listOf("violation", "ok"), payments())
    }

    // grpc notifies the server's listener of a cancel before the client's, so an answer written to
    // a cancelled call can reach the client ahead of its own CANCELLED.
    @Test fun `a cancel after the half-close is logged and freed but answers nothing`() = cancelledCall(halfClosed = true)
    @Test fun `a cancel before the half-close is logged and freed but answers nothing`() = cancelledCall(halfClosed = false)

    private fun cancelledCall(halfClosed: Boolean) {
        val out = CancellableCall()
        val held = server.handle(SUBMIT_INTENT, out)
        held.onNext(signatures(held, out.replies).toByteArray())
        if (halfClosed) held.onCompleted()
        out.cancel()
        // grpc then reports the cancel to the request side of a call the client had not half-closed.
        if (!halfClosed) held.onError(Status.CANCELLED.asException())
        assertEquals(emptyList(), out.afterCancel)
        assertEquals(listOf("violation"), payments())
        // The claim is free: a retry is admitted and pays once.
        val retryOut = Replies()
        val retry = server.handle(SUBMIT_INTENT, retryOut)
        retry.onNext(signatures(retry, retryOut).toByteArray())
        responder.releasePayment()
        assertEquals(Status.Code.OK, retryOut.status)
        assertEquals(15_000_000L, balance())
        assertEquals(listOf("violation", "ok"), payments())
    }

    @Test
    fun `manual dwell pays once without a release`() {
        responder.withState { ledger.releaseAfterMs = 50 }
        stream.onNext(signatures().toByteArray())
        assertEquals(Status.Code.OK, awaitStatus())
        assertEquals(15_000_000L, balance())
        assertEquals(listOf("ok"), payments())
    }

    @Test
    fun `a hold nobody releases times out unpaid`() {
        responder.withState { ledger.holdTimeoutMs = 50 }
        stream.onNext(signatures().toByteArray())
        assertUnpaid()
    }

    private fun assertUnpaid() {
        assertEquals(Status.Code.PERMISSION_DENIED, awaitStatus())
        assertEquals(1, replies.messages.size)
        assertNull(ledger.paidBy)
        assertEquals(25_000_000L, balance())
        assertEquals(listOf("violation"), payments())
    }

    private fun awaitStatus(): Status.Code? {
        val until = System.currentTimeMillis() + 5_000
        while (replies.status == null && System.currentTimeMillis() < until) Thread.sleep(10)
        return replies.status
    }

    private fun payments() = armed.log.lines().filter { it.startsWith(SUBMIT_INTENT_PAYMENT) }.map { it.substringAfterLast(' ') }

    @Test
    fun `release before the signatures still requires both signed messages`() {
        responder.releasePayment()
        val signed = signatures()
        assertNull(replies.status)
        assertNull(ledger.paidBy)
        stream.onNext(signed.toByteArray())
        assertEquals(Status.Code.OK, replies.status)
        assertEquals(15_000_000L, balance())
    }

    @Test
    fun `each held stream serves a fresh recorded USD rate`() {
        val before = System.currentTimeMillis() / 1000
        val first = rate()
        val second = rate()
        for (served in listOf(first, second)) {
            assertTrue(ledger.isServed(served))
            assertEquals("usd", served.exchangeRate.currencyCode)
            assertEquals(1.0, served.exchangeRate.exchangeRate)
            assertTrue(served.exchangeRate.timestamp.seconds in before..System.currentTimeMillis() / 1000)
        }
    }

    // Sign each changed message so a stale signature cannot mask the rule under test.
    private fun changed(edit: SubmitIntentRequest.SubmitActions.Builder.() -> Unit): SubmitIntentRequest {
        val actions = original.submitActions.toBuilder().clearSignature().apply(edit)
        val signature = signer.sign(actions.build().toByteArray())
        actions.setSignature(Signature.newBuilder().setValue(ByteString.copyFrom(signature)))
        return original.toBuilder().setSubmitActions(actions).build()
    }

    private fun payment(edit: Transaction.SendPublicPaymentMetadata.Builder.() -> Unit) = changed {
        setMetadata(metadata.toBuilder().setSendPublicPayment(metadata.sendPublicPayment.toBuilder().apply(edit)))
    }

    private fun transfer(edit: Transaction.NoPrivacyTransferAction.Builder.() -> Unit) = changed {
        val action = getActions(0)
        setActions(0, action.toBuilder().setNoPrivacyTransfer(action.noPrivacyTransfer.toBuilder().apply(edit)))
    }

    private fun deny(request: SubmitIntentRequest) = denyBytes(request.toByteArray())

    private fun denyBytes(bytes: ByteArray, method: String = SUBMIT_INTENT_PAYMENT) {
        stream.onNext(bytes)
        assertEquals(Status.Code.PERMISSION_DENIED, replies.status)
        assertEquals(listOf("$method violation"), armed.log.lines().filter { it.startsWith(SUBMIT_INTENT) })
        assertNull(ledger.paidBy)
        assertEquals(25_000_000L, balance())
    }

    @Test fun `1 non payment metadata`() =
        denyBytes(changed { clearMetadata() }.toByteArray(), SUBMIT_INTENT)

    @Test fun `2 withdrawal`() = deny(payment { setIsWithdrawal(true) })
    @Test fun `2 indirect`() = deny(payment { setIsIndirectSend(true) })
    @Test fun `3 unissued id`() = deny(changed { clearId() })

    @Test
    fun `3 paid id cannot be replayed`() {
        val request = original.toByteArray()
        stream.onNext(signatures().toByteArray())
        responder.releasePayment()
        assertEquals(Status.Code.OK, replies.status)
        val replay = Replies()
        server.handle(SUBMIT_INTENT, replay).onNext(request)
        assertEquals(Status.Code.PERMISSION_DENIED, replay.status)
        assertEquals("$SUBMIT_INTENT_PAYMENT violation", armed.log.lines().last())
        assertEquals(15_000_000L, balance())
    }

    @Test fun `4 owner differs from login`() = deny(changed { setOwner(metadata.sendPublicPayment.destinationOwner) })
    @Test fun `4 bad signature`() = deny(original.toBuilder().setSubmitActions(
        original.submitActions.toBuilder().setSignature(Signature.newBuilder().setValue(ByteString.copyFrom(ByteArray(64)))),
    ).build())
    @Test fun `5 two actions`() = deny(changed { addActions(getActions(0)) })
    @Test fun `5 wrong action id`() = deny(changed { setActions(0, getActions(0).toBuilder().setId(1)) })
    @Test fun `5 wrong action type`() = deny(changed { setActions(0, getActions(0).toBuilder().clearNoPrivacyTransfer()) })
    @Test fun `5 wrong authority`() = deny(transfer { setAuthority(destination) })
    @Test fun `6 wrong source`() = deny(transfer { setSource(destination) })
    @Test fun `6 wrong destination`() = deny(payment { setDestination(source) })
    @Test fun `6 wrong destination owner`() = deny(payment { setDestinationOwner(source) })
    @Test fun `7 wrong metadata mint`() = deny(payment { setMint(source) })
    @Test fun `7 wrong transfer mint`() = deny(transfer { setMint(source) })
    @Test fun `7 wrong transfer amount`() = deny(transfer { setAmount(1) })
    @Test fun `7 wrong metadata quarks`() = deny(payment { setClientExchangeData(clientExchangeData.toBuilder().setQuarks(1)) })
    @Test fun `8 no exchange data`() = deny(payment { clearClientExchangeData() })
    @Test fun `8 wrong native amount`() = deny(payment { setClientExchangeData(clientExchangeData.toBuilder().setNativeAmount(1.0)) })
    @Test fun `8 wrong exchange mint`() = deny(payment { setClientExchangeData(clientExchangeData.toBuilder().setMint(source)) })

    @Test
    fun `8 unserved rate with the same price`() = deny(payment {
        val rate = clientExchangeData.coreMintFiatExchangeRate.toBuilder().clearSignature()
        setClientExchangeData(clientExchangeData.toBuilder().setCoreMintFiatExchangeRate(rate))
    })

    @Test fun `9 wrong chat`() = deny(wrongMetadata(ByteArray(16), requestId.value.toByteArray()))
    @Test fun `9 wrong request`() = deny(wrongMetadata(chatId.value.toByteArray(), ByteArray(16)))

    private fun wrongMetadata(chat: ByteArray, request: ByteArray) = changed {
        val data = checkNotNull(buildRequestedPaymentMetadata(ChatId(chat), request))
        setMetadata(metadata.toBuilder().setAppMetadata(metadata.appMetadata.toBuilder().setValue(ByteString.copyFrom(data))))
    }

    @Test
    fun `9 malformed app metadata`() = deny(changed {
        setMetadata(metadata.toBuilder().setAppMetadata(metadata.appMetadata.toBuilder().setValue(ByteString.copyFrom(byteArrayOf(0)))))
    })

    @Test
    fun `10 invalid compact signature even after early release`() {
        responder.releasePayment()
        val request = signatures()
        val wrong = request.submitSignatures.toBuilder().setSignatures(0, original.submitActions.signature)
        deny(request.toBuilder().setSubmitSignatures(wrong).build())
    }

    @Test
    fun `10 truncated signature`() {
        val request = signatures()
        val short = Signature.newBuilder().setValue(ByteString.copyFrom(ByteArray(63)))
        deny(request.toBuilder().setSubmitSignatures(request.submitSignatures.toBuilder().setSignatures(0, short)).build())
    }

    @Test
    fun `10 two signatures`() {
        val request = signatures()
        val extra = request.submitSignatures.toBuilder().addSignatures(request.submitSignatures.getSignatures(0))
        deny(request.toBuilder().setSubmitSignatures(extra).build())
    }

    @Test fun `malformed first frame`() = denyBytes(byteArrayOf(0), SUBMIT_INTENT)

    @Test
    fun `malformed signatures frame`() {
        stream.onNext(original.toByteArray())
        denyBytes(byteArrayOf(0))
    }
}
