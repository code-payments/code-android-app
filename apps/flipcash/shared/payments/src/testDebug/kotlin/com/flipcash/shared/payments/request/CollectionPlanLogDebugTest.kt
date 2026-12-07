package com.flipcash.shared.payments.request

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Runs with the debug build type's sources only, as CI's unit tests do: there the funder logs the
 * detail without being told to. The release build type has no unit tests in this module.
 */
class CollectionPlanLogDebugTest {
    @Test
    fun `a debug build logs every balance by default`() {
        val fixture = PlanLogFixture()

        fixture.planPayable()

        assertTrue(fixture.funder.detailedTrace)
        val line = fixture.logged.single()
        assertTrue("sources USDF=10870000 C1=5000 C2=20000 C3=1200000 C4=6000000;" in line, line)
    }
}
