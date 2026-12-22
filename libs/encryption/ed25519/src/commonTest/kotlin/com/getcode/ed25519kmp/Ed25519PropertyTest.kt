package com.getcode.ed25519kmp

import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * Checked over generated inputs, with a fixed seed so a failure reproduces. [Ed25519ConsistencyTest]
 * already generates the inputs for the other rules: a signature verifies with its own key, and a
 * flipped bit in the signature, message or key is refused.
 */
class Ed25519PropertyTest {

    private val random = Random(SEED)

    @Test
    fun signing_the_same_message_twice_gives_the_same_signature() = repeat(CASES) {
        val seed = random.nextBytes(32)
        val message = random.nextBytes(random.nextInt(0..300))
        val pair = Ed25519Kmp.createKeyPair(seed)

        val first = Ed25519Kmp.sign(message, pair.publicKey, pair.privateKey)
        // Another signature in between, so state left over from it would show.
        Ed25519Kmp.sign(random.nextBytes(32), pair.publicKey, pair.privateKey)
        val second = Ed25519Kmp.sign(message, pair.publicKey, pair.privateKey)

        assertContentEquals(first, second, "seed=${seed.toList()} message=${message.toList()}")
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
    }
}
