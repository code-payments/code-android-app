package com.flipcash.app.myaccount.internal.settings

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Blocked People row read `State.blockedCount`, but no event ever set it. */
class BlockedCountStateTest {

    private val reduce = SettingsPagesViewModel.updateStateForEvent

    private fun apply(state: SettingsPagesViewModel.State, count: Int?) =
        reduce(SettingsPagesViewModel.Event.OnBlockedCountUpdated(count))(state)

    @Test
    fun `a counted total reaches the row state`() {
        assertEquals(3, apply(SettingsPagesViewModel.State(), 3).blockedCount)
    }

    @Test
    fun `a verified empty list shows zero`() {
        assertEquals(0, apply(SettingsPagesViewModel.State(), 0).blockedCount)
    }

    @Test
    fun `a blank count clears an earlier total`() {
        assertNull(apply(SettingsPagesViewModel.State(blockedCount = 3), null).blockedCount)
    }

    @Test
    fun `resuming privacy leaves the state alone`() {
        val state = SettingsPagesViewModel.State(blockedCount = 3)
        assertEquals(state, reduce(SettingsPagesViewModel.Event.OnPrivacyResumed)(state))
    }
}
