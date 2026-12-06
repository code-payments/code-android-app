package com.flipcash.app.accesskey

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
class AccessKeyImageTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun show(height: Int) {
        val bitmap = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        composeTestRule.setContent {
            Column(Modifier.fillMaxWidth().height(height.dp)) {
                AccessKeyImage(
                    modifier = Modifier.weight(1f).testTag("key_image"),
                    bitmap = bitmap,
                    contentDescription = "key",
                )
            }
        }
    }

    @Test
    fun `the image is 0_607 as wide as it is tall`() {
        show(height = 400)
        val bounds = composeTestRule.onNodeWithTag("key_image").getBoundsInRoot()
        assertEquals(400f, bounds.height.value, 0.5f)
        assertEquals(400f * 0.607f, bounds.width.value, 0.5f)
    }

    @Test
    fun `the image keeps its ratio in a shorter slot`() {
        show(height = 200)
        val bounds = composeTestRule.onNodeWithTag("key_image").getBoundsInRoot()
        assertEquals(200f, bounds.height.value, 0.5f)
        assertEquals(200f * 0.607f, bounds.width.value, 0.5f)
    }
}
