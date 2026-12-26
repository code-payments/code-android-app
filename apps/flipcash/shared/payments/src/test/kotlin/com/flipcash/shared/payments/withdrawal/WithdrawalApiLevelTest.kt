package com.flipcash.shared.payments.withdrawal

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The app runs from API 29. A call to a platform method newer than that crashes the device it runs on and is invisible
 * to a JVM test, which runs on a newer JDK. `BigInteger.TWO` is API 33 and was reached after every sale had finished,
 * before the send. `BigInteger.longValueExact` is API 31, and [toLongChecked] stands in for it.
 */
class WithdrawalApiLevelTest {

    @Test
    fun `the withdrawal sources call no BigInteger method newer than API 29`() {
        val sources = File("src/main/kotlin/com/flipcash/shared/payments/withdrawal")
            .walkTopDown().filter { it.extension == "kt" }.toList()
        assertEquals(true, sources.isNotEmpty(), "no sources found from ${File(".").absolutePath}")
        val found = sources.flatMap { file ->
            file.readLines().mapIndexedNotNull { index, line ->
                val code = line.substringBefore("//").takeUnless { it.trimStart().startsWith("*") }.orEmpty()
                // BigDecimal.longValueExact is API 1: only the BigInteger sources are held to toLongChecked.
                val bigInteger = file.name == "WithdrawalApproval.kt" || file.name == "WithdrawalPricing.kt"
                if (code.contains("BigInteger.TWO") || (bigInteger && code.contains(".longValueExact()"))) {
                    "${file.name}:${index + 1}: ${line.trim()}"
                } else {
                    null
                }
            }
        }
        // Money paths use BigInteger.valueOf(2L) and toLongChecked().
        assertEquals(emptyList(), found)
    }
}
