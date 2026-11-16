package com.getcode.opencode.client

import com.getcode.opencode.transport.encodeCanonical
import com.codeinc.opencode.wire.common.v1.ClientPong
import com.codeinc.opencode.wire.currency.v1.StreamLiveMintDataRequest
import com.codeinc.opencode.wire.currency.v1.StreamLiveMintDataResponse
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.LiveMintDataResponse
import com.getcode.opencode.model.transactions.VerifiedExchangeState
import com.getcode.opencode.transport.GrpcTransport
import com.getcode.solana.keys.Mint
import com.squareup.wire.ofEpochSecond
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlin.time.Clock

/** `ocp.currency.v1.Currency` read calls. */
class CurrencyClient(
    private val transport: GrpcTransport,
    private val clock: Clock = Clock.System,
) {

    /**
     * Live rates and reserve states for [mints], from `StreamLiveMintData`. Answers each server ping
     * with a pong, as Android's `LiveMintDataStreamer` does; reconnecting is left to the caller.
     */
    fun streamLiveMintData(mints: List<Mint>): Flow<LiveMintDataResponse> =
        liveData(mints).mapNotNull { it.toDomain() }

    /**
     * The first server-signed core mint rate for [currency] on `StreamLiveMintData`, kept with the
     * bytes the server signed so an intent can embed it. A payment needs one fresh from the server:
     * SubmitIntent answers STALE_STATE to an old one. Suspends until the rate arrives.
     */
    suspend fun verifiedRate(currency: CurrencyCode, mints: List<Mint> = listOf(Mint.usdf)): VerifiedExchangeState =
        liveData(mints).mapNotNull { LiveMintDataRequests.verifiedRate(it, currency) }.first()

    private fun liveData(mints: List<Mint>): Flow<StreamLiveMintDataResponse.LiveData> = channelFlow {
        val requests = Channel<ByteArray>(Channel.UNLIMITED)
        requests.send(LiveMintDataRequests.open(mints).encodeCanonical())
        transport.bidiStream(STREAM_LIVE_MINT_DATA, requests.consumeAsFlow()).collect { bytes ->
            val response = StreamLiveMintDataResponse.ADAPTER.decode(bytes)
            response.data_?.let { send(it) }
            if (response.ping != null) {
                requests.send(LiveMintDataRequests.pong(clock.now().toEpochMilliseconds()).encodeCanonical())
            }
        }
        requests.close()
    }

    internal companion object {
        const val STREAM_LIVE_MINT_DATA = "/ocp.currency.v1.Currency/StreamLiveMintData"
    }
}

internal object LiveMintDataRequests {
    fun open(mints: List<Mint>) = StreamLiveMintDataRequest(
        request = StreamLiveMintDataRequest.Request(mints = mints.map { it.accountId() }),
    )

    /** Seconds only, as Android's `asProtobufTimestamp()` sends. */
    fun pong(nowMillis: Long) = StreamLiveMintDataRequest(
        pong = ClientPong(timestamp = ofEpochSecond(nowMillis / 1_000, 0)),
    )

    fun decode(bytes: ByteArray): LiveMintDataResponse? =
        StreamLiveMintDataResponse.ADAPTER.decode(bytes).data_?.toDomain()

    /** The [currency] rate in a core mint rate batch, or null when [data] holds none. */
    fun verifiedRate(data: StreamLiveMintDataResponse.LiveData, currency: CurrencyCode): VerifiedExchangeState? {
        val verified = data.core_mint_fiat_exchange_rates?.exchange_rates?.firstOrNull { rate ->
            rate.exchange_rate?.currency_code?.let(CurrencyCode::tryValueOf) == currency && rate.signature != null
        } ?: return null
        return WireVerifiedState(verified, reserve = null)
    }
}
