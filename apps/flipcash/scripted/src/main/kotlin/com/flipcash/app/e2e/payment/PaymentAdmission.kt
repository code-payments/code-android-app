package com.flipcash.app.e2e.payment

import com.codeinc.flipcash.gen.intent.v1.Model as FlipcashIntent
import com.codeinc.opencode.gen.common.v1.Model as OcpCommon
import com.codeinc.opencode.gen.transaction.v1.OcpTransactionService as Transaction
import com.flipcash.app.e2e.ScriptedRefusal
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.annotations.InternalOpenCodeApi
import com.getcode.opencode.internal.extensions.toHash
import com.getcode.opencode.internal.network.api.intents.actions.ActionPublicTransfer
import com.getcode.opencode.internal.solana.extensions.deriveTimelockStateAccount
import com.getcode.opencode.internal.solana.extensions.deriveTimelockVaultAccount
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.solana.intents.ServerParameter
import com.getcode.opencode.solana.keys.TimelockDerivedAccounts
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.google.protobuf.ByteString

private const val LOCKOUT_DAYS: UByte = 21u

private fun refuseUnless(condition: Boolean, reason: String) {
    if (!condition) throw ScriptedRefusal(reason)
}

private fun PublicKey.value(): ByteString = ByteString.copyFrom(bytes.toByteArray())

/**
 * Rules 1 to 9 of the scripted-payment spec, for the `SubmitActions` that opens a payment
 * stream. Every failure throws [ScriptedRefusal]; reasons name the rule and never carry key or
 * signature bytes. On success the payment is left in [PaymentLedger.admitted].
 */
@OptIn(InternalOpenCodeApi::class)
internal fun PaymentLedger.admit(request: ByteArray, loginOwner: ByteString?) {
    admitted = null
    val parsed = Transaction.SubmitIntentRequest.parseFrom(request)
    refuseUnless(parsed.requestCase == Transaction.SubmitIntentRequest.RequestCase.SUBMIT_ACTIONS, "payment opens without SubmitActions")
    val actions = parsed.submitActions
    refuseUnless(actions.metadata.typeCase == Transaction.Metadata.TypeCase.SEND_PUBLIC_PAYMENT, "rule 1: not a public payment")
    val payment = actions.metadata.sendPublicPayment
    refuseUnless(!payment.isWithdrawal && !payment.isIndirectSend, "rule 2: withdrawal or indirect send")
    val intentId = actions.id.value
    refuseUnless(isPayable(intentId), "rule 3: intent id was not issued or is paid")
    refuseUnless(paidBy == null, "rule 3: the request is already paid")

    val owner = loginOwner ?: throw ScriptedRefusal("rule 4: no login owner")
    refuseUnless(actions.owner.value == owner, "rule 4: owner is not the login owner")
    val unsigned = actions.toBuilder().clearSignature().build().toByteArray()
    val signature = actions.signature.value
    refuseUnless(
        signature.size() == 64 && Ed25519.verify(signature.toByteArray(), unsigned, owner.toByteArray()),
        "rule 4: SubmitActions signature does not verify",
    )

    refuseUnless(actions.actionsCount == 1, "rule 5: not exactly one action")
    val action = actions.getActions(0)
    refuseUnless(action.id == 0 && action.typeCase == Transaction.Action.TypeCase.NO_PRIVACY_TRANSFER, "rule 5: not action 0 no_privacy_transfer")
    val transfer = action.noPrivacyTransfer
    refuseUnless(transfer.authority.value == owner, "rule 5: authority is not the owner")

    val source = vault(PublicKey(owner.toByteArray().toList()))
    val destination = vault(creatorOwner)
    refuseUnless(
        payment.source.value == source.value() && transfer.source.value == source.value(),
        "rule 6: source is not the payer's vault",
    )
    refuseUnless(
        payment.destination.value == destination.value() && transfer.destination.value == destination.value(),
        "rule 6: destination is not the creator's vault",
    )
    refuseUnless(payment.destinationOwner.value == creatorOwner.value(), "rule 6: destination owner is not the creator")

    refuseUnless(
        payment.exchangeDataCase == Transaction.SendPublicPaymentMetadata.ExchangeDataCase.CLIENT_EXCHANGE_DATA,
        "rule 8: no client exchange data",
    )
    val exchange = payment.clientExchangeData
    val usdf = Mint.usdf.value()
    refuseUnless(payment.mint.value == usdf && transfer.mint.value == usdf, "rule 7: mint is not USDF")
    refuseUnless(transfer.amount == quarks && exchange.quarks == quarks, "rule 7: amount is not the request's")
    refuseUnless(exchange.mint.value == usdf && exchange.nativeAmount == nativeAmount, "rule 8: exchange data is not the request's USDF amount")
    val rate = exchange.coreMintFiatExchangeRate
    refuseUnless(rate.exchangeRate.currencyCode == "usd" && isServed(rate), "rule 8: rate is not one this server served")

    val app = runCatching { FlipcashIntent.AppMetadata.parseFrom(actions.metadata.appMetadata.value) }.getOrNull()
    refuseUnless(
        app != null && app.chat.chatId.value == chatId && app.chat.requestedPayment.paymentRequestId.value == requestId,
        "rule 9: app metadata does not name this chat and request",
    )

    admitted = PendingPayment(
        intentId = intentId,
        owner = owner,
        source = source,
        destination = destination,
        quarks = quarks,
        nonce = PublicKey(randomBytes(32).toList()),
        blockhash = randomBytes(32).toHash(),
    )
}

@OptIn(InternalOpenCodeApi::class)
private fun PaymentLedger.vault(owner: PublicKey): PublicKey {
    val state = PublicKey.deriveTimelockStateAccount(owner, Mint.usdf, vmAuthority, LOCKOUT_DAYS).publicKey
    return PublicKey.deriveTimelockVaultAccount(state, TimelockDerivedAccounts.dataVersion).publicKey
}

/** The `ServerParameters` reply for [payment]: its nonce and blockhash for action 0. */
internal fun serverParameters(payment: PendingPayment): ByteArray =
    Transaction.SubmitIntentResponse.newBuilder().setServerParameters(
        Transaction.SubmitIntentResponse.ServerParameters.newBuilder().addServerParameters(
            Transaction.ServerParameter.newBuilder()
                .setActionId(0)
                .addNonces(
                    Transaction.NoncedTransactionMetadata.newBuilder()
                        .setNonce(OcpCommon.SolanaAccountId.newBuilder().setValue(payment.nonce.value()))
                        .setBlockhash(OcpCommon.Blockhash.newBuilder().setValue(ByteString.copyFrom(payment.blockhash.bytes.toByteArray()))),
                )
                .setNoPrivacyTransfer(Transaction.NoPrivacyTransferServerParameter.getDefaultInstance()),
        ),
    ).build().toByteArray()

/**
 * Rule 10: exactly one 64-byte signature over the compact message the shipping builder returns
 * for this payment. The builder gets a throwaway signer, since the message does not depend on it.
 */
@OptIn(InternalOpenCodeApi::class)
internal fun PendingPayment.verifySignatures(request: ByteArray) {
    val parsed = Transaction.SubmitIntentRequest.parseFrom(request)
    refuseUnless(parsed.requestCase == Transaction.SubmitIntentRequest.RequestCase.SUBMIT_SIGNATURES, "rule 10: expected SubmitSignatures")
    val signatures = parsed.submitSignatures.signaturesList
    refuseUnless(signatures.size == 1 && signatures[0].value.size() == 64, "rule 10: not exactly one 64-byte signature")
    val transfer = ActionPublicTransfer(
        id = 0,
        serverParameter = ServerParameter(0, null, listOf(ServerParameter.Config(nonce, blockhash))),
        signer = Ed25519.createKeyPair(),
        mint = Mint.usdf,
        amount = Fiat(quarks = quarks),
        source = source,
        destination = destination,
    )
    val message = transfer.compactMessages().single()
    refuseUnless(Ed25519.verify(signatures[0].value.toByteArray(), message, owner.toByteArray()), "rule 10: signature does not verify")
}
