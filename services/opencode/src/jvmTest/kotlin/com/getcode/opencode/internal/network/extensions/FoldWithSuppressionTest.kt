package com.getcode.opencode.internal.network.extensions

import com.getcode.utils.SuppressibleException
import io.grpc.Status
import io.grpc.StatusException
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertSame

class FoldWithSuppressionTest {

    private fun failureFrom(error: Throwable): Throwable =
        Result.failure<Unit>(error).foldWithSuppression(onSuccess = { error("succeeded") }, onFailure = { it })

    /**
     * Built as grpc-okhttp 1.86's ClientFrameHandler.goAway builds it for NO_ERROR:
     * `GrpcUtil.Http2Error.statusForCode(0)` (UNAVAILABLE described "HTTP/2 error code: NO_ERROR")
     * with "Received Goaway" and the frame's debug data added to its description, and no cause.
     */
    private fun goAway(debugData: String? = null): Status {
        val status = Status.UNAVAILABLE.withDescription("HTTP/2 error code: NO_ERROR")
            .augmentDescription("Received Goaway")
        return if (debugData == null) status else status.augmentDescription(debugData)
    }

    @Test
    fun `a call the server ended with GOAWAY is suppressed`() {
        assertIs<SuppressibleException>(failureFrom(StatusException(goAway())))
        assertIs<SuppressibleException>(failureFrom(StatusException(goAway(debugData = "max_age"))))
    }

    @Test
    fun `an UNAVAILABLE that was not a GOAWAY is not suppressed`() {
        val error = StatusException(Status.UNAVAILABLE.withDescription("Unable to resolve host"))
        assertSame(error, failureFrom(error))
    }

    @Test
    fun `a GOAWAY description on another code is not suppressed`() {
        val error = StatusException(Status.INTERNAL.withDescription("Received Goaway"))
        assertSame(error, failureFrom(error))
    }
}
