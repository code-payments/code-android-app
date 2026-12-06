package com.getcode.ui.components.bars

import androidx.compose.ui.text.AnnotatedString
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager.BottomBarButtonStyle
import com.getcode.manager.BottomBarManager.BottomBarMessage
import com.getcode.manager.BottomBarManager.BottomBarMessageType
import com.getcode.ui.components.tray.TrayAction.Role
import com.getcode.ui.components.tray.TrayIcon
import com.getcode.ui.components.tray.TrayStyle
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * How a [BottomBarMessage] maps onto a tray (redesign PR 11): its type to the tray's tone and mark,
 * and its actions and Cancel to at most two roles.
 */
class BottomBarTrayMappingTest {

    @Test
    fun `errors and destructive alerts are red, success is success, the rest standard`() {
        val styles = BottomBarMessageType.entries.associateWith { it.trayStyle }
        assertEquals(
            mapOf(
                BottomBarMessageType.DESTRUCTIVE to TrayStyle.Error,
                BottomBarMessageType.ERROR to TrayStyle.Error,
                BottomBarMessageType.WARNING to TrayStyle.Standard,
                BottomBarMessageType.INFO to TrayStyle.Standard,
                BottomBarMessageType.DEFAULT to TrayStyle.Standard,
                BottomBarMessageType.SUCCESS to TrayStyle.Success,
            ),
            styles,
        )
    }

    @Test
    fun `only red and success trays carry a mark`() {
        assertEquals(TrayIcon.Destructive, BottomBarMessageType.ERROR.trayIcon)
        assertEquals(TrayIcon.Destructive, BottomBarMessageType.DESTRUCTIVE.trayIcon)
        assertEquals(TrayIcon.Success, BottomBarMessageType.SUCCESS.trayIcon)
        assertEquals(null, BottomBarMessageType.INFO.trayIcon)
        assertEquals(null, BottomBarMessageType.WARNING.trayIcon)
        assertEquals(null, BottomBarMessageType.DEFAULT.trayIcon)
    }

    @Test
    fun `an error's lone OK is the primary, not a warning`() {
        val buttons = message(BottomBarMessageType.ERROR, listOf(BottomBarAction.Ok)).trayButtons()

        assertEquals(listOf(Role.Primary), buttons.map { it.role })
    }

    @Test
    fun `an error's recovery action beside Cancel is the primary, not the destructive capsule`() {
        val buttons = message(BottomBarMessageType.ERROR, listOf(action("Resend Verification Email")), showCancel = true)
            .trayButtons()

        assertEquals(listOf(Role.Primary, Role.Secondary), buttons.map { it.role })
    }

    @Test
    fun `a destructive confirm with Cancel is the destructive capsule beside a secondary Cancel`() {
        val buttons = message(BottomBarMessageType.DESTRUCTIVE, listOf(action("Leave")), showCancel = true)
            .trayButtons()

        assertEquals(listOf(Role.Destructive, Role.Secondary), buttons.map { it.role })
        assertEquals(BottomBarButtonSource.Cancel, buttons[1].source)
    }

    @Test
    fun `a filled action in a standard tray is the primary, a text action the secondary`() {
        val buttons = message(
            BottomBarMessageType.INFO,
            listOf(action("Yes"), action("No, Cancel Send", BottomBarButtonStyle.Text)),
        ).trayButtons()

        assertEquals(listOf(Role.Primary, Role.Secondary), buttons.map { it.role })
    }

    @Test
    fun `every non-filled style is the secondary`() {
        for (style in listOf(BottomBarButtonStyle.Filled50, BottomBarButtonStyle.Outlined, BottomBarButtonStyle.Text)) {
            val buttons = message(BottomBarMessageType.DEFAULT, listOf(action("Go"), action("Other", style)))
                .trayButtons()
            assertEquals(Role.Secondary, buttons[1].role, "$style")
        }
    }

    @Test
    fun `a lone action of any style is the primary`() {
        val buttons = message(BottomBarMessageType.DESTRUCTIVE, listOf(action("Open Settings", BottomBarButtonStyle.Filled50)))
            .trayButtons()

        assertEquals(listOf(Role.Primary), buttons.map { it.role })
    }

    @Test
    fun `two text actions make the first listed the primary`() {
        val buttons = message(
            BottomBarMessageType.DESTRUCTIVE,
            listOf(action("OK, Allow", BottomBarButtonStyle.Text), action("I'm Sure", BottomBarButtonStyle.Text)),
        ).trayButtons()

        assertEquals(listOf(Role.Primary, Role.Secondary), buttons.map { it.role })
        assertEquals("OK, Allow", (buttons[0].source as BottomBarButtonSource.Action).action.text.text)
    }

    @Test
    fun `two filled actions make the second the secondary`() {
        val buttons = message(BottomBarMessageType.DESTRUCTIVE, listOf(action("Don't Collect"), action("Collect")))
            .trayButtons()

        assertEquals(listOf(Role.Destructive, Role.Secondary), buttons.map { it.role })
    }

    @Test
    fun `past two buttons Cancel goes first`() {
        val buttons = message(
            BottomBarMessageType.DEFAULT,
            listOf(action("One"), action("Two", BottomBarButtonStyle.Text)),
            showCancel = true,
        ).trayButtons()

        assertEquals(2, buttons.size)
        assertEquals(listOf(0, 1), buttons.map { (it.source as BottomBarButtonSource.Action).index })
    }

    @Test
    fun `past two buttons an undismissable tray keeps its Cancel and drops the later action`() {
        val msg = message(
            BottomBarMessageType.DEFAULT,
            listOf(action("One"), action("Two", BottomBarButtonStyle.Text)),
            showCancel = true,
            isDismissible = false,
        )

        val sources = msg.trayButtons().map { it.source }
        assertEquals(2, sources.size)
        assertEquals(0, (sources[0] as BottomBarButtonSource.Action).index)
        assertEquals(BottomBarButtonSource.Cancel, sources[1])
        assertEquals(listOf(1), msg.droppedButtons().map { (it as BottomBarButtonSource.Action).index })
    }

    @Test
    fun `the buttons a tray leaves out are named, and none when everything fits`() {
        val crowded = message(
            BottomBarMessageType.DEFAULT,
            listOf(action("One"), action("Two"), action("Three")),
            showCancel = true,
        )
        val fits = message(BottomBarMessageType.DEFAULT, listOf(action("One")), showCancel = true)

        assertEquals(
            listOf(BottomBarButtonSource.Action(2, crowded.actions[2]), BottomBarButtonSource.Cancel),
            crowded.droppedButtons(),
        )
        assertEquals(emptyList(), fits.droppedButtons())
    }

    @Test
    fun `card actions are option rows, not buttons, and keep their index`() {
        val card = BottomBarAction(
            text = AnnotatedString("Debit Card"),
            inlineContentMap = emptyMap(),
            content = {},
        )
        val msg = message(
            BottomBarMessageType.DEFAULT,
            listOf(card, card.copy(text = AnnotatedString("Phantom")), action("Cancel", BottomBarButtonStyle.Text)),
        )

        assertEquals(listOf(0, 1), msg.optionRows.map { it.index })
        // Beside option rows, a lone button keeps its own role rather than taking the primary's.
        assertEquals(listOf(Role.Secondary), msg.trayButtons().map { it.role })
        assertEquals(2, (msg.trayButtons().single().source as BottomBarButtonSource.Action).index)
    }

    @Test
    fun `a picker of cards alone has no buttons`() {
        val card = BottomBarAction(text = AnnotatedString("Convert"), inlineContentMap = emptyMap(), content = {})

        assertEquals(emptyList(), message(BottomBarMessageType.DEFAULT, listOf(card, card)).trayButtons())
    }

    private fun action(text: String, style: BottomBarButtonStyle = BottomBarButtonStyle.Filled) =
        BottomBarAction(text = text, style = style)

    private fun message(
        type: BottomBarMessageType,
        actions: List<BottomBarAction>,
        showCancel: Boolean = false,
        isDismissible: Boolean = true,
    ) = BottomBarMessage(
        title = "Title",
        actions = actions,
        showCancel = showCancel,
        type = type,
        isDismissible = isDismissible,
    )
}
