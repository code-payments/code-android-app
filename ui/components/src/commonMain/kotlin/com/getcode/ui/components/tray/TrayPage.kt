package com.getcode.ui.components.tray

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import com.getcode.theme.CodeTheme

/**
 * One step's body in a tray: a [title], an optional [message], and optional [content] under them.
 * The title is M3 `headlineSmall` at SemiBold (iOS's 24 Semibold) and the message `bodyMedium` in
 * `textMain` at 60%. A step whose title sits in the tray's header (`TrayStack`'s `headerTitle`)
 * passes no [title]. [showsKeyboard] marks a step that raises the keyboard as it enters.
 */
@Composable
fun TrayPage(
    title: String?,
    modifier: Modifier = Modifier,
    message: String? = null,
    showsKeyboard: Boolean = false,
    content: (@Composable () -> Unit)? = null,
) {
    // The card holds its top edge while it shrinks to this page, so the keyboard this page raises
    // lifts it in one move instead of the card dropping first.
    val resize = LocalTrayResize.current
    if (showsKeyboard) DisposableEffect(resize) {
        resize?.expectKeyboard()
        onDispose { }
    }
    Column(modifier.fillMaxWidth()) {
        if (title != null) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                color = CodeTheme.colors.textMain,
                modifier = Modifier.semantics { heading() }.trayPageTitle(title),
            )
        }
        if (message != null) {
            if (title != null) Spacer(Modifier.height(TrayMetrics.TitleToBody))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = CodeTheme.colors.textMain.copy(alpha = TrayMetrics.BodyAlpha),
            )
        }
        if (content != null) {
            if (title != null || message != null) Spacer(Modifier.height(TrayMetrics.BodyToContent))
            content()
        }
    }
}
