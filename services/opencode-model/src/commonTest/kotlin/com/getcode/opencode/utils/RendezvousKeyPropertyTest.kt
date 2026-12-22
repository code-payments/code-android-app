package com.getcode.opencode.utils

import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The rule that lets two devices meet over a scanned code, checked over generated payloads.
 *
 * The seed is fixed, so a failure reproduces.
 */
class RendezvousKeyPropertyTest {

    private val random = Random(SEED)

    @Test
    fun only_the_same_payload_gives_the_same_key() = repeat(CASES) {
        val payload = random.nextBytes(random.nextInt(1..64))
        val key = deriveRendezvousKey(payload)
        val bit = random.nextInt(payload.size * 8)
        val flipped = payload.copyOf()
        flipped[bit / 8] = (flipped[bit / 8].toInt() xor (1 shl (bit % 8))).toByte()

        assertEquals(key, deriveRendezvousKey(payload.copyOf()), "payload=${payload.toList()}")
        assertNotEquals(
            key.publicKeyBytes.toList(),
            deriveRendezvousKey(flipped).publicKeyBytes.toList(),
            "payload=${payload.toList()} with bit $bit flipped",
        )

        val i = random.nextInt(payload.size)
        val j = payload.indices.filter { payload[it] != payload[i] }.randomOrNull(random) ?: return@repeat
        val swapped = payload.copyOf()
        swapped[i] = payload[j]
        swapped[j] = payload[i]
        assertNotEquals(
            key.publicKeyBytes.toList(),
            deriveRendezvousKey(swapped).publicKeyBytes.toList(),
            "payload=${payload.toList()} with bytes $i and $j swapped",
        )
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
    }
}
