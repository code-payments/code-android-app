package com.getcode.manager

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import kotlinx.coroutines.flow.*
import java.util.*


data class BottomBarAction(
    val text: AnnotatedString,
    val inlineContentMap: Map<String, InlineTextContent>,
    val style: BottomBarManager.BottomBarButtonStyle = BottomBarManager.BottomBarButtonStyle.Filled,
    val isUser: Boolean = true,
    val enabled: Boolean = true,
    // Optional UI-test anchor; surfaced as a resource-id when testTagsAsResourceId is on.
    val testTag: String? = null,
    // Optional custom body. When set, the renderer draws this inside a content-slot button (its own
    // background/ripple/click) instead of the default centered text button — e.g. the v2 add-money
    // method cards (title + subtitle + trailing icon).
    val content: (@Composable RowScope.() -> Unit)? = null,
    // Draws the button in the dark scheme whatever the app's is: a white primary in light too.
    val onDark: Boolean = false,
    val onClick: () -> Unit = { }
) {
    constructor(
        text: String,
        style: BottomBarManager.BottomBarButtonStyle = BottomBarManager.BottomBarButtonStyle.Filled,
        isUser: Boolean = true,
        enabled: Boolean = true,
        testTag: String? = null,
        onDark: Boolean = false,
        onClick: () -> Unit = { }
    ) : this(
        text = AnnotatedString(text),
        inlineContentMap = emptyMap(),
        style = style,
        isUser = isUser,
        enabled = enabled,
        testTag = testTag,
        onDark = onDark,
        onClick = onClick
    )

    companion object {
        const val OK_DESCRIPTOR = ":::OK:::"
        val Ok = BottomBarAction(
            text = OK_DESCRIPTOR,
            isUser = false,
            enabled = true,
            style = BottomBarManager.BottomBarButtonStyle.Filled
        )
    }
}


/**
 * A tick box drawn between a [BottomBarManager.BottomBarMessage]'s subtitle and its actions. It
 * starts unchecked each time the message shows; [onCheckedChange] hears every change, so an action's
 * `onClick` can act on the state the box was in when it was tapped.
 */
data class BottomBarCheckbox(
    val label: String,
    val onCheckedChange: (checked: Boolean) -> Unit,
)

/**
 * Represents an action related to a selected bottom bar item.
 *
 * @property index The index of the selected bottom bar item.
 * If index is -1, that means no action was selected or cancel was.
 */
data class SelectedBottomBarAction(
    val index: Int,
)

/**
 * Class responsible for managing BottomBar messages to show on the screen
 */
object BottomBarManager {
    data class BottomBarMessage(
        val title: String = "",
        val subtitle: String = "",
        val additionalInfo: Map<String, Any?> = emptyMap(),
        val actions: List<BottomBarAction> = emptyList(),
        val showCancel: Boolean,
        val onClose: (selection: SelectedBottomBarAction) -> Unit = { },
        val onTimeout: () -> Unit = { },
        val type: BottomBarMessageType = BottomBarMessageType.DESTRUCTIVE,
        val isError: Boolean = type == BottomBarMessageType.ERROR,
        val isDismissible: Boolean = true,
        val showClose: Boolean = true,
        val showScrim: Boolean = true,
        val timeoutSeconds: Int? = null,
        val id: Long = UUID.randomUUID().mostSignificantBits,
        val callSite: String? = null,
        val checkbox: BottomBarCheckbox? = null,
        /**
         * The root overlay that answers this message, or null for the ordinary hosts. A message with
         * an owner shows only in that overlay's host (see `BarManager.scoped`), so one raised for it
         * is never drawn under it, and while the overlay holds the bars the ordinary ones wait.
         */
        val owner: String? = null,
    ) {
        constructor(
            title: String = "",
            subtitle: String = "",
            positiveText: String,
            positiveStyle: BottomBarButtonStyle = BottomBarButtonStyle.Filled,
            negativeText: String = "",
            negativeStyle: BottomBarButtonStyle = BottomBarButtonStyle.Filled50,
            tertiaryText: String? = null,
            onPositive: () -> Unit,
            onNegative: () -> Unit = {},
            onClose: (selection: SelectedBottomBarAction) -> Unit = { },
            onTimeout: () -> Unit = { },
            type: BottomBarMessageType = BottomBarMessageType.DESTRUCTIVE,
            isDismissible: Boolean = true,
            showScrim: Boolean = true,
            timeoutSeconds: Int? = null,
            id: Long = UUID.randomUUID().mostSignificantBits
        ) : this(
            title = title,
            subtitle = subtitle,
            actions = buildList {
                if (positiveText.isNotBlank()) {
                    add(
                        BottomBarAction(
                            positiveText, positiveStyle,
                            isUser = true,
                            enabled = true,
                            onClick = onPositive
                        )
                    )
                }

                if (negativeText.isNotBlank()) {
                    add(
                        BottomBarAction(
                            negativeText, negativeStyle,
                            isUser = true,
                            enabled = true,
                            onClick = onNegative
                        )
                    )
                }
            },
            showCancel = tertiaryText != null,
            onClose = onClose,
            onTimeout = onTimeout,
            type = type,
            isDismissible = isDismissible,
            showScrim = showScrim,
            timeoutSeconds = timeoutSeconds,
            id = id,
        )
    }

    private val _messages: MutableStateFlow<List<BottomBarMessage>> = MutableStateFlow(emptyList())
    val messages: StateFlow<List<BottomBarMessage>> get() = _messages.asStateFlow()

    /** Shows a message built in full, for one the `show*` helpers can't express (e.g. a [BottomBarCheckbox]). */
    fun showMessage(bottomBarMessage: BottomBarMessage) {
        _messages.update { currentMessages ->
            currentMessages + bottomBarMessage
        }
    }

    private fun showMessage(
        title: String,
        subtitle: String,
        actions: List<BottomBarAction>,
        showCancel: Boolean = false,
        isDismissible: Boolean = true,
        showClose: Boolean = true,
        showScrim: Boolean = true,
        type: BottomBarMessageType = BottomBarMessageType.DESTRUCTIVE,
        onTimeout: () -> Unit = { },
        timeoutSeconds: Int? = null,
        onClose: (SelectedBottomBarAction) -> Unit = { }
    ) {
        showMessage(
            BottomBarMessage(
                title = title,
                subtitle = subtitle,
                showCancel = showCancel,
                type = type,
                actions = actions,
                isDismissible = isDismissible,
                showClose = showClose,
                showScrim = showScrim,
                onClose = onClose,
                onTimeout = onTimeout,
                timeoutSeconds = timeoutSeconds,
            )
        )
    }

    fun showMessage(
        title: String,
        message: String = "",
        actions: List<BottomBarAction> = listOf(BottomBarAction.Ok),
        showCancel: Boolean = false,
        showScrim: Boolean = true,
        isDismissible: Boolean = true,
        showClose: Boolean = true,
        onTimeout: () -> Unit = { },
        timeoutSeconds: Int? = null,
        onDismiss: (SelectedBottomBarAction) -> Unit = { }
    ) {
        showMessage(
            type = BottomBarMessageType.DEFAULT,
            title = title,
            subtitle = message,
            actions = actions,
            showCancel = showCancel,
            isDismissible = isDismissible,
            showClose = showClose,
            showScrim = showScrim,
            onClose = onDismiss,
            onTimeout = onTimeout,
            timeoutSeconds = timeoutSeconds,
        )
    }

    fun showInfo(
        title: String,
        message: String,
        actions: List<BottomBarAction> = listOf(BottomBarAction.Ok),
        showCancel: Boolean = false,
        showScrim: Boolean = true,
        isDismissible: Boolean = true,
        onTimeout: () -> Unit = { },
        timeoutSeconds: Int? = null,
        onDismiss: (SelectedBottomBarAction) -> Unit = { }
    ) {
        showMessage(
            title = title,
            subtitle = message,
            type = BottomBarMessageType.INFO,
            actions = actions,
            showCancel = showCancel,
            isDismissible = isDismissible,
            showScrim = showScrim,
            onClose = onDismiss,
            onTimeout = onTimeout,
            timeoutSeconds = timeoutSeconds,
        )
    }

    fun showSuccess(
        title: String,
        message: String,
        actions: List<BottomBarAction> = listOf(BottomBarAction.Ok),
        showCancel: Boolean = false,
        isDismissible: Boolean = true,
        showScrim: Boolean = true,
        onTimeout: () -> Unit = { },
        timeoutSeconds: Int? = null,
        onDismiss: (SelectedBottomBarAction) -> Unit = { }
    ) {
        showMessage(
            BottomBarMessage(
                title = title,
                subtitle = message,
                showCancel = showCancel,
                type = BottomBarMessageType.SUCCESS,
                actions = actions,
                isDismissible = isDismissible,
                showScrim = showScrim,
                onClose = onDismiss,
                onTimeout = onTimeout,
                timeoutSeconds = timeoutSeconds,
            )
        )
    }

    fun showAlert(
        title: String,
        message: String,
        additionalInfo: Map<String, Any?> = emptyMap(),
        actions: List<BottomBarAction> = listOf(BottomBarAction.Ok),
        showCancel: Boolean = false,
        isDismissible: Boolean = true,
        showScrim: Boolean = true,
        onTimeout: () -> Unit = { },
        timeoutSeconds: Int? = null,
        onDismiss: (fromAction: Boolean) -> Unit = { },
    ) {
        showMessage(
            BottomBarMessage(
                title = title,
                subtitle = message,
                additionalInfo = additionalInfo,
                showCancel = showCancel,
                actions = actions,
                type = BottomBarMessageType.DESTRUCTIVE,
                isDismissible = isDismissible,
                showScrim = showScrim,
                onClose = { onDismiss(it.index != -1) },
                onTimeout = onTimeout,
                timeoutSeconds = timeoutSeconds,
            )
        )
    }

    /**
     * This replaces the error messaging from [TopBarManager] into a simpler, easy-to-reach
     * bottom anchored error message.
     *
     * Errors are type of [BottomBarMessage] that are by design ALWAYS:
     * - Dismissible
     * - Scrimmed
     * - Timeout-able
     * - Include "OK" button
     *
     * Additional [BottomBarAction]'s can be included via [actions] and dismiss callbacks
     * are available via [onDismiss].
     */
    inline fun showError(
        title: String,
        message: String,
        additionalInfo: Map<String, Any?> = emptyMap(),
        actions: List<BottomBarAction> = listOf(BottomBarAction.Ok),
        showCancel: Boolean = false,
        owner: String? = null,
        noinline onDismiss: (fromAction: Boolean) -> Unit = { },
    ) {
        val callSite = Throwable().stackTrace
            .firstOrNull { it.fileName != null }
            ?.let { "${it.fileName}:${it.lineNumber}" }

        showMessage(
            BottomBarMessage(
                title = title,
                subtitle = message,
                additionalInfo = additionalInfo,
                showCancel = showCancel,
                actions = actions,
                type = BottomBarMessageType.ERROR,
                isDismissible = true,
                showScrim = true,
                onClose = { onDismiss(it.index != -1) },
                callSite = callSite,
                owner = owner,
            )
        )
    }

    fun setMessageShown(messageId: Long) {
        _messages.update { currentMessages ->
            currentMessages.filterNot { it.id == messageId }
        }
    }

    fun clear() = _messages.update { listOf() }

    fun clearByType(type: BottomBarMessageType) =
        _messages.update { it.filterNot { m -> m.type == type } }

    enum class BottomBarMessageType {
        DESTRUCTIVE,
        ERROR,
        WARNING,
        INFO,
        DEFAULT,
        SUCCESS,
    }

    enum class BottomBarButtonStyle {
        Filled, Filled50, Text, Outlined
    }
}