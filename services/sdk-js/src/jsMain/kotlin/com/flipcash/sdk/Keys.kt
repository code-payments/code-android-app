package com.flipcash.sdk

import com.getcode.crypt.MnemonicCache
import com.getcode.crypt.MnemonicPhrase

/**
 * A bot's access key. The object carries nothing: the phrase lives in a module-private [WeakMap],
 * so `util.inspect`, `JSON.stringify` and string templates can't reach it, and nothing in the SDK
 * returns it, logs it or puts it in an error message.
 */
@JsExport
class SecretKey internal constructor() {
    override fun toString(): String = "SecretKey([redacted])"
    fun toJSON(): String = "[redacted]"
}

private val phrases = WeakMap<SecretKey, MnemonicPhrase>()

internal fun secretKeyOf(phrase: MnemonicPhrase): SecretKey = SecretKey().also { phrases.set(it, phrase) }

/** The phrase behind [key]; throws if [key] didn't come from [keyFromEnv] or [keyFromFile]. */
internal fun phraseOf(key: Any?): MnemonicPhrase {
    val phrase = if (key is SecretKey) phrases.get(key) else null
    return phrase ?: throw IllegalArgumentException("key must come from keyFromEnv() or keyFromFile()")
}

/** The access key (12 or 24 words) in environment variable [name]. */
@JsExport
fun keyFromEnv(name: String): SecretKey {
    require(jsTypeOf(name) == "string" && name.isNotBlank()) { "keyFromEnv() takes a variable name" }
    val value: dynamic = process.env[name]
    require(jsTypeOf(value) == "string" && value.unsafeCast<String>().isNotBlank()) { "environment variable $name is not set" }
    return parseKey(value.unsafeCast<String>(), "environment variable $name")
}

/** The access key (12 or 24 words) in the file at [path]. */
@JsExport
fun keyFromFile(path: String): SecretKey {
    require(jsTypeOf(path) == "string" && path.isNotBlank()) { "keyFromFile() takes a path" }
    // The fs error is dropped rather than attached as a cause; it names only the path, which is in our message.
    val text = try {
        fs.readFileSync(path, "utf8")
    } catch (_: Throwable) {
        null
    }
    return parseKey(text ?: throw IllegalArgumentException("could not read the access key file $path"), "the file $path")
}

/**
 * Validates the words, including the BIP-39 checksum. The library's exceptions can name the bad
 * word, so they are swallowed and replaced with one that names only [source].
 */
internal fun parseKey(text: String, source: String): SecretKey {
    val words = text.trim().lowercase().split(WHITESPACE)
    val valid = (words.size == 12 || words.size == 24) &&
        runCatching { MnemonicCache.cachedCode.toEntropy(words) }.isSuccess
    require(valid) { "$source does not hold a valid 12 or 24 word access key" }
    return secretKeyOf(MnemonicPhrase.newInstance(words)!!)
}

private val WHITESPACE = Regex("""\s+""")

internal external val process: dynamic

@JsModule("node:fs")
@JsNonModule
internal external object fs {
    fun readFileSync(path: String, encoding: String): String
}
