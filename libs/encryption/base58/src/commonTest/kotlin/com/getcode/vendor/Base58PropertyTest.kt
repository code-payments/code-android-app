package com.getcode.vendor

import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Rules Base58 must keep for any bytes and any text, checked over generated inputs. The vector tests
 * pin exact answers for chosen inputs; these cover the inputs nobody chose.
 *
 * The seed is fixed, so a failure reproduces.
 */
class Base58PropertyTest {

    private val random = Random(SEED)

    @Test
    fun any_bytes_survive_encode_and_decode() = repeat(CASES) {
        val bytes = anyBytes()
        val text = Base58.encode(bytes)

        assertContentEquals(bytes, Base58.decode(text), "bytes=${bytes.toList()} text=$text")
    }

    @Test
    fun any_text_in_the_alphabet_survives_decode_and_encode() = repeat(CASES) {
        val text = anyText()

        assertEquals(text, Base58.encode(Base58.decode(text)))
    }

    @Test
    fun text_with_a_character_outside_the_alphabet_is_refused() = repeat(CASES) {
        val valid = anyText()
        val position = random.nextInt(0..valid.length)
        val character = anyCharacterOutsideTheAlphabet()
        val text = valid.take(position) + character + valid.drop(position)

        val refusal = assertFailsWith<Base58.AddressFormatException.InvalidCharacter>("text=$text") { Base58.decode(text) }
        assertEquals(character to position, refusal.character to refusal.position, "text=$text")
    }

    /** Up to twice a key's length, often starting with the zeros Base58 writes one by one as '1'. */
    private fun anyBytes(): ByteArray = anyLeadingRun().let { zeros ->
        ByteArray(zeros) + random.nextBytes(random.nextInt(0..64))
    }

    private fun anyText(): String =
        "1".repeat(anyLeadingRun()) + List(random.nextInt(0..88)) { ALPHABET.random(random) }.joinToString("")

    private fun anyLeadingRun(): Int = if (random.nextBoolean()) 0 else random.nextInt(1..32)

    /** Weighted to the four letters and digits Base58 leaves out because they look alike. */
    private fun anyCharacterOutsideTheAlphabet(): Char {
        if (random.nextBoolean()) return "0OIl".random(random)
        while (true) {
            val character = random.nextInt(0..0x24F).toChar()
            if (character !in ALPHABET) return character
        }
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
        const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
    }
}
