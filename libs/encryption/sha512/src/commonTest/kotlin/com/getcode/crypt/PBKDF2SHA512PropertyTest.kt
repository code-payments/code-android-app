package com.getcode.crypt

import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * [PBKDF2SHA512ParityTest] compares the platform with the reference on chosen inputs; this compares
 * them on generated ones. On a target with no platform implementation it passes trivially.
 *
 * The seed is fixed, so a failure reproduces.
 */
class PBKDF2SHA512PropertyTest {

    private val random = Random(SEED)

    @Test
    fun the_platform_derives_the_same_key_as_the_reference() = repeat(CASES) {
        val password = anyText(shortest = 1)
        val salt = anyText(shortest = 0)
        val rounds = random.nextInt(1..4)
        val length = anyKeyLength()

        assertContentEquals(
            PBKDF2SHA512Reference.derive(password, salt, rounds, length),
            PBKDF2SHA512.derive(password, salt, rounds, length),
            "password=$password salt=$salt rounds=$rounds length=$length",
        )
    }

    /**
     * Lengths run past 128, where HMAC-SHA512 starts hashing the password first. A password is never
     * empty: it is a phrase's words, and the reference refuses an empty key.
     */
    private fun anyText(shortest: Int): String {
        val characters = if (random.nextInt(4) == 0) NON_ASCII else ASCII
        val length = if (random.nextInt(4) == 0) random.nextInt(126..130) else random.nextInt(shortest..200)
        return List(length) { characters.random(random) }.joinToString("")
    }

    /** Weighted to the ends of the 64-byte blocks the key is built from. */
    private fun anyKeyLength(): Int = when (random.nextInt(3)) {
        0 -> random.nextInt(1..200)
        1 -> random.nextInt(63..65)
        else -> random.nextInt(127..129)
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
        val ASCII = (' '..'~').toList()
        val NON_ASCII = "aé中☃ñ ".toList()
    }
}
