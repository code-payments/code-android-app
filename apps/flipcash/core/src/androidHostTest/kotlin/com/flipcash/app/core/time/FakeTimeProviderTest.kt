package com.flipcash.app.core.time

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class FakeTimeProviderTest {

    @Test
    fun `setTime overrides current time`() {
        val provider = FakeTimeProvider(Instant.fromEpochMilliseconds(0L))
        val newTime = Instant.fromEpochMilliseconds(999_999L)

        provider.setTime(newTime)

        assertEquals(newTime, provider.now())
        assertEquals(999_999L, provider.currentTimeMillis())
    }
}
