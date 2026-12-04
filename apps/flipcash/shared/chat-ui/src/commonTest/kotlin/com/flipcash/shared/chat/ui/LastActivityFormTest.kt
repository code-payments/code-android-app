package com.flipcash.shared.chat.ui

import kotlin.test.Test
import kotlin.test.assertEquals

/** The chat list's time forms, as iOS `formattedChatListTime` picks them. */
class LastActivityFormTest {

    @Test
    fun todayIsATime() = assertEquals(LastActivityForm.Time, lastActivityForm(0))

    @Test
    fun yesterdayIsRelative() = assertEquals(LastActivityForm.Yesterday, lastActivityForm(1))

    @Test
    fun theRestOfThePastWeekIsAShortWeekday() {
        (2L..6L).forEach { assertEquals(LastActivityForm.Weekday, lastActivityForm(it), "$it days ago") }
    }

    @Test
    fun aWeekAndOlderIsAMonthAndDayWithNoYear() {
        // 400 days crosses a year: still a month and day, as on iOS.
        listOf(7L, 40L, 400L).forEach { assertEquals(LastActivityForm.MonthDay, lastActivityForm(it), "$it days ago") }
    }
}
