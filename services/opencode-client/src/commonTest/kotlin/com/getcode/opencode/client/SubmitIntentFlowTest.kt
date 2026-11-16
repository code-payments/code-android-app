package com.getcode.opencode.client

import com.codeinc.opencode.wire.common.v1.Blockhash
import com.codeinc.opencode.wire.common.v1.ServerPing
import com.codeinc.opencode.wire.common.v1.Signature
import com.codeinc.opencode.wire.common.v1.SolanaAccountId
import com.codeinc.opencode.wire.currency.v1.CoreMintFiatExchangeRate
import com.codeinc.opencode.wire.currency.v1.StreamLiveMintDataResponse
import com.codeinc.opencode.wire.currency.v1.VerifiedCoreMintFiatExchangeRate
import com.codeinc.opencode.wire.transaction.v1.FeePaymentServerParameter
import com.codeinc.opencode.wire.transaction.v1.NoPrivacyTransferServerParameter
import com.codeinc.opencode.wire.transaction.v1.NoncedTransactionMetadata
import com.codeinc.opencode.wire.transaction.v1.SubmitIntentResponse
import com.codeinc.opencode.wire.transaction.v1.ServerParameter as WireServerParameter
import com.getcode.ed25519kmp.Ed25519
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.parity.parityIntents
import com.getcode.opencode.parity.parityServerParameters
import com.getcode.opencode.solana.intents.IntentType
import com.getcode.opencode.solana.intents.ServerParameter
import com.getcode.opencode.transport.GrpcStatusException
import com.getcode.opencode.transport.GrpcTransport
import com.getcode.solana.keys.Mint
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.ByteString.Companion.toByteString
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * [TransactionClient.submitIntent] and [CurrencyClient.verifiedRate] over scripted streams. Each
 * message the client writes must equal [SubmitIntentCodec]'s bytes for the same intent, which the
 * OCP parity fixture already holds equal to protobuf-java. Nothing reaches a server.
 */
class SubmitIntentFlowTest {

    private val fixture = Json.parseToJsonElement(readTestResource("ocp_client_parity.json")).jsonObject
    private val owner = Ed25519.createKeyPair(fixture.getValue("ownerSeed").jsonPrimitive.content.unhex())
    private val recordedRates = fixture.getValue("responses").jsonObject.getValue("liveMintDataRates").jsonObject
        .getValue("bytes").jsonPrimitive.content.unhex()

    private fun intent(name: String): IntentType {
        val rates = StreamLiveMintDataResponse.ADAPTER.decode(recordedRates).data_!!
        val cad = LiveMintDataRequests.verifiedRate(rates, CurrencyCode.CAD)!!
        return parityIntents(owner, Mint.usdf, cad).first { it.first == name }.second
    }

    @Test
    fun sendsActionsThenSignaturesAndReturnsSuccess() = runTest {
        val expected = intent("multiTransferWithAppMetadata")
        val params = parityServerParameters(expected)
        val transport = ScriptedSubmit { inbound, reply ->
            assertContentEquals(SubmitIntentCodec.submitActions(expected, owner), inbound.receive())
            reply(SubmitIntentResponse(server_parameters = SubmitIntentResponse.ServerParameters(server_parameters = params.map { it.toWireForTest() })))
            expected.apply(params)
            assertContentEquals(SubmitIntentCodec.submitSignatures(expected), inbound.receive())
            reply(SubmitIntentResponse(success = SubmitIntentResponse.Success()))
        }
        val result = TransactionClient(transport).submitIntent(intent("multiTransferWithAppMetadata"), owner)
        assertEquals(SubmitIntentResult.Success, result)
        assertEquals(2, transport.received)
    }

    @Test
    fun anErrorBeforeSigningEndsWithoutSignatures() = runTest {
        val transport = ScriptedSubmit { inbound, reply ->
            inbound.receive()
            reply(SubmitIntentResponse(error = SubmitIntentResponse.Error(code = SubmitIntentResponse.Error.Code.STALE_STATE)))
        }
        val result = TransactionClient(transport).submitIntent(intent("transferWithAppMetadata"), owner)
        assertEquals(SubmitIntentResult.Error.Code.StaleState, assertIs<SubmitIntentResult.Error>(result).code)
        assertEquals(1, transport.received)
    }

    @Test
    fun aStreamThatEndsWithoutAResultIsIncomplete() = runTest {
        val transport = ScriptedSubmit { inbound, _ -> inbound.receive() }
        assertFailsWith<SubmitIntentIncompleteException> {
            TransactionClient(transport).submitIntent(intent("transferWithAppMetadata"), owner)
        }
    }

    @Test
    fun aSecondSetOfServerParametersIsRefused() = runTest {
        val expected = intent("transferWithAppMetadata")
        val params = SubmitIntentResponse(
            server_parameters = SubmitIntentResponse.ServerParameters(server_parameters = parityServerParameters(expected).map { it.toWireForTest() }),
        )
        val transport = ScriptedSubmit { inbound, reply ->
            inbound.receive()
            reply(params)
            inbound.receive()
            reply(params)
        }
        assertFailsWith<SubmitIntentIncompleteException> { TransactionClient(transport).submitIntent(intent("transferWithAppMetadata"), owner) }
    }

    @Test
    fun transportFailuresPropagate() = runTest {
        val transport = ScriptedSubmit { inbound, _ ->
            inbound.receive()
            throw GrpcStatusException(14, "UNAVAILABLE")
        }
        assertEquals(14, assertFailsWith<GrpcStatusException> { TransactionClient(transport).submitIntent(intent("transferWithAppMetadata"), owner) }.code)
    }

    /** CAD from the recorded protobuf-java batch, USD from a constructed one: each keeps the bytes the server signed. */
    @Test
    fun verifiedRateKeepsTheBytesTheServerSigned() = runTest {
        val usd = VerifiedCoreMintFiatExchangeRate(
            exchange_rate = CoreMintFiatExchangeRate(currency_code = "usd", exchange_rate = 1.0),
            signature = Signature(value_ = ByteArray(64) { 4 }.toByteString()),
        )
        val unsigned = usd.copy(exchange_rate = usd.exchange_rate!!.copy(currency_code = "eur"), signature = null)
        val second = StreamLiveMintDataResponse(
            data_ = StreamLiveMintDataResponse.LiveData(
                core_mint_fiat_exchange_rates = com.codeinc.opencode.wire.currency.v1.VerifiedCoreMintFiatExchangeRateBatch(exchange_rates = listOf(unsigned, usd)),
            ),
        ).encode()
        val stream = RateStream(StreamLiveMintDataResponse(ping = ServerPing()).encode(), recordedRates, second)

        val cad = CurrencyClient(stream).verifiedRate(CurrencyCode.CAD)
        val recordedCad = StreamLiveMintDataResponse.ADAPTER.decode(recordedRates).data_!!.core_mint_fiat_exchange_rates!!
            .exchange_rates.single { it.exchange_rate?.currency_code == "cad" }
        assertContentEquals(recordedCad.encode(), cad.encodedRate)
        assertEquals(null, cad.encodedReserve)

        val usdState = CurrencyClient(RateStream(second)).verifiedRate(CurrencyCode.USD)
        assertContentEquals(usd.encode(), usdState.encodedRate)
        assertEquals(1.0, usdState.exchangeRate)

        // An unsigned rate is never returned, however it is labelled.
        val eurOnly = RateStream(second)
        assertFailsWith<NoSuchElementException> { CurrencyClient(eurOnly).verifiedRate(CurrencyCode.EUR) }
    }
}

/** A SubmitIntent stream run by [script], which reads the client's messages and replies. */
private class ScriptedSubmit(
    private val script: suspend (inbound: Channel<ByteArray>, reply: suspend (SubmitIntentResponse) -> Unit) -> Unit,
) : GrpcTransport {
    var received = 0

    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> = channelFlow {
        assertEquals(SubmitIntentCodec.METHOD, method)
        val inbound = Channel<ByteArray>(Channel.UNLIMITED)
        val reader = launch { requests.collect { received++; inbound.send(it) } }
        script(inbound) { send(it.encode()) }
        reader.cancel()
    }

    override suspend fun unary(method: String, request: ByteArray): ByteArray = error("unary $method")
    override fun close() = Unit
}

/** A StreamLiveMintData stream that sends [messages] after the open request, then ends. */
private class RateStream(private vararg val messages: ByteArray) : GrpcTransport {
    override fun bidiStream(method: String, requests: Flow<ByteArray>): Flow<ByteArray> = channelFlow {
        assertEquals(CurrencyClient.STREAM_LIVE_MINT_DATA, method)
        val reader = launch { requests.collect { } }
        messages.forEach { send(it) }
        reader.cancel()
    }

    override suspend fun unary(method: String, request: ByteArray): ByteArray = error("unary $method")
    override fun close() = Unit
}

private fun ServerParameter.toWireForTest() = WireServerParameter(
    action_id = actionId,
    nonces = configs.map {
        NoncedTransactionMetadata(
            nonce = SolanaAccountId(value_ = it.nonce.byteArray.toByteString()),
            blockhash = Blockhash(value_ = it.blockhash.byteArray.toByteString()),
        )
    },
    fee_payment = (parameter as? ServerParameter.Parameter.FeePayment)?.let {
        FeePaymentServerParameter(destination = SolanaAccountId(value_ = it.publicKey.byteArray.toByteString()))
    },
    no_privacy_transfer = if (parameter == null) NoPrivacyTransferServerParameter() else null,
)

private fun String.unhex(): ByteArray = chunked(2).map { it.toInt(16).toByte() }.toByteArray()
