package com.getcode.buildlogic.testsources

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

// settings.gradle.kts can't import build-logic, so it repeats the test-source directory lists.
// A name added only to the plugin side keeps a module's test task but drops it from
// `flipcashTestDebug`, and its tests are silently skipped. This test keeps the copies equal.
class HostTestSourcesDriftTest {

    // Gradle runs tests from the project dir: build-logic/convention.
    private val settings = File("../../settings.gradle.kts").readText()

    private fun settingsList(name: String): List<String> {
        val match = Regex("""val $name = listOf\(([^)]*)\)""").find(settings)
        assertNotNull(match, "settings.gradle.kts no longer declares `val $name = listOf(...)`")
        return Regex("\"([^\"]+)\"").findAll(match.groupValues[1]).map { it.groupValues[1] }.toList()
    }

    @Test
    fun `android unit-test dirs match settings`() {
        assertEquals(ANDROID_UNIT_TEST_SOURCE_DIRS, settingsList("androidUnitTestSourceDirs"))
    }

    @Test
    fun `kmp host-test dirs match settings`() {
        assertEquals(KMP_HOST_TEST_SOURCE_DIRS, settingsList("kmpHostTestSourceDirs"))
    }
}
