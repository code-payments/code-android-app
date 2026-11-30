package com.flipcash.app.notifications

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class MessageLineTimePlannerTest {

    // A push can post minutes after it was sent: FCM holds it in Doze, and posting waits for
    // sign-in. The line has to show when the message was sent, not when the notification went up.
    private val now = 10_000_000L

    @Test
    fun `an inlined message shows its own send time`() {
        val sent = Instant.fromEpochMilliseconds(9_000_000L)

        assertEquals(9_000_000L, planMessageLineTime(sent, pushSentTimeMillis = 9_100_000L, nowMillis = now))
    }

    @Test
    fun `a push without the message shows when the push was sent`() {
        // The server sends only the message id for a long message.
        assertEquals(9_100_000L, planMessageLineTime(null, pushSentTimeMillis = 9_100_000L, nowMillis = now))
    }

    @Test
    fun `a push with no send time shows the time it posted`() {
        assertEquals(now, planMessageLineTime(null, pushSentTimeMillis = 0L, nowMillis = now))
    }
}
