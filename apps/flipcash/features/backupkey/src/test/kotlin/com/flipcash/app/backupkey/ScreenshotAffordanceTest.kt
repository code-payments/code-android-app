package com.flipcash.app.backupkey

import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenshotAffordanceTest {

    @Test
    fun `detecting versions show the footnote until a save fails`() {
        assertEquals(
            ScreenshotAffordance.Footnote,
            screenshotAffordance(supportsDetection = true, showsScreenshotLink = false),
        )
    }

    @Test
    fun `detecting versions swap the footnote for the link after a save fails`() {
        assertEquals(
            ScreenshotAffordance.Link,
            screenshotAffordance(supportsDetection = true, showsScreenshotLink = true),
        )
    }

    @Test
    fun `versions that cannot detect a screenshot show the link from the start`() {
        assertEquals(
            ScreenshotAffordance.Link,
            screenshotAffordance(supportsDetection = false, showsScreenshotLink = false),
        )
        assertEquals(
            ScreenshotAffordance.Link,
            screenshotAffordance(supportsDetection = false, showsScreenshotLink = true),
        )
    }
}
