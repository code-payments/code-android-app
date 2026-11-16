package com.flipcash.sdk

import com.flipcash.client.BotCalls
import com.flipcash.client.ChatPaymentMetadata
import com.flipcash.client.Id
import com.flipcash.client.PaymentMetadataCodec
import com.getcode.crypt.DerivedKey
import com.getcode.crypt.Hmac
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.client.CurrencyClient
import com.getcode.opencode.client.SubmitIntentResult
import com.getcode.opencode.client.TransactionClient
import com.getcode.opencode.internal.network.api.intents.IntentMultiTransfer
import com.getcode.opencode.internal.network.api.intents.IntentTransfer
import com.getcode.opencode.internal.solana.extensions.newInstance
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.opencode.model.financial.LocalFiat
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.solana.intents.IntentType
import com.getcode.opencode.solana.keys.TimelockDerivedAccounts
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.CancellationException

/** Fiat quarks per cent: [Fiat] holds 1,000,000 quarks to the dollar. */
private const val QUARKS_PER_CENT = 10_000L

/**
 * Pays a checked batch with one OCP intent: one payee is a `SendPublicPayment`, 2 to 10 are one
 * `SendPublicMultiPayment`, so a batch lands whole or not at all. Each payee's user id resolves to
 * their owner key, and the payment goes to that owner's USDF timelock vault, as a Flipcash app
 * payment to a user does. The intent carries the chat as `GroupPayment` app metadata.
 *
 * The intent id is an HMAC of the batch's idempotency keys under the bot's private key: the same
 * keys always give the same id, so a repeat that survives a restart reaches the server as the same
 * intent, and no one without the key can predict an id.
 */
internal class OcpPaymentSubmitter(
    private val authority: DerivedKey,
    private val calls: BotCalls,
    private val currency: CurrencyClient,
    private val transactions: TransactionClient,
) : PaymentSubmitter {

    private val owner: Ed25519.KeyPair get() = authority.keyPair

    override suspend fun submit(payments: List<PaymentRequest>): String {
        val (intent, intentId) = try {
            build(payments)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw NotSubmittedException("payment not sent: ${e.message ?: e::class.simpleName}", e)
        }
        when (val result = transactions.submitIntent(intent, owner)) {
            SubmitIntentResult.Success -> return intentId
            is SubmitIntentResult.Error -> throw NotSubmittedException("payment refused by the server: ${result.code}")
            else -> throw IllegalStateException("SubmitIntent ended with $result")
        }
    }

    private suspend fun build(payments: List<PaymentRequest>): Pair<IntentType, String> {
        val chatId = Id(idBytes(payments.first().chat, "chat"))
        val payees = payments.map { payment ->
            val payeeOwner = PublicKey(calls.resolveOwner(owner, Id(idBytes(payment.to, "to"))).toList())
            val vault = TimelockDerivedAccounts.newInstance(owner = payeeOwner, token = Token.usdf).vault.publicKey
            IntentMultiTransfer.Share(
                destination = vault,
                destinationOwner = payeeOwner,
                amount = LocalFiat.fromUsd(Fiat(quarks = payment.amount.cents * QUARKS_PER_CENT, currencyCode = CurrencyCode.USD)),
            )
        }
        val verifiedState = currency.verifiedRate(CurrencyCode.USD)
        val cluster = AccountCluster.newInstance(authority, Token.usdf)
        val metadata = PaymentMetadataCodec.encode(ChatPaymentMetadata.GroupPayment(chatId))
        val intentId = intentIdFor(owner, payments.map { it.idempotencyKey })
        val intent = if (payees.size == 1) {
            IntentTransfer.create(
                amount = payees.single().amount,
                mint = Mint.usdf,
                sourceCluster = cluster,
                destination = payees.single().destination,
                destinationOwner = payees.single().destinationOwner,
                verifiedState = verifiedState,
                appMetadata = metadata,
                intentId = intentId,
            )
        } else {
            IntentMultiTransfer.create(
                shares = payees,
                mint = Mint.usdf,
                sourceCluster = cluster,
                verifiedState = verifiedState,
                appMetadata = metadata,
                intentId = intentId,
            )
        }
        return intent to intentId.base58()
    }
}

/** HMAC-SHA256 of the sorted idempotency keys under [owner]'s private key, as a 32-byte intent id. */
internal fun intentIdFor(owner: Ed25519.KeyPair, keys: List<String>): PublicKey {
    // Each key carries its UTF-8 length, so no key's characters can pass for a boundary between two keys.
    val message = keys.sorted().joinToString("", prefix = "flipcash-sdk/intent/v1\n") { key ->
        "${key.encodeToByteArray().size}:$key"
    }.encodeToByteArray()
    return PublicKey(Hmac.hmac("HmacSHA256", owner.privateKeyBytes, message).toList())
}
