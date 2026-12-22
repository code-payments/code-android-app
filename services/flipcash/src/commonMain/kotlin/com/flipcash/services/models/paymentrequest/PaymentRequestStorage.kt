package com.flipcash.services.models.paymentrequest

import com.codeinc.flipcash.gen.common.v1.Common
import com.codeinc.flipcash.gen.paymentrequest.v1.Model as PaymentRequestModel
import com.flipcash.services.internal.network.extensions.toByteString
import com.flipcash.services.internal.network.extensions.toPayer
import com.flipcash.services.internal.network.extensions.toPaymentRequest
import com.flipcash.services.models.chat.ChatId
import com.getcode.opencode.model.financial.Fiat
import com.google.protobuf.ByteString
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import com.google.protobuf.Timestamp
import kotlin.time.Instant

/**
 * The request as `paymentrequest.v1.PaymentRequestMetadata` bytes, the form persistence stores.
 *
 * It is the whole request at its version, so a request an update has changed is stored the same
 * way as one fetched. Text is written in the form it arrived in: a split or collection whose text
 * was opened keeps the `sealedText` it came from, so a private chat's text never reaches the
 * database in the clear. Text with neither title nor description is written unset, as it arrives.
 * A payment's intent id is never held by the app and is not written; a share paid by payment
 * keeps an empty `intent` arm so it reads back as paid by payment.
 *
 * A request of a kind the app doesn't know is written without its kind and reads back as
 * [PaymentRequest.Kind.Unsupported], which is how it renders anyway.
 */
fun PaymentRequest.encodePaymentRequest(payers: List<Payer>? = null): ByteArray {
    if (payers == null) return toMetadata().toByteArray()
    // Zero is never a valid first protobuf tag. A tagged cache row contains length-delimited
    // metadata followed by its paid rows at that same version. Old rows stay readable.
    val output = ByteArrayOutputStream()
    output.write(0)
    toMetadata().writeDelimitedTo(output)
    for (payer in payers) {
        val paid = (payer.status as? Payer.Status.Paid)?.paid ?: continue
        PaymentRequestModel.Payer.newBuilder()
            .setUserId(Common.UserId.newBuilder().setValue(payer.userId.toByteString()))
            .setNativeAmountDue(payer.amountDueQuarks / Fiat.MULTIPLIER)
            .setNativeAmountPaid(payer.amountPaidQuarks / Fiat.MULTIPLIER)
            .setPaid(paid.toProto())
            .build().writeDelimitedTo(output)
    }
    return output.toByteArray()
}

/** Decode both the original metadata-only rows and rows with a complete paid list. */
fun decodePaymentRequest(
    bytes: ByteArray,
    onPayers: (PaymentRequest, List<Payer>) -> Unit = { _, _ -> },
): PaymentRequest? = try {
    if (bytes.firstOrNull() != 0.toByte()) {
        PaymentRequestModel.PaymentRequestMetadata.parseFrom(bytes).toPaymentRequest()
    } else {
        val input = ByteArrayInputStream(bytes, 1, bytes.size - 1)
        PaymentRequestModel.PaymentRequestMetadata.parseDelimitedFrom(input)?.toPaymentRequest()?.also { request ->
            val payers = try {
                generateSequence { PaymentRequestModel.Payer.parseDelimitedFrom(input)?.toPayer() }.toList()
            } catch (_: IOException) {
                return@also // The independently framed metadata is still valid.
            }
            if (payers.size == request.payerSummary?.paidCount && payers.all { it.isPaid }) onPayers(request, payers)
        }
    }
} catch (_: IOException) {
    null
}

private fun PaymentRequest.toMetadata(): PaymentRequestModel.PaymentRequestMetadata {
    val builder = PaymentRequestModel.PaymentRequestMetadata.newBuilder()
        .setPaymentRequestId(PaymentRequestModel.PaymentRequestId.newBuilder().setValue(id.toByteString()))
        .setCreator(Common.UserId.newBuilder().setValue(creator.toByteString()))
        .setCreatedAt(createdAt.toTimestamp())
        .setStatus(status.toProto())
        .setVersion(version)
    closedAt?.let { builder.setClosedAt(it.toTimestamp()) }
    payerSummary?.let { builder.setPayerSummary(it.toProto()) }
    when (val kind = kind) {
        is PaymentRequest.Kind.GroupSplit -> builder.setGroupChat(
            PaymentRequestModel.GroupChatPaymentRequest.newBuilder()
                .setChatId(kind.chatId.toProto())
                .setSplit(kind.split.toProto()),
        )
        is PaymentRequest.Kind.GroupCollection -> builder.setGroupChat(
            PaymentRequestModel.GroupChatPaymentRequest.newBuilder()
                .setChatId(kind.chatId.toProto())
                .setCollection(kind.collection.toProto()),
        )
        is PaymentRequest.Kind.DmCollection -> builder.setDm(
            PaymentRequestModel.DmPaymentRequest.newBuilder()
                .setChatId(kind.chatId.toProto())
                .setCollection(kind.collection.toProto()),
        )
        PaymentRequest.Kind.Unsupported -> Unit
    }
    return builder.build()
}

private fun ChatId.toProto(): Common.ChatId =
    Common.ChatId.newBuilder().setValue(ByteString.copyFrom(bytes)).build()

private fun Split.toProto(): PaymentRequestModel.Split {
    val builder = PaymentRequestModel.Split.newBuilder()
        .setCurrency(currency.name.lowercase())
        .setEndsAt(endsAt.toTimestamp())
    when (val stored = sealedText ?: text) {
        is PaymentRequestText.Plain -> stored.toProto()?.let(builder::setPlaintext)
        is PaymentRequestText.Encrypted -> builder.setEncrypted(stored.toProto())
        PaymentRequestText.Undecryptable -> Unit
    }
    shares.forEach { share ->
        val shareBuilder = PaymentRequestModel.Share.newBuilder()
            .setUserId(Common.UserId.newBuilder().setValue(share.userId.toByteString()))
            .setNativeAmount(share.amount.quarks / Fiat.MULTIPLIER)
        share.paid?.let { shareBuilder.setPaid(it.toProto()) }
        builder.addShares(shareBuilder)
    }
    return builder.build()
}

private fun PaymentCollection.toProto(): PaymentRequestModel.Collection {
    val builder = PaymentRequestModel.Collection.newBuilder()
        .setCurrency(currency.name.lowercase())
    endsAt?.let { builder.setEndsAt(it.toTimestamp()) }
    when (val stored = sealedText ?: text) {
        is PaymentRequestText.Plain -> stored.toProto()?.let(builder::setPlaintext)
        is PaymentRequestText.Encrypted -> builder.setEncrypted(stored.toProto())
        PaymentRequestText.Undecryptable -> Unit
    }
    when (val amount = amount) {
        is CollectionAmount.Fixed -> builder.setFixed(
            PaymentRequestModel.Collection.FixedAmount.newBuilder()
                .setNativeAmount(amount.amount.quarks / Fiat.MULTIPLIER),
        )
    }
    return builder.build()
}

// Empty text arrives unset, and is written back the same way.
private fun PaymentRequestText.Plain.toProto(): PaymentRequestModel.PaymentRequestText? =
    if (title.isEmpty() && description.isEmpty()) null
    else PaymentRequestModel.PaymentRequestText.newBuilder().setTitle(title).setDescription(description).build()

private fun PaymentRequestText.Encrypted.toProto(): PaymentRequestModel.EncryptedPaymentRequestText =
    PaymentRequestModel.EncryptedPaymentRequestText.newBuilder()
        .setSchemeValue(scheme)
        .setNonce(ByteString.copyFrom(nonce))
        .setCiphertext(ByteString.copyFrom(ciphertext))
        .build()

private fun PayerSummary.toProto(): PaymentRequestModel.PayerSummary =
    PaymentRequestModel.PayerSummary.newBuilder()
        .setPayerCount(payerCount)
        .setPaidCount(paidCount)
        .setNativeAmountDue(amountDueQuarks / Fiat.MULTIPLIER)
        .setNativeAmountPaid(amountPaidQuarks / Fiat.MULTIPLIER)
        .build()

private fun PaidShare.toProto(): PaymentRequestModel.Paid {
    val builder = PaymentRequestModel.Paid.newBuilder().setPaidAt(paidAt.toTimestamp())
    when (how) {
        PaidShare.How.Payment -> builder.setIntent(Common.IntentId.getDefaultInstance())
        PaidShare.How.Manual -> builder.setManual(PaymentRequestModel.Paid.Manual.getDefaultInstance())
        PaidShare.How.Creator -> builder.setCreator(PaymentRequestModel.Paid.Creator.getDefaultInstance())
        PaidShare.How.Unknown -> Unit
    }
    return builder.build()
}

private fun PaymentRequestStatus.toProto(): PaymentRequestModel.PaymentRequestStatus = when (this) {
    PaymentRequestStatus.Open -> PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_OPEN
    PaymentRequestStatus.Completed -> PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_COMPLETED
    PaymentRequestStatus.Closed -> PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_CLOSED
    PaymentRequestStatus.Expired -> PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_EXPIRED
    PaymentRequestStatus.Unknown -> PaymentRequestModel.PaymentRequestStatus.PAYMENT_REQUEST_STATUS_UNKNOWN
}

private fun Instant.toTimestamp(): Timestamp =
    Timestamp.newBuilder().setSeconds(epochSeconds).setNanos(nanosecondsOfSecond).build()
