package com.flipcash.app.core.route

import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.onboarding.OnboardingStep
import com.getcode.navigation.contentKey
import com.getcode.navigation.core.forLog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A login link puts the account seed into the onboarding routes. Their log names leave it out;
 * their `toString()` keeps it, because it is the navigation content key.
 */
class OnboardingRouteLogNameTest {

    private val seed = "fake-seed-for-tests"

    @Test
    fun `the onboarding flow logs that it has a seed, not the seed`() {
        val route = AppRoute.OnboardingFlow(seed = seed, fromDeeplink = true)

        assertFalse(seed in route.forLog())
        assertTrue("seed=<redacted>" in route.forLog(), route.forLog())
        assertTrue("fromDeeplink=true" in route.forLog(), route.forLog())
    }

    @Test
    fun `the flow's first step and the login route log no seed`() {
        val start = AppRoute.OnboardingFlow(seed = seed, fromDeeplink = true).initialStack.single()

        assertEquals(OnboardingStep.Start(seed, fromDeeplink = true), start)
        assertEquals("Start(seed=<redacted>, fromDeeplink=true)", start.forLog())
        assertEquals(
            "Login(seed=<redacted>, fromDeeplink=false)",
            AppRoute.Onboarding.Login(seed = seed).forLog(),
        )
    }

    @Test
    fun `a route with no seed says so`() {
        assertTrue("seed=null" in AppRoute.OnboardingFlow().forLog())
        assertEquals("Start(seed=null, fromDeeplink=false)", OnboardingStep.Start().forLog())
    }

    @Test
    fun `content keys still tell two seeds apart`() {
        assertNotEquals(
            AppRoute.OnboardingFlow(seed = seed).contentKey(),
            AppRoute.OnboardingFlow(seed = "other").contentKey(),
        )
        assertNotEquals(OnboardingStep.Start(seed).contentKey(), OnboardingStep.Start("other").contentKey())
    }
}
