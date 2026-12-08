package com.flipcash.app.backupkey

import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenshotAffordanceTest {

    @Test
    fun `detecting versions show only the footnote until a save fails`() {
        assertEquals(
            ScreenshotAffordance(footnote = true, link = false),
            screenshotAffordance(supportsDetection = true, showsScreenshotLink = false),
        )
    }

    @Test
    fun `detecting versions keep the footnote and add the link after a save fails`() {
        assertEquals(
            ScreenshotAffordance(footnote = true, link = true),
            screenshotAffordance(supportsDetection = true, showsScreenshotLink = true),
        )
    }

    @Test
    fun `versions that cannot detect a screenshot show the link from the start and no footnote`() {
        assertEquals(
            ScreenshotAffordance(footnote = false, link = true),
            screenshotAffordance(supportsDetection = false, showsScreenshotLink = false),
        )
        assertEquals(
            ScreenshotAffordance(footnote = false, link = true),
            screenshotAffordance(supportsDetection = false, showsScreenshotLink = true),
        )
    }
}
