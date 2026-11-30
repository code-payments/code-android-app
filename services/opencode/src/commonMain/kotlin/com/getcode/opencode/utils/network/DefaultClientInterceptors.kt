package com.getcode.opencode.utils.network

import com.getcode.opencode.utils.logging.LoggingClientInterceptor
import io.grpc.ClientInterceptor

/**
 * The interceptors every app channel installs, unary and streaming alike.
 */
fun defaultClientInterceptors(): List<ClientInterceptor> = listOf(
    LoggingClientInterceptor(),
    UnaryDeadlineInterceptor(),
)
