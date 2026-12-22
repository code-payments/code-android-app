package com.getcode.crypt

import kotlin.random.Random
import kotlin.random.nextInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Rules recovery phrases and key derivation must keep for any entropy, path and seed, checked over
 * generated inputs. The vector tests pin exact answers for chosen inputs; these cover the inputs
 * nobody chose.
 *
 * The seed is fixed, so a failure reproduces.
 */
class DerivationPropertyTest {

    private val random = Random(SEED)

    @Test
    fun entropy_survives_the_trip_through_its_words() = repeat(CASES) {
        val entropy = anyEntropy()
        val words = MnemonicCode.toMnemonic(entropy)

        assertContentEquals(entropy, MnemonicCode.toEntropy(words), "entropy=${entropy.toList()} words=$words")
    }

    /** The checksum catches most wrong words, not all of them; the rest must give other entropy. */
    @Test
    fun a_changed_word_never_gives_back_the_same_entropy() = repeat(CASES) {
        val entropy = anyEntropy()
        val words = MnemonicCode.toMnemonic(entropy)
        val position = random.nextInt(words.size)
        val changed = words.toMutableList()
        changed[position] = anyWordOtherThan(words[position])

        val recovered = try {
            MnemonicCode.toEntropy(changed)
        } catch (_: MnemonicException) {
            null
        }
        assertFalse(entropy.contentEquals(recovered), "word $position of $words changed to ${changed[position]}")
    }

    @Test
    fun a_path_survives_its_text_form() = repeat(CASES) {
        val path = anyPath()

        assertEquals(path.indexes, DerivePath.newInstance(path.stringRepresentation())?.indexes, path.stringRepresentation())
    }

    /**
     * Paths differ in an index, in length or in order. The hardened flag is left out of the comparison:
     * ed25519 has hardened keys only, so [Derive] hardens every index.
     */
    @Test
    fun only_the_same_seed_and_path_give_the_same_key() = repeat(CASES) {
        val seed = random.nextBytes(64)
        val path = anyPath()
        val key = Derive.derivedKey(seed, path)

        val otherSeed = seed.copyOf().also { flipABit(it) }
        val otherPath = anyPathOtherThan(path)
        val inputs = "seed=${seed.toList()} path=${path.stringRepresentation()}"

        assertContentEquals(key, Derive.derivedKey(seed.copyOf(), DerivePath(path.indexes)), inputs)
        assertFalse(key.contentEquals(Derive.derivedKey(otherSeed, path)), "$inputs otherSeed=${otherSeed.toList()}")
        assertFalse(key.contentEquals(Derive.derivedKey(seed, otherPath)), "$inputs otherPath=${otherPath.stringRepresentation()}")

        val swapped = path.withTwoIndexesSwapped() ?: return@repeat
        assertFalse(key.contentEquals(Derive.derivedKey(seed, swapped)), "$inputs swapped=${swapped.stringRepresentation()}")
    }

    /** Every length BIP39 allows, now and then all zeros or all ones. */
    private fun anyEntropy(): ByteArray {
        val size = listOf(16, 20, 24, 28, 32).random(random)
        return when (random.nextInt(20)) {
            0 -> ByteArray(size)
            1 -> ByteArray(size) { -1 }
            else -> random.nextBytes(size)
        }
    }

    /** Half the time one bit away: in the last word, that bit can be one that only the checksum holds. */
    private fun anyWordOtherThan(word: String): String {
        val list = MnemonicCode.getWordList()
        val index = list.indexOf(word)
        return if (random.nextBoolean()) list[index xor (1 shl random.nextInt(11))] else (list - word).random(random)
    }

    private fun anyPath(): DerivePath = DerivePath(List(random.nextInt(1..6)) { anyIndex() })

    private fun anyIndex(): DerivePath.Index = DerivePath.Index(
        value = when (random.nextInt(4)) {
            0 -> Int.MAX_VALUE - random.nextInt(0..2)
            1 -> random.nextInt(0..Int.MAX_VALUE)
            else -> random.nextInt(0..20)
        },
        hardened = random.nextBoolean(),
    )

    private fun anyPathOtherThan(path: DerivePath): DerivePath {
        val indexes = path.indexes
        if (random.nextInt(4) == 0) return DerivePath(indexes + anyIndex())

        val position = random.nextInt(indexes.size)
        val bit = 1 shl random.nextInt(31)
        return DerivePath(indexes.mapIndexed { i, index -> if (i == position) index.copy(value = index.value xor bit) else index })
    }

    /** Null when every index has the same value, since a swap then changes nothing. */
    private fun DerivePath.withTwoIndexesSwapped(): DerivePath? {
        val i = random.nextInt(indexes.size)
        val j = indexes.indices.filter { indexes[it].value != indexes[i].value }.randomOrNull(random) ?: return null
        val swapped = indexes.toMutableList()
        swapped[i] = indexes[j]
        swapped[j] = indexes[i]
        return DerivePath(swapped)
    }

    private fun flipABit(bytes: ByteArray) {
        val bit = random.nextInt(bytes.size * 8)
        bytes[bit / 8] = (bytes[bit / 8].toInt() xor (1 shl (bit % 8))).toByte()
    }

    private companion object {
        const val SEED = 20261222
        const val CASES = 1_000
    }
}
