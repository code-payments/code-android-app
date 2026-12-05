package com.flipcash.app.messenger.internal.screens.components

import androidx.compose.ui.text.font.FontWeight
import org.junit.Test
import kotlin.test.assertEquals

/** The date separator sets its day apart from its time, as iOS chat v2 does. */
class DateSeparatorTextTest {

    @Test
    fun `the day is Medium and keeps its space, the time takes the row's weight`() {
        val text = dateSeparatorText(day = "Nov 14", time = "5:13 PM")

        assertEquals("Nov 14 5:13 PM", text.text)
        val styles = text.spanStyles
        assertEquals(1, styles.size)
        assertEquals(FontWeight.Medium, styles.single().item.fontWeight)
        assertEquals(0, styles.single().start)
        assertEquals("Nov 14 ".length, styles.single().end)
    }
}
