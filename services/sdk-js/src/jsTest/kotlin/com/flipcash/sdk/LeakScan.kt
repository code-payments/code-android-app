package com.flipcash.sdk

import com.getcode.crypt.DerivePath
import com.getcode.crypt.MnemonicCache
import com.getcode.crypt.MnemonicPhrase
import kotlin.test.fail

/**
 * Searches renderings of SDK objects for the secret behind [phrase], in every form a leak could
 * take: three consecutive words, the entropy and the owner's seed or private key as base58, base64
 * or hex, and eight consecutive bytes of either as signed (Kotlin's `Int8Array`) or unsigned numbers.
 *
 * Words and bytes are matched as token sequences, not substrings, because `util.inspect` prints a
 * list as quoted items padded into columns; a substring search for "w1 w2 w3" misses that.
 */
internal class LeakScan(private val phrase: MnemonicPhrase) {

    private val owner = phrase.getSolanaKeyPair(DerivePath.primary)
    private val entropy = MnemonicCache.cachedCode.toEntropy(phrase.words)

    // The first half of the 64-byte private key is the seed; the second half is the public key, which isn't secret.
    private val secretBytes = mapOf("entropy" to entropy, "seed" to owner.privateKeyBytes.copyOf(32))

    private val strings: Map<String, String> = buildMap {
        put("entropy b58", phrase.getBase58EncodedEntropy())
        put("entropy b64", phrase.getBase64EncodedEntropy())
        owner.seed?.let { put("seed b58", it) }
        put("private key b58", owner.privateKey)
        secretBytes.forEach { (name, bytes) -> put("$name hex", bytes.toHex()) }
    }

    /** Fails naming the form of the first leak found in [text], without printing the secret. */
    fun assertClean(what: String, text: String) {
        leakIn(text)?.let { fail("$what leaks the $it") }
    }

    /** `util.inspect` with hidden and symbol properties at full depth, `JSON.stringify`, and `String()`. */
    fun assertCleanEverywhere(what: String, value: Any?) {
        assertClean("$what (inspect)", util.inspect(value, js("({ depth: null, showHidden: true, getters: true, maxArrayLength: null, maxStringLength: null })")))
        assertClean("$what (JSON)", runCatching { JSON.stringify(value) }.getOrNull() ?: "")
        assertClean("$what (String)", runCatching { js("String")(value).unsafeCast<String>() }.getOrNull() ?: "")
    }

    fun leakIn(text: String): String? {
        // Quotes, whitespace and `+` go from both sides, so a string inspect split across lines still matches.
        val compact = text.compact()
        strings.entries.firstOrNull { (name, value) ->
            text.contains(value) || compact.contains(value.compact()) || name.endsWith("hex") && compact.lowercase().contains(value)
        }?.let { return it.key }

        val words = Regex("[a-z]+").findAll(text.lowercase()).map { it.value }.toList()
        if (phrase.words.windowed(3).any { run -> words.containsRun(run) }) return "access key words"

        val numbers = Regex("-?\\d+").findAll(text).map { it.value }.toList()
        secretBytes.forEach { (name, bytes) ->
            val signed = bytes.map { it.toString() }
            val unsigned = bytes.map { (it.toInt() and 0xff).toString() }
            if (signed.windowed(8).any { numbers.containsRun(it) } || unsigned.windowed(8).any { numbers.containsRun(it) }) {
                return "$name bytes"
            }
        }
        return null
    }

    private fun List<String>.containsRun(run: List<String>): Boolean =
        indices.any { start -> start + run.size <= size && run.indices.all { this[start + it] == run[it] } }

    private fun String.compact() = replace(Regex("""[\s'"`+]"""), "")

    private fun ByteArray.toHex() = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
}

@JsModule("node:util")
@JsNonModule
internal external object util {
    fun inspect(value: Any?, options: dynamic): String
}
