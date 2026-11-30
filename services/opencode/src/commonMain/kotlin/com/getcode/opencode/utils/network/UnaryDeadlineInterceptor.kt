package com.getcode.opencode.utils.network

import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptor
import io.grpc.MethodDescriptor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Gives a unary call that set no deadline of its own one of [deadline], counted from the call's start.
 *
 * The API stubs are wait-for-ready, which queues a call until the channel connects. Offline that is
 * never, so a call with no deadline hangs until the process dies and its caller never sees an error
 * to retry or show. A call's own `withDeadlineAfter` still wins. Streaming calls are left alone,
 * because a stream stays open for as long as it is in use.
 */
class UnaryDeadlineInterceptor(
    private val deadline: Duration = DEFAULT_DEADLINE,
) : ClientInterceptor {

    override fun <ReqT, RespT> interceptCall(
        method: MethodDescriptor<ReqT, RespT>,
        callOptions: CallOptions,
        next: Channel,
    ): ClientCall<ReqT, RespT> {
        val options = if (method.type == MethodDescriptor.MethodType.UNARY && callOptions.deadline == null) {
            callOptions.withDeadlineAfter(deadline.inWholeMilliseconds, TimeUnit.MILLISECONDS)
        } else {
            callOptions
        }
        return next.newCall(method, options)
    }

    companion object {
        // Twice iOS's 15s unary default, and the same as sendMessage's own deadline: long enough
        // that a slow but healthy call still lands.
        val DEFAULT_DEADLINE: Duration = 30.seconds
    }
}
