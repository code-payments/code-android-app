package com.getcode.ui.components.bars

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Icon
import androidx.compose.material.LocalContentColor
import androidx.compose.material.Text
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import com.getcode.manager.BottomBarAction.Companion.OK_DESCRIPTOR
import com.getcode.manager.BottomBarCheckbox
import com.getcode.manager.BottomBarManager
import com.getcode.manager.SelectedBottomBarAction
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.theme.ProvideColorScheme
import com.getcode.theme.White
import com.getcode.ui.components.Modal
import com.getcode.ui.components.button.ButtonLabel
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonCore
import com.getcode.ui.components.button.FlipcashButtonSize
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.ui.core.addIf
import com.getcode.ui.core.rememberAnimationScale
import androidx.compose.foundation.clickable
import com.getcode.ui.core.noRippleClickable
import com.getcode.ui.core.pressable
import com.getcode.ui.core.scaled
import com.getcode.ui.theme.CodeCheckbox
import com.getcode.util.resources.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun BottomBarContainer(
    barMessages: BarMessages,
    onShown: (BottomBarManager.BottomBarMessage) -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val bottomBarMessage by barMessages.bottomBar.collectAsStateWithLifecycle()
    // The manager clears the message immediately on close (see onClose) so other
    // screens don't re-show it. Retain the last non-null message so the exit
    // transition still has content to render, otherwise the bar blanks out and
    // the slide-out animation isn't visible.
    var exitingMessage by remember { mutableStateOf(bottomBarMessage) }
    LaunchedEffect(bottomBarMessage) {
        if (bottomBarMessage != null) exitingMessage = bottomBarMessage
    }
    val bottomBarVisibleState = remember(bottomBarMessage?.id) { MutableTransitionState(false) }
    var bottomBarMessageDismissId by remember { mutableLongStateOf(0L) }
    val animationScale by rememberAnimationScale()
    val onClose: suspend (selection: SelectedBottomBarAction, fromTimeout: Boolean) -> Unit =
        { selection, fromTimeout ->
            val dismissingMessage = bottomBarMessage
            bottomBarMessageDismissId = dismissingMessage?.id ?: 0
            // Remove message immediately so other screens don't re-show it
            BottomBarManager.setMessageShown(bottomBarMessageDismissId)
            bottomBarVisibleState.targetState = false

            delay(300.scaled(animationScale).milliseconds)
            if (fromTimeout) {
                dismissingMessage?.onTimeout?.invoke()
            } else {
                dismissingMessage?.onClose?.invoke(selection)
            }
        }

    // handle changes in visible state
    LaunchedEffect(bottomBarVisibleState) {
        if (!bottomBarVisibleState.targetState && !bottomBarVisibleState.currentState) {
            delay(50.scaled(animationScale).milliseconds)
            bottomBarVisibleState.targetState = bottomBarMessage != null

            if (bottomBarMessageDismissId == bottomBarMessage?.id) {
                bottomBarMessageDismissId = 0
            }
        }
    }

    // handle provided timeout duration; triggering onClose with no action
    LaunchedEffect(bottomBarMessage) {
        bottomBarMessage?.timeoutSeconds?.let {
            delay((it * 1000L).milliseconds)
            onClose(SelectedBottomBarAction(-1), true)
        }
    }

    val scrimAlpha by animateFloatAsState(
        if (bottomBarMessage?.showScrim == true) 1f else 0f,
        label = "scrim visibility"
    )

    if (bottomBarVisibleState.targetState && bottomBarMessage != null) {
        bottomBarMessage?.let {
            if (it.showScrim) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = scrimAlpha }
                        .background(CodeTheme.colors.scrim)
                        .noRippleClickable {
                            if (it.isDismissible) {
                                scope.launch { onClose(SelectedBottomBarAction(-1), false) }
                            }
                        }
                )
            } else {
                if (it.isDismissible) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .noRippleClickable {
                                scope.launch { onClose(SelectedBottomBarAction(-1), false) }
                            }
                    )
                }
            }
        }
    }

    AnimatedContent(
        // The bar rides the keyboard. Every screen is drawn edge to edge, so the window is not
        // resized when the IME opens and a bottom-aligned bar would otherwise slide up underneath
        // it — a chat error, raised while the composer still has focus, arrived invisible. The
        // scrim above deliberately keeps covering the whole window, keyboard included.
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .clipToBounds(),
        targetState = bottomBarVisibleState.targetState,
        transitionSpec = {
            slideInVertically(
                initialOffsetY = { it / 2 },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) togetherWith slideOutVertically(
                targetOffsetY = { it },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessLow
                )
            )
        },
        label = "BottomBarAnimation"
    ) { isVisible ->
        if (isVisible) {
            val closeWith: (selection: SelectedBottomBarAction) -> Unit = { selection ->
                scope.launch { onClose(selection, false) }
            }
            BottomBarView(
                bottomBarMessage = exitingMessage,
                onShown = onShown,
                onClose = closeWith,
                onBackPressed = { closeWith(SelectedBottomBarAction(-1)) }
            )
        } else {
            Spacer(Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun BottomBarView(
    bottomBarMessage: BottomBarManager.BottomBarMessage?,
    onShown: (BottomBarManager.BottomBarMessage) -> Unit,
    onClose: (selection: SelectedBottomBarAction) -> Unit,
    onBackPressed: () -> Unit
) {
    bottomBarMessage ?: return

    LaunchedEffect(bottomBarMessage.id) {
        onShown(bottomBarMessage)
    }

    BackHandler(enabled = bottomBarMessage.isDismissible) {
        onBackPressed()
    }

    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.BottomCenter
    ) {
        Modal(
            backgroundColor = bottomBarMessage.type.backgroundColor(),
            contentPadding = PaddingValues(
                top = CodeTheme.dimens.inset,
                start = CodeTheme.dimens.inset,
                end = CodeTheme.dimens.inset,
                bottom = CodeTheme.dimens.inset,
            ),
            horizontalAlignment = Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        ) {
            if (bottomBarMessage.title.isNotEmpty()) {
                CompositionLocalProvider(LocalContentColor provides White) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2)
                    ) {
                        Text(
                            style = CodeTheme.typography.textLarge,
                            text = bottomBarMessage.title
                        )
                        if (bottomBarMessage.subtitle.isNotEmpty()) {
                            Text(
                                style = CodeTheme.typography.textSmall,
                                text = bottomBarMessage.subtitle,
                                color = LocalContentColor.current.copy(alpha = 0.8f)
                            )
                        }
                    }
                }
            }
            bottomBarMessage.checkbox?.let { checkbox ->
                BottomBarCheckboxRow(checkbox = checkbox, messageId = bottomBarMessage.id)
            }
            if (bottomBarMessage.additionalInfo.isNotEmpty()) {
                var isExpanded by remember { mutableStateOf(false) }

                CompositionLocalProvider(LocalContentColor provides White) {
                    Column {
                        Row(
                            modifier = Modifier.clickable { isExpanded = !isExpanded },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val rotation by animateFloatAsState(if (isExpanded) 180f else 0f)
                            val linkPrefix = if (isExpanded) "Hide" else "View"
                            Text(
                                text = "$linkPrefix Additional Information",
                                style = CodeTheme.typography.caption,
                                color = LocalContentColor.current.copy(alpha = 0.8f),
                            )
                            Icon(
                                modifier = Modifier.graphicsLayer { rotationZ = rotation },
                                imageVector = Icons.Rounded.ExpandMore,
                                contentDescription = null,
                                tint = LocalContentColor.current.copy(alpha = 0.8f),
                            )
                        }
                        AnimatedContent(
                            targetState = isExpanded,
                            modifier = Modifier.fillMaxWidth(),
                            transitionSpec = {
                                slideInVertically { -it } togetherWith slideOutVertically { -it }
                            }
                        ) { expanded ->
                            if (expanded) {
                                Text(
                                    modifier = Modifier.fillMaxWidth(),
                                    text = """
                                    ${bottomBarMessage.additionalInfo.onEach { (k, v) -> "$k: $v" }}
                                """.trimIndent(),
                                    style = CodeTheme.typography.textSmall,
                                )
                            } else {
                                Spacer(modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
            // A banner fill stays saturated in both appearances under the White title, so its
            // buttons draw in the dark scheme too: a white capsule and white text links.
            val actionColors = if (bottomBarMessage.type.staysDark) LocalDarkColorScheme.current else CodeTheme.colors
            ProvideColorScheme(actionColors) {
                Column(verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2)) {
                    val okText = AnnotatedString(stringResource(R.string.action_ok))
                    val actions by remember(bottomBarMessage.actions) {
                        derivedStateOf {
                            bottomBarMessage.actions.map {
                                if (it.text.toString() == OK_DESCRIPTOR && !it.isUser) {
                                    it.copy(text = okText) // ensure localized
                                } else {
                                    it
                                }
                            }
                        }
                    }

                    actions.fastForEachIndexed { index, action ->
                        val actionContent = action.content
                        if (actionContent != null) {
                            // v2 card row: title + subtitle + trailing icon on its own surface, spread
                            // full-width. (A content-slot FlipcashButton centres its body, so it can't
                            // lay a left title against a right-edge icon.)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .addIf(action.testTag != null) {
                                        Modifier.testTag(action.testTag!!)
                                    }
                                    .pressable(enabled = action.enabled, shape = CodeTheme.shapes.medium) {
                                        action.onClick()
                                        onClose(SelectedBottomBarAction(index.takeIf { action.isUser } ?: -1))
                                    }
                                    .background(CodeTheme.colors.actionSecondary)
                                    .padding(CodeTheme.dimens.grid.x3),
                                horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                actionContent()
                            }
                            return@fastForEachIndexed
                        }
                        val destructive = when (bottomBarMessage.type) {
                            BottomBarManager.BottomBarMessageType.ERROR,
                            BottomBarManager.BottomBarMessageType.DESTRUCTIVE -> true
                            BottomBarManager.BottomBarMessageType.DEFAULT,
                            BottomBarManager.BottomBarMessageType.WARNING,
                            BottomBarManager.BottomBarMessageType.INFO,
                            BottomBarManager.BottomBarMessageType.SUCCESS -> false
                        }
                        FlipcashButtonCore(
                            modifier = Modifier
                                .fillMaxWidth()
                                .addIf(action.testTag != null) {
                                    Modifier.testTag(action.testTag!!)
                                }
                                .addIf(index == actions.lastIndex) {
                                    Modifier.padding(
                                        bottom = when (action.style) {
                                            BottomBarManager.BottomBarButtonStyle.Filled -> CodeTheme.dimens.grid.x2
                                            BottomBarManager.BottomBarButtonStyle.Filled50 -> CodeTheme.dimens.grid.x2
                                            BottomBarManager.BottomBarButtonStyle.Outlined -> CodeTheme.dimens.grid.x2
                                            BottomBarManager.BottomBarButtonStyle.Text -> 0.dp
                                        }
                                    )
                                },
                            onClick = {
                                action.onClick()
                                onClose(SelectedBottomBarAction(index.takeIf { action.isUser } ?: -1))
                            },
                            style = when (action.style) {
                                BottomBarManager.BottomBarButtonStyle.Filled -> FlipcashButtonStyle.Filled
                                BottomBarManager.BottomBarButtonStyle.Filled50,
                                BottomBarManager.BottomBarButtonStyle.Outlined -> FlipcashButtonStyle.Subtle
                                BottomBarManager.BottomBarButtonStyle.Text -> FlipcashButtonStyle.TextLink
                            },
                            size = FlipcashButtonSize.Regular,
                            enabled = action.enabled,
                            isLoading = false,
                            isSuccess = false,
                            // iOS's destructive dialog action: the filled capsule keeps the error label.
                            contentColor = if (destructive && action.style == BottomBarManager.BottomBarButtonStyle.Filled) {
                                CodeTheme.colors.error
                            } else {
                                Color.Unspecified
                            },
                        ) {
                            ButtonLabel(action.text, action.inlineContentMap)
                        }
                    }
                    if (bottomBarMessage.showCancel) {
                        FlipcashButton(
                            modifier = Modifier.fillMaxWidth(),
                            text = stringResource(R.string.action_cancel),
                            style = FlipcashButtonStyle.TextLink,
                            onClick = { onClose(SelectedBottomBarAction(-1)) },
                        )
                    }
                }
            }
        }
    }
}

/** Whether the type's fill is a saturated banner in both appearances, under the bar's White title. */
private val BottomBarManager.BottomBarMessageType.staysDark: Boolean
    get() = when (this) {
        BottomBarManager.BottomBarMessageType.ERROR,
        BottomBarManager.BottomBarMessageType.DESTRUCTIVE,
        BottomBarManager.BottomBarMessageType.INFO,
        BottomBarManager.BottomBarMessageType.WARNING -> true
        BottomBarManager.BottomBarMessageType.DEFAULT,
        BottomBarManager.BottomBarMessageType.SUCCESS -> false
    }

@Composable
private fun BottomBarManager.BottomBarMessageType.backgroundColor(): Color = when (this) {
    BottomBarManager.BottomBarMessageType.ERROR,
    BottomBarManager.BottomBarMessageType.DESTRUCTIVE -> CodeTheme.colors.bannerError

    BottomBarManager.BottomBarMessageType.INFO -> CodeTheme.colors.brandLight
    // The screen's own background, so an options sheet matches the navigation sheets beside it.
    BottomBarManager.BottomBarMessageType.DEFAULT -> CodeTheme.colors.backgroundMain
    BottomBarManager.BottomBarMessageType.WARNING -> CodeTheme.colors.bannerWarning
    // use themed banner's for success modals too
    BottomBarManager.BottomBarMessageType.SUCCESS -> CodeTheme.colors.bannerSuccess // CodeTheme.colors.bannerSuccess
}

/**
 * The message's tick box and its label, the whole row toggling it. Keyed on [messageId] so each
 * message starts unchecked.
 */
@Composable
private fun BottomBarCheckboxRow(checkbox: BottomBarCheckbox, messageId: Long) {
    var checked by remember(messageId) { mutableStateOf(false) }
    val toggle = { value: Boolean ->
        checked = value
        checkbox.onCheckedChange(value)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = toggle),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The row is the touch target, so the box can drop its own 48dp minimum and sit flush.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
            CodeCheckbox(checked = checked, onCheckedChange = null)
        }
        Text(
            text = checkbox.label,
            style = CodeTheme.typography.textSmall,
            color = White,
        )
    }
}
