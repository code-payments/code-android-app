package com.getcode.opencode.utils.network

import io.grpc.CallOptions
import io.grpc.Channel
import io.grpc.ClientCall
import io.grpc.ClientInterceptors
import io.grpc.Deadline
import io.grpc.Metadata
import io.grpc.MethodDescriptor
import io.grpc.MethodDescriptor.MethodType
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DefaultClientInterceptorsTest {

    private val recorder = RecordingChannel()
    private val channel: Channel = ClientInterceptors.intercept(recorder, defaultClientInterceptors())

    @Test
    fun `a unary call without its own deadline gets the default one`() {
        channel.newCall(method(MethodType.UNARY), CallOptions.DEFAULT)

        val deadline = assertNotNull(recorder.options?.deadline, "a unary call went out with no deadline")
        val remaining = deadline.timeRemaining(TimeUnit.SECONDS)
        assertTrue(remaining in 29..30, "expected about 30s left, got ${remaining}s")
    }

    @Test
    fun `a unary call keeps the deadline it set itself`() {
        val own = Deadline.after(2, TimeUnit.SECONDS)

        channel.newCall(method(MethodType.UNARY), CallOptions.DEFAULT.withDeadline(own))

        assertEquals(own, recorder.options?.deadline)
    }

    @Test
    fun `streaming calls get no deadline`() {
        for (type in listOf(MethodType.SERVER_STREAMING, MethodType.CLIENT_STREAMING, MethodType.BIDI_STREAMING)) {
            channel.newCall(method(type), CallOptions.DEFAULT)

            assertNull(recorder.options?.deadline, "$type call got a deadline")
        }
    }

    private fun method(type: MethodType): MethodDescriptor<String, String> =
        MethodDescriptor.newBuilder(StringMarshaller, StringMarshaller)
            .setType(type)
            .setFullMethodName(MethodDescriptor.generateFullMethodName("test.Service", "Call"))
            .build()

    private class RecordingChannel : Channel() {
        var options: CallOptions? = null

        override fun <ReqT, RespT> newCall(
            method: MethodDescriptor<ReqT, RespT>,
            callOptions: CallOptions,
        ): ClientCall<ReqT, RespT> {
            options = callOptions
            return object : ClientCall<ReqT, RespT>() {
                override fun start(responseListener: Listener<RespT>, headers: Metadata) = Unit
                override fun request(numMessages: Int) = Unit
                override fun cancel(message: String?, cause: Throwable?) = Unit
                override fun halfClose() = Unit
                override fun sendMessage(message: ReqT) = Unit
            }
        }

        override fun authority(): String = "test"
    }

    private object StringMarshaller : MethodDescriptor.Marshaller<String> {
        override fun stream(value: String): InputStream = ByteArrayInputStream(value.toByteArray())
        override fun parse(stream: InputStream): String = stream.readBytes().decodeToString()
    }
}
