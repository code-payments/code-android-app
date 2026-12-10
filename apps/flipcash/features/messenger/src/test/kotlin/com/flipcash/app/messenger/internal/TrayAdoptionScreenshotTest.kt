package com.flipcash.app.messenger.internal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.flipcash.app.funding.bottomBarCardAction
import com.flipcash.app.messenger.internal.screens.MuteChatSheet
import com.flipcash.app.messenger.internal.screens.SilenceUserSheet
import com.flipcash.app.theme.FlipcashTheme
import com.flipcash.features.messenger.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarCheckbox
import com.getcode.manager.BottomBarManager
import com.getcode.manager.BottomBarManager.BottomBarMessageType
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.bars.BottomBarView
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the trays redesign PR 11 moves onto (BottomBarManager's messages, Mute, Silence) on their
 * in-window tray sheet over a screen, to `build/screenshots/`, to set beside iOS's tray PR and the
 * docked bar they replace. Not an assertion test.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h892dp-xhdpi")
class TrayAdoptionScreenshotTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test fun error() = bar("bar_error.png", BottomBarManager.BottomBarMessage(
        title = "Something Went Wrong",
        subtitle = "Your cash wasn't sent. Please try again.",
        actions = listOf(BottomBarAction.Ok),
        showCancel = false,
        type = BottomBarMessageType.ERROR,
    ))

    @Test fun destructiveConfirm() = bar("bar_destructive.png", BottomBarManager.BottomBarMessage(
        title = "Leave Chat?",
        subtitle = "You won't get new messages from this chat.",
        actions = listOf(BottomBarAction("Leave")),
        showCancel = true,
        type = BottomBarMessageType.DESTRUCTIVE,
    ))

    @Test fun info() = bar("bar_info.png", BottomBarManager.BottomBarMessage(
        title = "Did You Send the Link?",
        subtitle = "If you did, your cash is on its way.",
        actions = listOf(
            BottomBarAction("Yes"),
            BottomBarAction("No, Cancel Send", style = BottomBarManager.BottomBarButtonStyle.Text),
        ),
        showCancel = false,
        type = BottomBarMessageType.INFO,
    ))

    @Test fun checkbox() = bar("bar_checkbox.png", BottomBarManager.BottomBarMessage(
        title = "Open External Link?",
        subtitle = "This link will open outside of Flipcash.",
        actions = listOf(BottomBarAction("Open")),
        showCancel = true,
        type = BottomBarMessageType.INFO,
        checkbox = BottomBarCheckbox("Don't ask again") {},
    ))

    @Test fun success() = bar("bar_success.png", BottomBarManager.BottomBarMessage(
        title = "Sent",
        subtitle = "Your cash is on its way.",
        actions = listOf(BottomBarAction.Ok),
        showCancel = false,
        type = BottomBarMessageType.SUCCESS,
    ))

    @Test fun destructiveLight() = bar(
        "bar_destructive_light.png",
        BottomBarManager.BottomBarMessage(
            title = "Leave Chat?",
            subtitle = "You won't get new messages from this chat.",
            actions = listOf(BottomBarAction("Leave")),
            showCancel = true,
            type = BottomBarMessageType.DESTRUCTIVE,
        ),
        dark = false,
    )

    /** The Add Money picker's shape: card actions as option rows, no action bar. */
    @Test fun cards() = bar("bar_cards.png", BottomBarManager.BottomBarMessage(
        title = "Add Money With",
        actions = listOf(
            card("Debit Card", "Instant, with Coinbase"),
            card("Phantom", "From your Phantom wallet"),
            card("Other Wallet", "Send USDC to your deposit address"),
        ),
        showCancel = false,
        type = BottomBarMessageType.DEFAULT,
    ))

    /** The private group's Money tray: two card rows, no title, no X, no Dismiss. */
    @Test fun groupMoney() {
        val context = composeRule.activity
        bar(
            "bar_group_money.png",
            BottomBarManager.BottomBarMessage(
                title = "",
                actions = listOf(
                    bottomBarCardAction(
                        title = context.getString(R.string.action_requestMoney),
                        subtitle = context.getString(R.string.subtitle_requestMoney_group),
                        iconRes = R.drawable.ic_menu_deposit,
                        onClick = {},
                    ),
                    bottomBarCardAction(
                        title = context.getString(R.string.action_sendMoney),
                        subtitle = context.getString(R.string.subtitle_sendMoney_group),
                        iconRes = R.drawable.ic_menu_withdraw,
                        onClick = {},
                    ),
                ),
                showCancel = false,
                showClose = false,
                type = BottomBarMessageType.DEFAULT,
            ),
        )
    }

    @Test fun mute() = render("mute_sheet.png") {
        MuteChatSheet(isMuted = true, isWorking = false, onApply = {}, onDismiss = {})
    }

    @Test fun silence() = render("silence_sheet.png") {
        SilenceUserSheet(firstName = "Ada", isWorking = false, onSilence = {}, onDismiss = {})
    }

    private fun bar(name: String, message: BottomBarManager.BottomBarMessage, dark: Boolean = true) =
        render(name, dark) { BottomBarView(bottomBarMessage = message, onClose = {}) }

    private fun card(title: String, subtitle: String) = BottomBarAction(
        text = AnnotatedString(title),
        inlineContentMap = emptyMap(),
        content = {
            Column(Modifier.weight(1f)) {
                Text(title, style = CodeTheme.typography.textMedium, color = CodeTheme.colors.textMain)
                Text(subtitle, style = CodeTheme.typography.textSmall, color = CodeTheme.colors.textSecondary)
            }
        },
    )

    private fun render(name: String, dark: Boolean = true, tray: @Composable () -> Unit) {
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            FlipcashTheme(darkTheme = dark) {
                Box(Modifier.fillMaxSize().background(CodeTheme.colors.backgroundMain)) {
                    Text(
                        "Screen behind the tray",
                        Modifier.padding(24.dp),
                        color = CodeTheme.colors.textMain,
                    )
                    InWindowTraySheet(state = rememberInWindowSheetState(), onDismissRequest = {}) { tray() }
                }
            }
        }
        repeat(120) { composeRule.mainClock.advanceTimeByFrame() }
        val root: View = composeRule.activity.findViewById(android.R.id.content)
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val file = File(File("build/screenshots").apply { mkdirs() }, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("SCREENSHOT_WRITTEN: ${file.absolutePath} (${bitmap.width}x${bitmap.height})")
    }
}
