package com.getcode.navigation.core

import androidx.navigation3.runtime.NavKey
import com.getcode.navigation.AppHome
import com.getcode.navigation.contentKey
import com.getcode.navigation.flow.FlowStep
import com.getcode.navigation.testNavigator
import com.getcode.utils.TraceManager
import timber.log.Timber
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val SECRET = "fake-seed-for-tests"

private data class SecretRoute(val secret: String) : NavKey, RedactedInLogs {
    override val logName: String get() = "SecretRoute(secret=<redacted>)"
}

private data class SecretStep(val secret: String) : FlowStep, RedactedInLogs {
    override val logName: String get() = "SecretStep(secret=<redacted>)"
}

/**
 * A route that carries a secret keeps it in `toString()`, because that string is the route's
 * content key, and keeps it out of every line the navigator logs.
 */
class RedactedInLogsTest {

    private val lines = mutableListOf<String>()
    private val tree = object : Timber.Tree() {
        override fun log(priority: Int, tag: String?, message: String, t: Throwable?) {
            lines += message
        }
    }

    @BeforeTest
    fun setUp() {
        TraceManager.initialize()
        Timber.plant(tree)
    }

    @AfterTest
    fun tearDown() {
        Timber.uproot(tree)
    }

    @Test
    fun `navigating to a secret-bearing route logs its log name`() {
        val root = testNavigator(AppHome)

        root.navigate(SecretRoute(SECRET), NavOptions(debugRouting = true))

        assertTrue(lines.any { "Navigating to SecretRoute(secret=<redacted>)" in it }, lines.toString())
        assertTrue(lines.none { SECRET in it })
    }

    @Test
    fun `navigating away from a secret-bearing route logs its log name`() {
        val root = testNavigator(AppHome, SecretRoute(SECRET))

        root.navigate(AppHome, NavOptions(debugRouting = true))
        root.navigateBack()
        root.navigateBack()

        assertTrue(lines.any { "from SecretRoute(secret=<redacted>)" in it }, lines.toString())
        assertTrue(lines.any { "Navigating back from SecretRoute(secret=<redacted>)" in it }, lines.toString())
        assertTrue(lines.none { SECRET in it })
    }

    @Test
    fun `a dropped secret-bearing flow step logs its log name`() {
        val root = testNavigator(AppHome)

        root.navigate(SecretStep(SECRET))

        assertTrue(lines.any { "SecretStep(secret=<redacted>)" in it }, lines.toString())
        assertTrue(lines.none { SECRET in it })
    }

    @Test
    fun `the content key still tells two secrets apart`() {
        assertNotEquals(SecretRoute(SECRET).contentKey(), SecretRoute("other").contentKey())
    }

    @Test
    fun `a value with no log name logs as itself`() {
        assertEquals("AppHome", AppHome.forLog())
        assertEquals("null", null.forLog())
    }

    @Test
    fun `a content key logs as its route name only`() {
        assertEquals("SecretRoute", routeNameOf(SecretRoute(SECRET).contentKey().contentKey))
        assertEquals("AppHome", routeNameOf(AppHome.contentKey().contentKey))
    }
}
