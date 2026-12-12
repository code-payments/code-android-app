package com.getcode.ui.theme

import android.view.MotionEvent
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.LocalContentColor
import androidx.compose.material.Text
import androidx.compose.material.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.getcode.theme.CodeTheme
import com.getcode.theme.extraSmall
import com.getcode.ui.components.FlipcashIcon
import com.getcode.ui.components.R
import com.getcode.ui.core.rememberAnimationScale
import com.getcode.util.resources.icons.CentralIcon
import androidx.compose.foundation.clickable
import java.text.DecimalFormatSymbols


@Composable
fun CodeKeyPad(
    modifier: Modifier = Modifier,
    onNumber: (number: Int) -> Unit,
    onDecimal: () -> Unit = {},
    onClear: () -> Unit,
    isDecimal: Boolean = false
) {
    Row(
        modifier = Modifier
            .widthIn(min = 100.dp)
            .then(modifier),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1),
        verticalAlignment = Alignment.Bottom
    ) {
        for (column in 1..3) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x1)
            ) {
                for (row in 1..4) {
                    val number = (row - 1) * 3 + column

                    if (row <= 3) {
                        NumberButton(
                            modifier = Modifier.weight(1f),
                            number = number
                        ) { onNumber(number) }
                    } else {
                        when (column) {
                            1 -> {
                                if (isDecimal) {
                                    KeyBoardButton(
                                        modifier = Modifier.weight(1f),
                                        text = DecimalFormatSymbols.getInstance().decimalSeparator.toString(),
                                        testTag = "keypad_dot",
                                    ) { onDecimal() }
                                } else {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                            2 -> NumberButton(
                                modifier = Modifier.weight(1f),
                                number = 0
                            ) { onNumber(0) }
                            3 -> KeyBoardButton(
                                modifier = Modifier.weight(1f),
                                icon = CentralIcon.chevronLeftMedium,
                                contentDescription = stringResource(R.string.cd_keypadDelete),
                                testTag = "keypad_delete",
                            ) { onClear() }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NumberButton(
    modifier: Modifier = Modifier,
    number: Int,
    onClick: () -> Unit
) {
    KeyBoardButton(modifier = modifier, text = number.toString(), onClick = onClick)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun KeyBoardButton(
    modifier: Modifier = Modifier,
    text: String? = null,
    testTag: String = "keypad_$text",
    icon: CentralIcon? = null,
    contentDescription: String? = null,
    onClick: () -> Unit
) {
    var buttonPressed by remember { mutableStateOf(false) }

    val reduceMotion = rememberAnimationScale().value == 0f
    val transition = updateTransition(buttonPressed, label = "keypadKey")
    val scale by transition.animateFloat(label = "keypadScale") { isSelected ->
        if (!isSelected || reduceMotion) 1f else KEY_PRESSED_SCALE
    }
    val pressedFill = CodeTheme.colors.fillControl
    val bgColor by transition.animateColor(label = "keypadFill") { isSelected ->
        if (!isSelected) pressedFill.copy(alpha = 0f) else pressedFill
    }

    val textMain = CodeTheme.colors.textMain
    // Immediate ink response on keystrokes (Motion R3), matching iOS KeyPadBorderlessStyle.
    val ink = if (buttonPressed) textMain else textMain.copy(alpha = KEY_REST_INK_ALPHA)
    val ripple = remember(textMain) { ripple(bounded = false, color = textMain) }
    CompositionLocalProvider(LocalIndication provides ripple) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .clip(CodeTheme.shapes.extraSmall)
                .background(bgColor)
                .then(
                    if (contentDescription != null) {
                        Modifier.semantics {
                            this.contentDescription = contentDescription
                            this.role = Role.Button
                        }
                    } else {
                        Modifier
                    }
                )
                .pointerInteropFilter {
                    when (it.action) {
                        MotionEvent.ACTION_DOWN -> {
                            buttonPressed = true
                        }

                        MotionEvent.ACTION_UP -> {
                            onClick()
                            buttonPressed = false
                        }

                        MotionEvent.ACTION_CANCEL -> {
                            buttonPressed = false
                        }
                    }
                    buttonPressed
                }
                // Touch DOWN is consumed by pointerInteropFilter above, so this clickable handler
                // only fires for accessibility activation (e.g. TalkBack double-tap).
                .clickable {
                    buttonPressed = false
                    onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            CompositionLocalProvider(LocalContentColor provides ink) {
                if (icon != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(testTag),
                        contentAlignment = Alignment.Center,
                    ) {
                        FlipcashIcon(
                            icon = icon,
                            contentDescription = null,
                            size = DELETE_ICON_SIZE,
                            tint = ink,
                            modifier = Modifier.graphicsLayer(
                                scaleX = scale,
                                scaleY = scale
                            ),
                        )
                    }
                } else if (text != null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = text,
                            style = CodeTheme.typography.keyboard,
                            color = ink,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = CodeTheme.dimens.staticGrid.x1)
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale
                                ).testTag(testTag)
                        )
                    }
                }
            }
        }
    }
}

private const val KEY_PRESSED_SCALE = 1.35f
private const val KEY_REST_INK_ALPHA = 0.8f

/** Mirrors iOS `KeyPadView`'s `.iconSize(36)` delete glyph override above the standard 16–28dp icon scale. */
private val DELETE_ICON_SIZE = 36.dp