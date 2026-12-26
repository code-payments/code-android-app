package com.flipcash.shared.payments.withdrawal

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The app runs from API 29. A call to a platform method newer than that crashes the device it runs on and is invisible
 * to a JVM test, which runs on a newer JDK. `BigInteger.TWO` is API 33 and was reached after every sale had finished,
 * before the send. `BigInteger.longValueExact` is API 31, and [toLongChecked] stands in for it.
 *
 * Every file under `payments/withdrawal` is read, not a list of the ones known today to hold a `BigInteger`.
 */
class WithdrawalApiLevelTest {

    @Test
    fun `the withdrawal sources call no BigInteger method newer than API 29`() {
        val sources = File("src/main/kotlin/com/flipcash/shared/payments/withdrawal")
            .walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.size > 1, "no sources found from ${File(".").absolutePath}")
        val found = sources.flatMap { file -> tooNew(file.name, file.readLines()) }
        // Money paths use BigInteger.valueOf(2L) and toLongChecked().
        assertEquals(emptyList(), found)
    }

    @Test
    fun `a newer BigInteger method is found in any file`() {
        val lines = listOf(
            "val a = BigInteger.TWO",
            "fun f(x: BigInteger): Long = x.longValueExact()",
            "fun g(x: BigInteger): Int = x.intValueExact()",
            "val ok = BigInteger.valueOf(2L)",
            "val d = estimate.setScale(0, rounding).longValueExact() // BigDecimal: API 1",
            "val c = x.longValueExact() // BigInteger.TWO in a comment is not a call",
            " * BigInteger.TWO in a KDoc line",
        )
        assertEquals(
            listOf("Any.kt:1", "Any.kt:2", "Any.kt:3", "Any.kt:6"),
            tooNew("Any.kt", lines).map { it.substringBefore(": ") },
        )
    }

    /** The lines of [lines] that call a platform method newer than API 29, as `name:line: text`. */
    private fun tooNew(name: String, lines: List<String>): List<String> = lines.mapIndexedNotNull { index, line ->
        val code = line.substringBefore("//").takeUnless { it.trimStart().startsWith("*") }.orEmpty()
        // BigDecimal's *ValueExact is API 1. Its receiver is the one thing in these sources that only a
        // BigDecimal has: `setScale`. Any other receiver is read as a BigInteger.
        val exact = EXACT.containsMatchIn(code) && !code.contains("setScale(")
        if (code.contains("BigInteger.TWO") || exact) "$name:${index + 1}: ${line.trim()}" else null
    }

    private companion object {
        val EXACT = Regex("""\.(long|int|short|byte)ValueExact\(\)""")
    }
}
