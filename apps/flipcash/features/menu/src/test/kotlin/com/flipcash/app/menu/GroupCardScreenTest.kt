package com.flipcash.app.menu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.flipcash.app.core.AppRoute
import com.flipcash.app.core.share.groupcard.QrMatrix
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.services.models.chat.ChatId
import com.getcode.theme.LocalSystemBarIcons
import com.getcode.theme.SystemBarIconsState
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [32], qualifiers = "w400dp-h800dp-xhdpi")
class GroupCardScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val chatId = ChatId(ByteArray(16) { it.toByte() })
    private val matrix = QrMatrix.encodeGroupCard("https://app.flipcash.com/chat/52fba6a9-3940-899e-af16-eddf7c6364b2")

    private fun renderCard(darkTheme: Boolean): Pair<SystemBarIconsState, Bitmap> {
        val barIcons = SystemBarIconsState(appIsDark = darkTheme)
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            CompositionLocalProvider(LocalSystemBarIcons provides barIcons) {
                FlipcashTheme(darkTheme = darkTheme) {
                    GroupCardContent(
                        route = AppRoute.Menu.GroupCard(
                            chatId = chatId,
                            title = "Testing",
                            picture = null,
                            memberCount = 4,
                        ),
                        matrix = matrix,
                        inviteLink = null,
                        onDownload = {},
                    )
                }
            }
        }
        // Advance past the 250ms reveal fade and spring settle.
        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        return barIcons to bitmap
    }

    @Test
    fun `light mode uses light backdrop, light card, white QR tile and dark system bar icons`() {
        val (barIcons, bitmap) = renderCard(darkTheme = false)

        composeRule.onNodeWithText("Testing").assertIsDisplayed()
        composeRule.onNodeWithTag("group-card-qr").assertIsDisplayed()

        // Regression: GroupCardScreen must not pin StayDarkSystemBars in light mode.
        assertFalse(barIcons.lightStatusBarIcons)
        assertFalse(barIcons.lightNavigationBarIcons)

        // Screen backdrop at top-left is light (#FFFFFF).
        val bgPixel = bitmap.getPixel(16, 16)
        assertEquals(0xFFFFFF, bgPixel and 0xFFFFFF)

        // Quiet zone corner inside the QR tile is white (#FFFFFF) on the light card.
        val qrBounds = composeRule.onNodeWithTag("group-card-qr").fetchSemanticsNode().boundsInRoot
        val tilePixel = bitmap.getPixel(
            (qrBounds.left + qrBounds.width * 0.05f).toInt(),
            (qrBounds.top + qrBounds.height * 0.5f).toInt(),
        )
        assertTrue(AndroidColor.red(tilePixel) > 240 && AndroidColor.green(tilePixel) > 240 && AndroidColor.blue(tilePixel) > 240)
    }

    @Test
    fun `dark mode keeps dark backdrop, dark card, dark QR tile and light system bar icons`() {
        val (barIcons, bitmap) = renderCard(darkTheme = true)

        composeRule.onNodeWithText("Testing").assertIsDisplayed()
        composeRule.onNodeWithTag("group-card-qr").assertIsDisplayed()

        assertTrue(barIcons.lightStatusBarIcons)
        assertTrue(barIcons.lightNavigationBarIcons)

        // Screen backdrop at top-left is dark (#121212).
        val bgPixel = bitmap.getPixel(16, 16)
        assertTrue(AndroidColor.red(bgPixel) < 30 && AndroidColor.green(bgPixel) < 30 && AndroidColor.blue(bgPixel) < 30)

        // Quiet zone corner inside the QR tile stays dark (#2E2E30).
        val qrBounds = composeRule.onNodeWithTag("group-card-qr").fetchSemanticsNode().boundsInRoot
        val tilePixel = bitmap.getPixel(
            (qrBounds.left + qrBounds.width * 0.05f).toInt(),
            (qrBounds.top + qrBounds.height * 0.5f).toInt(),
        )
        assertTrue(AndroidColor.red(tilePixel) in 35..60 && AndroidColor.green(tilePixel) in 35..60 && AndroidColor.blue(tilePixel) in 35..65)
    }
}
