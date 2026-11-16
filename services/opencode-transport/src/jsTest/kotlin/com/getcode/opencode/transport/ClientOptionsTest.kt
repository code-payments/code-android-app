package com.getcode.opencode.transport

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** grpc-js reads the user agent only from this channel option; a typo drops it without an error. */
class ClientOptionsTest {

    @Test
    fun userAgentGoesInThePrimaryUserAgentOption() {
        val options = clientOptions("Flipcash/Bot/ChirpBot")
        assertEquals("Flipcash/Bot/ChirpBot", options["grpc.primary_user_agent"])
    }

    @Test
    fun noUserAgentSetsNoOptions() {
        val keys = js("Object.keys")(clientOptions(null)).unsafeCast<Array<String>>()
        assertTrue(keys.isEmpty())
    }
}
