package com.flipcash.app.backupkey

import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenshotAffordanceTest {

    @Test
    fun `detecting versions show the screenshot sentence until a save fails`() {
        assertEquals(
            ScreenshotAffordance(descriptionMentionsScreenshot = true, link = false),
            screenshotAffordance(supportsDetection = true, showsScreenshotLink = false),
        )
    }

    @Test
    fun `detecting versions keep the sentence and add the link after a save fails`() {
        assertEquals(
            ScreenshotAffordance(descriptionMentionsScreenshot = true, link = true),
            screenshotAffordance(supportsDetection = true, showsScreenshotLink = true),
        )
    }

    @Test
    fun `versions that cannot detect a screenshot show the link from the start and the plain description`() {
        assertEquals(
            ScreenshotAffordance(descriptionMentionsScreenshot = false, link = true),
            screenshotAffordance(supportsDetection = false, showsScreenshotLink = false),
        )
        assertEquals(
            ScreenshotAffordance(descriptionMentionsScreenshot = false, link = true),
            screenshotAffordance(supportsDetection = false, showsScreenshotLink = true),
        )
    }
}
