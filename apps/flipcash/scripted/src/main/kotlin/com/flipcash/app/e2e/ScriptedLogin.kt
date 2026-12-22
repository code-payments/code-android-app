package com.flipcash.app.e2e

import java.math.BigInteger
import java.security.SecureRandom

/**
 * Signs a scripted run in without a key ever leaving the app process.
 *
 * The test launches [TRIGGER], which names no account. An armed launch swaps it for a login link
 * built around a key generated here, so the key is in no launch intent (the system logs those),
 * no test argument and no test artifact. The link carries the key in its fragment, which the
 * deep-link analytics event drops; a key in the path would reach it.
 */
object ScriptedLogin {
    /** The same opaque trigger the iOS scripted run opens. */
    const val TRIGGER = "flipcash://e2e-scripted-login"

    private const val LOGIN_LINK = "https://app.flipcash.com/login#e="
    private const val ALPHABET = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"

    @Volatile
    private var key: String? = null

    /**
     * The login link to hand the app in place of [data], or null to leave the launch alone.
     * Only the exact trigger, in an armed process, on a first creation gets one: a recreated
     * activity keeps the session it already has.
     */
    internal fun linkFor(data: String?, armed: Boolean, firstCreation: Boolean, newKey: () -> String): String? =
        if (armed && firstCreation && data == TRIGGER) LOGIN_LINK + newKey() else null

    /** A fresh throwaway key, Base58 over 16 random bytes, remembered for [keyOccurrences]. */
    internal fun newKey(): String {
        val entropy = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return base58(entropy).also { key = it }
    }

    /**
     * How many times this run's key appears in [text], or null when no key was generated. Lets a
     * test check a log for the key without holding or printing it.
     */
    fun keyOccurrences(text: String): Int? {
        val current = key ?: return null
        var count = 0
        var at = text.indexOf(current)
        while (at >= 0) {
            count++
            at = text.indexOf(current, at + 1)
        }
        return count
    }

    internal fun base58(bytes: ByteArray): String {
        var n = BigInteger(1, bytes)
        val base = BigInteger.valueOf(58)
        val out = StringBuilder()
        while (n.signum() > 0) {
            val (q, r) = n.divideAndRemainder(base)
            out.append(ALPHABET[r.toInt()])
            n = q
        }
        for (b in bytes) {
            if (b.toInt() != 0) break
            out.append(ALPHABET[0])
        }
        return out.reverse().toString()
    }
}
