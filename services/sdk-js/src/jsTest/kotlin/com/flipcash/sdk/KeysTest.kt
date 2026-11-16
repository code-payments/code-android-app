package com.flipcash.sdk

import com.getcode.crypt.MnemonicCache
import com.getcode.crypt.MnemonicException
import com.getcode.crypt.MnemonicPhrase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class KeysTest {

    private val phrase = MnemonicPhrase.generate()
    private val scan = LeakScan(phrase)

    @Test
    fun theScanFindsTheSecretInEachFormALeakTakes() {
        val owner = phrase.getSolanaKeyPair(com.getcode.crypt.DerivePath.primary)
        val leaks = mapOf(
            "the phrase object" to phrase,
            "the owner key pair" to owner,
            "a slice of words" to "x ${phrase.words.drop(4).take(3).joinToString(" ")} y",
            "the word list" to phrase.words.toTypedArray(),
            "the seed bytes" to owner.privateKeyBytes.copyOf(32),
            "the private key string" to "key=${owner.privateKey}",
        )
        leaks.forEach { (name, value) ->
            assertFailsWith<AssertionError>("scan missed $name") { scan.assertCleanEverywhere(name, value) }
        }
        // The public key is public; finding it isn't a leak.
        scan.assertCleanEverywhere("public key", owner.publicKey)
    }

    @Test
    fun aKeyFromTheEnvironmentRendersAsRedacted() {
        process.env.SDK_TEST_KEY = phrase.words.joinToString(" ")
        try {
            val key = keyFromEnv("SDK_TEST_KEY")
            scan.assertCleanEverywhere("SecretKey", key)
            assertEquals("SecretKey([redacted])", "$key")
            assertEquals("\"[redacted]\"", JSON.stringify(key))
            assertEquals(phrase.words, phraseOf(key).words)
        } finally {
            js("delete process.env.SDK_TEST_KEY")
        }
    }

    @Test
    fun aKeyFromAFileIsTrimmedAndLowercased() {
        val path = "${os.tmpdir()}/sdk-key-${phrase.getBase58EncodedEntropy().take(6)}"
        nodeFs.writeFileSync(path, "  " + phrase.words.joinToString("\n").uppercase() + "\n")
        try {
            assertEquals(phrase.words, phraseOf(keyFromFile(path)).words)
        } finally {
            nodeFs.unlinkSync(path)
        }
    }

    @Test
    fun aBadKeyFailsWithoutEchoingIt() {
        val words = phrase.words
        // A random last word still passes the 4-bit checksum one time in 16, so pick one that fails it.
        val wrongChecksum = words.firstNotNullOf { candidate ->
            val attempt = words.dropLast(1) + candidate
            attempt.takeIf {
                runCatching { MnemonicCache.cachedCode.toEntropy(it) }.exceptionOrNull() is MnemonicException.MnemonicChecksumException
            }
        }.joinToString(" ")
        val inputs = listOf(
            wrongChecksum,
            (words.dropLast(1) + "notaword").joinToString(" "),
            words.drop(1).joinToString(" "),
        )
        inputs.forEach { input ->
            process.env.SDK_TEST_KEY = input
            try {
                val error = assertFailsWith<IllegalArgumentException> { keyFromEnv("SDK_TEST_KEY") }
                scan.assertCleanEverywhere("error", error)
                scan.assertClean("error message", error.message.orEmpty())
                assertTrue(error.message.orEmpty().contains("SDK_TEST_KEY"))
                assertEquals(null, error.cause)
            } finally {
                js("delete process.env.SDK_TEST_KEY")
            }
        }
        val missing = assertFailsWith<IllegalArgumentException> { keyFromEnv("SDK_TEST_KEY_UNSET") }
        assertEquals("environment variable SDK_TEST_KEY_UNSET is not set", missing.message)
        assertFailsWith<IllegalArgumentException> { keyFromFile("/nonexistent/flipcash-key") }
    }

    @Test
    fun onlyKeysFromTheSdkAreAccepted() {
        assertFailsWith<IllegalArgumentException> { phraseOf(phrase.words.joinToString(" ")) }
        assertFailsWith<IllegalArgumentException> { phraseOf(SecretKey()) }
        val key = secretKeyOf(phrase)
        assertSame(phrase, phraseOf(key))
    }
}

@JsModule("node:fs")
@JsNonModule
internal external object nodeFs {
    fun writeFileSync(path: String, data: String)
    fun unlinkSync(path: String)
}

@JsModule("node:os")
@JsNonModule
internal external object os {
    fun tmpdir(): String
}
