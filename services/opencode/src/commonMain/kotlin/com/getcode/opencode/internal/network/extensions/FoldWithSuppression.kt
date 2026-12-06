package com.getcode.opencode.internal.network.extensions

import com.getcode.utils.SuppressibleException
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.CancellationException

fun <T, R> Result<T>.foldWithSuppression(
    onSuccess: (T) -> R,
    onFailure: (Throwable) -> R
): R = fold(
    onSuccess = onSuccess,
    onFailure = { throwable ->
        if (throwable is CancellationException) throw throwable

        val shouldSuppress = when {
            didReceiveGoAway(throwable) -> true
            else -> false
        }
        if (shouldSuppress) {
            return@fold onFailure(SuppressibleException(throwable))
        }

        onFailure(throwable)
    }
)

/**
 * Status has no equals, so the code is compared, not the instance. grpc-okhttp puts "Received
 * Goaway" in the status description and sets no cause.
 */
private fun didReceiveGoAway(throwable: Throwable): Boolean =
    throwable is StatusException &&
        throwable.status.code == Status.Code.UNAVAILABLE &&
        (throwable.status.description?.contains("Goaway") == true ||
            throwable.cause?.message?.contains("Goaway") == true)