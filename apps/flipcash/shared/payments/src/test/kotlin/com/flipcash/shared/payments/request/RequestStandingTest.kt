package com.flipcash.shared.payments.request

import com.flipcash.services.models.GetPaymentRequestError
import kotlin.test.Test
import kotlin.test.assertEquals

/** How the server's answer and the copy this device holds settle a request's standing. */
class RequestStandingTest {

    private val open = RequestStanding.Open
    private val ended = RequestStanding.Ended
    private val unknown = RequestStanding.Unknown

    @Test
    fun `a held copy that has ended settles it without the server`() {
        assertEquals(ended, standingOf(held = ended, server = null))
        assertEquals(ended, standingOf(held = ended, server = Result.success(open)))
    }

    @Test
    fun `the server's answer decides when the held copy is open, unknown or missing`() {
        assertEquals(open, standingOf(held = open, server = Result.success(open)))
        assertEquals(ended, standingOf(held = open, server = Result.success(ended)))
        assertEquals(ended, standingOf(held = null, server = Result.success(ended)))
        assertEquals(open, standingOf(held = null, server = Result.success(open)))
        assertEquals(unknown, standingOf(held = open, server = Result.success(unknown)))
    }

    @Test
    fun `a request the server doesn't have, or won't show the account, has ended`() {
        assertEquals(ended, standingOf(held = open, server = Result.failure(GetPaymentRequestError.NotFound())))
        assertEquals(ended, standingOf(held = null, server = Result.failure(GetPaymentRequestError.Denied())))
    }

    @Test
    fun `an answer that never came leaves the held standing, and a missing copy unknown`() {
        assertEquals(open, standingOf(held = open, server = null))
        assertEquals(unknown, standingOf(held = unknown, server = null))
        assertEquals(unknown, standingOf(held = null, server = null))
        assertEquals(unknown, standingOf(held = null, server = Result.failure(IllegalStateException("offline"))))
        assertEquals(open, standingOf(held = open, server = Result.failure(IllegalStateException("offline"))))
    }
}
