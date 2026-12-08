package com.flipcash.app.onramp

import com.coinbase.onramp.api.CoinbaseApi
import com.coinbase.onramp.data.OnRampApiConfig
import com.coinbase.onramp.data.OnRampPurchaseResponse
import com.flipcash.services.models.GetJwtError
import com.flipcash.shared.onramp.coinbase.BuildConfig
import com.getcode.network.jwt.ApiProvider
import com.getcode.network.jwt.Jwt
import com.getcode.network.jwt.JwtSecuredEndpoint
import com.getcode.utils.trace
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Coinbase order calls that need no screen: each one signs a JWT for its endpoint and calls the
 * API. It keeps no state, so it lives app-wide and work that outlasts a screen can look an order up.
 */
@Singleton
class CoinbaseOrders @Inject constructor(
    private val jwtProvider: OnRampJwtProvider,
    private val endpoint: OnRampApiConfig,
    private val api: CoinbaseApi,
) {

    suspend fun lookupOrder(orderId: String): Result<OnRampPurchaseResponse.Order> {
        val path = "${endpoint.path}/$orderId"
        return execute(
            scheme = endpoint.scheme,
            host = endpoint.host,
            path = path,
            method = "GET",
            call = { jwt ->
                runCatching {
                    api.getOrderById(
                        url = "${endpoint.baseUrl}$path",
                        jwt = "Bearer $jwt",
                    )
                }.onFailure { error ->
                    if (error is HttpException) {
                        val errorBody = error.response()?.errorBody()?.string()
                        val coinbaseError = errorBody?.let { CoinbaseOnRampApiError.parse(it) }
                        trace(
                            message = "Coinbase order lookup HTTP ${error.code()}",
                            tag = "OnRamp",
                            metadata = {
                                "orderId" to orderId
                                "httpCode" to error.code().toString()
                                "errorType" to (coinbaseError?.let { it::class.simpleName } ?: "unknown")
                                "correlationId" to coinbaseError?.correlationId.orEmpty()
                                "responseBody" to errorBody.orEmpty()
                                "errorLink" to coinbaseError?.errorLink.orEmpty()
                            },
                            error = error,
                        )
                    }
                }.map { it.order }
            }
        )
    }

    /**
     * Whether Coinbase reports [orderId] failed, cancelled, expired or declined without ever
     * delivering (a `txHash` means it delivered, as [CoinbaseOnRampController.awaitOrderDelivered]
     * reads it); null when the lookup failed.
     */
    suspend fun hasFailed(orderId: String): Boolean? =
        lookupOrder(orderId).getOrNull()?.endedWithoutDelivery()

    /** Runs [call] with a JWT signed for the endpoint, mapping the verification errors the JWT call returns. */
    internal suspend fun <T> execute(
        scheme: String,
        host: String,
        path: String,
        method: String,
        call: suspend (Jwt) -> Result<T>,
    ): Result<T> {
        val apiKey = BuildConfig.COINBASE_ONRAMP_API_KEY
        return jwtProvider.provideJwtForEndpoint(
            apiKey = apiKey,
            endpoint = JwtSecuredEndpoint(
                provider = ApiProvider.Coinbase,
                scheme = scheme,
                host = host,
                path = path,
                method = method,
            ),
        ).fold(
            onSuccess = { call(it) },
            onFailure = { error ->
                trace(
                    message = "JWT request failed",
                    tag = "OnRamp",
                    metadata = {
                        "endpoint" to "$method $host$path"
                        "errorType" to error::class.simpleName.orEmpty()
                    },
                    error = error,
                )
                when (error) {
                    is GetJwtError.EmailVerificationRequired -> Result.failure(
                        OnRampAuthError.VerificationRequired(email = true)
                    )

                    is GetJwtError.PhoneVerificationRequired -> Result.failure(
                        OnRampAuthError.VerificationRequired(phone = true)
                    )

                    else -> Result.failure(error)
                }
            }
        )
    }
}

/** Whether this order ended in a terminal failure with no `txHash`: nothing was delivered, so nothing is left to sweep. */
internal fun OnRampPurchaseResponse.Order.endedWithoutDelivery(): Boolean =
    txHash == null && status.isTerminalFailureStatus()

/** An order status Coinbase won't move on from: failed, cancelled, expired or declined. */
internal fun String.isTerminalFailureStatus(): Boolean {
    val status = uppercase()
    return status.contains("FAILED") ||
        status.contains("CANCEL") ||
        status.contains("EXPIRE") ||
        status.contains("DECLINE")
}
