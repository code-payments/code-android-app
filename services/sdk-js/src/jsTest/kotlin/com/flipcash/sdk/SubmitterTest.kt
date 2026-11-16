package com.flipcash.sdk

import com.codeinc.flipcash.wire.common.v1.PublicKey as WirePublicKey
import com.codeinc.flipcash.wire.resolver.v1.Resolution
import com.codeinc.flipcash.wire.resolver.v1.ResolveRequest
import com.codeinc.flipcash.wire.resolver.v1.ResolveResponse
import com.codeinc.opencode.wire.common.v1.Blockhash
import com.codeinc.opencode.wire.common.v1.Signature
import com.codeinc.opencode.wire.common.v1.SolanaAccountId
import com.codeinc.opencode.wire.currency.v1.CoreMintFiatExchangeRate
import com.codeinc.opencode.wire.currency.v1.StreamLiveMintDataResponse
import com.codeinc.opencode.wire.currency.v1.VerifiedCoreMintFiatExchangeRate
import com.codeinc.opencode.wire.currency.v1.VerifiedCoreMintFiatExchangeRateBatch
import com.codeinc.opencode.wire.transaction.v1.FeePaymentServerParameter
import com.codeinc.opencode.wire.transaction.v1.NoPrivacyTransferServerParameter
import com.codeinc.opencode.wire.transaction.v1.NoncedTransactionMetadata
import com.codeinc.opencode.wire.transaction.v1.SubmitIntentRequest
import com.codeinc.opencode.wire.transaction.v1.SubmitIntentResponse
import com.codeinc.opencode.wire.transaction.v1.ServerParameter as WireServerParameter
import com.flipcash.client.BotCalls
import com.flipcash.client.ChatPaymentMetadata
import com.flipcash.client.Id
import com.flipcash.client.PaymentMetadataCodec
import com.getcode.crypt.DerivePath
import com.getcode.crypt.DerivedKey
import com.getcode.crypt.MnemonicPhrase
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.client.CurrencyClient
import com.getcode.opencode.client.SubmitIntentCodec
import com.getcode.opencode.client.TransactionClient
import com.getcode.opencode.internal.solana.extensions.newInstance
import com.getcode.opencode.model.accounts.AccountCluster
import com.getcode.opencode.model.financial.Token
import com.getcode.opencode.model.financial.usdf
import com.getcode.opencode.solana.keys.TimelockDerivedAccounts
import com.getcode.opencode.transport.GrpcStatusException
import com.getcode.opencode.transport.GrpcTransport
import com.getcode.opencode.transport.encodeCanonical
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.solana.keys.base58
import kotlinx.coroutines.await
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * [OcpPaymentSubmitter] against a fake Resolver and a fake OCP server. Each case reads the
 * SubmitIntent request the submitter wrote and checks it against values worked out here: the
 * payee's USDF vault, quarks as cents × 10,000, the chat as GroupPayment metadata, the keyed intent
 * id, and the owner's signature. The OCP parity fixture already holds the encoder equal to
 * protobuf-java for these intent types; this test holds what the submitter feeds it.
 */
class SubmitterTest {

    private val authority = DerivedKey.derive(DerivePath.primary, MnemonicPhrase.generate())
    private val owner = authority.keyPair
    private val chat = ByteArray(32) { 0x31 }
    private val alice = Payee(ByteArray(16) { 0x0A })
    private val bob = Payee(ByteArray(16) { 0x0B })

    private class Payee(val userId: ByteArray) {
        val owner = Ed25519.createKeyPair()
        val ownerKey = PublicKey(owner.publicKeyBytes.toList())
        val vault = TimelockDerivedAccounts.newInstance(owner = ownerKey, token = Token.usdf).vault.publicKey
        val id = hex(userId)
    }

    private fun pay(payee: Payee, cents: Long, key: String) =
        PaymentRequest(chat = hex(chat), to = payee.id, amount = Usd(cents), trigger = null, idempotencyKey = key)

    private suspend fun submitter(resolver: FakeResolver, ocp: FakeOcpServer): OcpPaymentSubmitter {
        js("require('libsodium-wrappers-sumo')").ready.unsafeCast<kotlin.js.Promise<Any?>>().await()
        return OcpPaymentSubmitter(authority, BotCalls(resolver), CurrencyClient(ocp), TransactionClient(ocp))
    }

    private fun resolver(vararg payees: Payee) = FakeResolver(payees.associate { it.id to it.owner.publicKeyBytes })

    private val botVault get() = AccountCluster.newInstance(authority, Token.usdf).vaultPublicKey

    @Test
    fun onePayeeIsADirectPaymentToTheirUsdfVault() = runTest {
        for ((cents, quarks) in listOf(1L to 10_000L, 1_000L to 10_000_000L)) {
            val ocp = FakeOcpServer()
            val resolver = resolver(alice, bob)
            val id = submitter(resolver, ocp).submit(listOf(pay(alice, cents, "k-$cents")))

            val expectedId = intentIdFor(owner, listOf("k-$cents"))
            assertEquals(expectedId.base58(), id)
            assertEquals(listOf(alice.id), resolver.resolved)

            val actions = ocp.submitActions()
            assertContentEquals(expectedId.byteArray, actions.id!!.value_.toByteArray())
            assertContentEquals(owner.publicKeyBytes, actions.owner!!.value_.toByteArray())
            assertSignedBy(actions)

            val payment = assertNotNull(actions.metadata!!.send_public_payment)
            assertKey(botVault, payment.source)
            assertKey(alice.vault, payment.destination)
            assertKey(alice.ownerKey, payment.destination_owner)
            assertKey(Mint.usdf, payment.mint)
            assertFalse(payment.is_withdrawal)
            val exchange = payment.client_exchange_data!!
            assertEquals(quarks, exchange.quarks)
            assertEquals(cents / 100.0, exchange.native_amount)
            assertEquals("usd", exchange.core_mint_fiat_exchange_rate!!.exchange_rate!!.currency_code)
            assertGroupPayment(actions)

            val transfer = actions.actions.mapNotNull { it.no_privacy_transfer }.single()
            assertEquals(quarks, transfer.amount)
            assertKey(botVault, transfer.source)
            assertKey(alice.vault, transfer.destination)

            assertEquals(actions.actions.size, ocp.submitSignatures().signatures.size)
        }
    }

    @Test
    fun twoPayeesAreOneMultiPayment() = runTest {
        val ocp = FakeOcpServer()
        val id = submitter(resolver(alice, bob), ocp).submit(listOf(pay(alice, 50, "kb"), pay(bob, 200, "ka")))

        assertEquals(intentIdFor(owner, listOf("ka", "kb")).base58(), id)
        assertEquals(1, ocp.submitIntentCalls)
        val actions = ocp.submitActions()
        assertSignedBy(actions)
        val multi = assertNotNull(actions.metadata!!.send_public_multi_payment)
        assertKey(botVault, multi.source)
        assertKey(Mint.usdf, multi.mint)
        assertEquals(2, multi.payments.size)
        for ((paid, expected) in multi.payments.zip(listOf(alice to 500_000L, bob to 2_000_000L))) {
            assertKey(expected.first.vault, paid.destination)
            assertKey(expected.first.ownerKey, paid.destination_owner)
            assertEquals(expected.second, paid.client_exchange_data!!.quarks)
        }
        val transfers = actions.actions.mapNotNull { it.no_privacy_transfer }
        assertEquals(listOf(500_000L, 2_000_000L), transfers.map { it.amount })
        assertEquals(listOf(alice.vault, bob.vault).map { it.byteArray.toList() }, transfers.map { it.destination!!.value_.toByteArray().toList() })
        assertGroupPayment(actions)
    }

    @Test
    fun theIntentIdDependsOnTheKeySetAndTheBot() {
        val id = intentIdFor(owner, listOf("a", "b"))
        assertEquals(32, id.byteArray.size)
        assertEquals(id, intentIdFor(owner, listOf("b", "a")))
        assertTrue(id != intentIdFor(owner, listOf("a")))
        assertTrue(id != intentIdFor(owner, listOf("a", "b", "c")))
        assertTrue(id != intentIdFor(Ed25519.createKeyPair(), listOf("a", "b")))
        // Keys may hold any character, so no join of them may let one key read as two.
        assertTrue(intentIdFor(owner, listOf("ab")) != id)
        assertTrue(intentIdFor(owner, listOf("a\nb")) != id)
        assertTrue(intentIdFor(owner, listOf("1:a1:b")) != id)
        assertTrue(intentIdFor(owner, listOf("a", "1:b")) != intentIdFor(owner, listOf("a1:", "b")))
    }

    @Test
    fun aFailedResolveIsNotSubmittedAndNeverReachesOcp() = runTest {
        val ocp = FakeOcpServer()
        val mallory = Payee(ByteArray(16) { 0x0F })
        assertFailsWith<NotSubmittedException> {
            submitter(resolver(alice), ocp).submit(listOf(pay(alice, 100, "a"), pay(mallory, 100, "m")))
        }
        assertEquals(0, ocp.submitIntentCalls)
    }

    @Test
    fun aMissingUsdRateIsNotSubmittedAndNeverReachesOcp() = runTest {
        val ocp = FakeOcpServer(rateCurrency = "eur")
        assertFailsWith<NotSubmittedException> { submitter(resolver(alice), ocp).submit(listOf(pay(alice, 100, "a"))) }
        assertEquals(0, ocp.submitIntentCalls)
    }

    @Test
    fun aServerRefusalIsNotSubmitted() = runTest {
        val ocp = FakeOcpServer(script = FakeOcpServer.Script.Refuse)
        assertFailsWith<NotSubmittedException> { submitter(resolver(alice), ocp).submit(listOf(pay(alice, 100, "a"))) }
        assertEquals(1, ocp.submitIntentCalls)
    }

    /** The stream dies once the actions left: the payment may have landed, so the desk keeps the key and the spend. */
    @Test
    fun aStreamLostAfterTheActionsKeepsTheKeyAndTheSpend() = runTest {
        val ocp = FakeOcpServer(script = FakeOcpServer.Script.DropAfterActions)
        val submitter = submitter(resolver(alice, bob), ocp)
        val triggers = Triggers()
        val round = triggers.register("round")
        val desk = Payments(
            config = PolicyConfig(dryRun = false, maxPerPayment = usd("10.00"), maxPerDay = usd("15.00")),
            triggers = triggers,
            roster = { setOf(alice.id, bob.id) },
            submitter = submitter,
            now = { 1_000_000.0 },
            onRefused = {},
        )
        fun send(payee: Payee, key: String) = PaymentRequest(hex(chat), payee.id, usd("10.00"), round.from(js("({ id: 'r1' })")), key)

        assertFailsWith<GrpcStatusException> { desk.send(listOf(send(alice, "k1"))) }
        val repeat = desk.send(listOf(send(alice, "k1"))).single()
        assertEquals("unknown", repeat.status)
        assertTrue(repeat.replayed)
        assertEquals("over-daily-cap", desk.send(listOf(send(bob, "k2"))).single().reason)
        assertEquals(1, ocp.submitIntentCalls)
    }

    private fun assertSignedBy(actions: SubmitIntentRequest.SubmitActions) {
        val signature = actions.signature!!.value_.toByteArray()
        assertTrue(Ed25519.verify(signature, actions.copy(signature = null).encodeCanonical(), owner.publicKeyBytes))
    }

    private fun assertGroupPayment(actions: SubmitIntentRequest.SubmitActions) {
        val metadata = actions.metadata!!.app_metadata!!.value_.toByteArray()
        assertEquals(ChatPaymentMetadata.GroupPayment(Id(chat)), PaymentMetadataCodec.decode(metadata))
    }

    private fun assertKey(expected: PublicKey, actual: SolanaAccountId?) =
        assertEquals(expected.byteArray.toList(), actual!!.value_.toByteArray().toList())
}

/** A Resolver that maps each user id in [owners] to its owner key; anyone else is NOT_FOUND. */
private class FakeResolver(private val owners: Map<String, ByteArray>) : GrpcTransport {
    val resolved = mutableListOf<String>()

    override suspend fun unary(method: String, request: ByteArray): ByteArray {
        assertEquals("/flipcash.resolver.v1.Resolver/Resolve", method)
        val userId = hex(ResolveRequest.ADAPTER.decode(request).identifier!!.user_id!!.value_.toByteArray())
        resolved += userId
        val ownerKey = owners[userId] ?: return ResolveResponse(result = ResolveResponse.Result.NOT_FOUND).encode()
        return ResolveResponse(resolution = Resolution(address = WirePublicKey(value_ = ownerKey.toByteString()))).encode()
    }

    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> = error("stream $method")
    override fun close() = Unit
}

/** Serves a signed USD rate on the rate stream and runs SubmitIntent by [script], recording what the client sent. */
private class FakeOcpServer(
    private val rateCurrency: String = "usd",
    private val script: Script = Script.Accept,
) : GrpcTransport {
    enum class Script { Accept, Refuse, DropAfterActions }

    var submitIntentCalls = 0
    private val sent = mutableListOf<SubmitIntentRequest>()

    fun submitActions(): SubmitIntentRequest.SubmitActions = sent.mapNotNull { it.submit_actions }.single()
    fun submitSignatures(): SubmitIntentRequest.SubmitSignatures = sent.mapNotNull { it.submit_signatures }.single()

    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> = when (method) {
        "/ocp.currency.v1.Currency/StreamLiveMintData" -> channelFlow {
            val reader = launch { requests.collect { } }
            val rate = VerifiedCoreMintFiatExchangeRate(
                exchange_rate = CoreMintFiatExchangeRate(currency_code = rateCurrency, exchange_rate = 1.0),
                signature = Signature(value_ = ByteArray(64) { 4 }.toByteString()),
            )
            send(
                StreamLiveMintDataResponse(
                    data_ = StreamLiveMintDataResponse.LiveData(
                        core_mint_fiat_exchange_rates = VerifiedCoreMintFiatExchangeRateBatch(exchange_rates = listOf(rate)),
                    ),
                ).encode(),
            )
            reader.cancel()
        }

        SubmitIntentCodec.METHOD -> channelFlow {
            submitIntentCalls++
            val inbound = Channel<ByteArray>(Channel.UNLIMITED)
            val reader = launch { requests.collect { inbound.send(it) } }
            val actions = SubmitIntentRequest.ADAPTER.decode(inbound.receive()).also { sent += it }.submit_actions!!
            when (script) {
                Script.Refuse -> send(
                    SubmitIntentResponse(error = SubmitIntentResponse.Error(code = SubmitIntentResponse.Error.Code.DENIED)).encode(),
                )
                Script.DropAfterActions -> throw GrpcStatusException(14, "UNAVAILABLE")
                Script.Accept -> {
                    send(SubmitIntentResponse(server_parameters = SubmitIntentResponse.ServerParameters(server_parameters = parametersFor(actions))).encode())
                    sent += SubmitIntentRequest.ADAPTER.decode(inbound.receive())
                    send(SubmitIntentResponse(success = SubmitIntentResponse.Success()).encode())
                }
            }
            reader.cancel()
        }

        else -> error("stream $method")
    }

    /** One nonce per action, and a fee destination for fee actions, as the server sends them. */
    private fun parametersFor(actions: SubmitIntentRequest.SubmitActions) = actions.actions.mapIndexed { index, action ->
        WireServerParameter(
            action_id = action.id,
            nonces = listOf(
                NoncedTransactionMetadata(
                    nonce = SolanaAccountId(value_ = ByteArray(32) { (0x40 + index).toByte() }.toByteString()),
                    blockhash = Blockhash(value_ = ByteArray(32) { (0x50 + index).toByte() }.toByteString()),
                ),
            ),
            fee_payment = action.fee_payment?.let {
                FeePaymentServerParameter(destination = SolanaAccountId(value_ = ByteArray(32) { 0x60 }.toByteString()))
            },
            no_privacy_transfer = if (action.fee_payment == null) NoPrivacyTransferServerParameter() else null,
        )
    }

    override suspend fun unary(method: String, request: ByteArray): ByteArray = error("unary $method")
    override fun close() = Unit
}
