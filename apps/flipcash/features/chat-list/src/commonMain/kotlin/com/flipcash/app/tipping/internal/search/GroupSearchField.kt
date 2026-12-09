package com.flipcash.app.tipping.internal.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import com.flipcash.core.resources.Res
import com.flipcash.core.resources.action_clearEmojiSearch
import com.flipcash.core.resources.hint_search
import com.getcode.theme.CodeTheme
import com.getcode.util.resources.Res as UiRes
import com.getcode.util.resources.action_cancel
import org.jetbrains.compose.resources.stringResource

/** The field's own height, and the rows above and below it, so the list can leave room for it. */
internal val SearchFieldHeight @Composable get() = CodeTheme.dimens.grid.x10
/** The block's height before it is measured: the pill and the padding above and below it. */
internal val SearchFieldBlockHeight @Composable get() = SearchFieldHeight + CodeTheme.dimens.grid.x4

internal const val SEARCH_FIELD_TAG = "group_search_field"
internal const val SEARCH_CLEAR_TAG = "group_search_clear"
internal const val SEARCH_CANCEL_TAG = "group_search_cancel"

/**
 * The Groups list's search field: a pill with a leading magnifier, a clear button once text is
 * typed, and Cancel, which slides in beside it while [isSearching].
 *
 * Every time the field takes focus it calls [onFocused], which is where the stored messages are
 * read. The text is the field's own; it is reported through [onQueryChange] and emptied when the
 * search ends, whoever ended it.
 */
@Composable
internal fun GroupSearchField(
    isSearching: Boolean,
    onFocused: () -> Unit,
    onQueryChange: (String) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    // Select mode turns the field off: it takes no focus and no text.
    enabled: Boolean = true,
    // 0 at rest, 1 once docked: Cancel opens and closes on the same value the field rises on.
    progress: () -> Float = { if (isSearching) 1f else 0f },
    onHeightChanged: (Int) -> Unit = {},
    // The field is composed when the pill in the list is tapped, so it takes the cursor and the
    // keyboard as it arrives.
    focusOnEntry: Boolean = false,
) {
    val text = rememberTextFieldState()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val requester = remember { FocusRequester() }
    var hasFocus by remember { mutableStateOf(false) }
    val currentOnQueryChange by rememberUpdatedState(onQueryChange)
    val currentOnFocused by rememberUpdatedState(onFocused)

    LaunchedEffect(text) {
        snapshotFlow { text.text.toString() }.collect { currentOnQueryChange(it) }
    }
    // Whoever ends the search (Cancel, Back, a result tap, select mode), the field goes back to
    // empty and lets go of the keyboard.
    LaunchedEffect(isSearching) {
        if (!isSearching) {
            text.clearText()
            if (hasFocus) focusManager.clearFocus()
        }
    }

    LaunchedEffect(enabled) {
        if (!enabled) {
            text.clearText()
            if (hasFocus) focusManager.clearFocus()
        }
    }

    // Brings the cursor, and the keyboard, back to the field.
    fun focusField() {
        requester.requestFocus()
        keyboard?.show()
    }
    LaunchedEffect(Unit) { if (focusOnEntry && enabled) focusField() }

    SearchFieldRow(
        modifier = modifier,
        enabled = enabled,
        onPillClick = ::focusField,
        onHeightChanged = onHeightChanged,
        pill = {
            BasicTextField(
                state = text,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = CodeTheme.dimens.grid.x2)
                    .focusRequester(requester)
                    .onFocusChanged {
                        hasFocus = it.isFocused
                        if (it.isFocused) currentOnFocused()
                    }
                    .testTag(SEARCH_FIELD_TAG),
                textStyle = CodeTheme.typography.textMedium.copy(color = CodeTheme.colors.textMain),
                cursorBrush = SolidColor(CodeTheme.colors.textMain),
                lineLimits = TextFieldLineLimits.SingleLine,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Search,
                ),
                onKeyboardAction = { keyboard?.hide() },
                decorator = TextFieldDecorator { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (text.text.isEmpty()) SearchHint()
                        inner()
                    }
                },
            )
            if (text.text.isNotEmpty()) {
                // Clearing leaves the search open and puts the cursor and keyboard back, so typing can go on.
                Box(
                    modifier = Modifier
                        .testTag(SEARCH_CLEAR_TAG)
                        .minimumInteractiveComponentSize()
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            text.clearText()
                            focusField()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(Res.string.action_clearEmojiSearch),
                        tint = CodeTheme.colors.textSecondary,
                        modifier = Modifier.size(CodeTheme.dimens.staticGrid.x5),
                    )
                }
            }
        },
        trailing = {
            // Cancel opens and closes on the field's own rise, so the two never drift apart. Its node is
            // there from the moment a search starts until the field is back at rest.
            val cancelPresent by remember { derivedStateOf { progress() > 0f } }
            if (isSearching || cancelPresent) {
                Text(
                    text = stringResource(UiRes.string.action_cancel),
                    style = CodeTheme.typography.textMedium,
                    color = CodeTheme.colors.textMain,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier
                        .testTag(SEARCH_CANCEL_TAG)
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
                            val width = (placeable.width * progress().coerceIn(0f, 1f)).roundToInt()
                            layout(width, placeable.height) { placeable.place(0, 0) }
                        }
                        .graphicsLayer { alpha = progress().coerceIn(0f, 1f) }
                        .clickable(enabled = isSearching, role = Role.Button, onClick = onCancel)
                        .minimumInteractiveComponentSize()
                        .padding(start = CodeTheme.dimens.grid.x1),
                )
            }
        },
    )
}

/**
 * The pill the list keeps for the field while browsing. It is a row of the list like any other:
 * it scrolls, blurs under the title bar and takes touches as one. Tapping it composes the real
 * field, which takes the cursor and the keyboard (see `ChatsScreenContent`).
 */
@Composable
internal fun GroupSearchPill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onHeightChanged: (Int) -> Unit = {},
) {
    SearchFieldRow(
        modifier = modifier,
        // Exposed as the search field it stands for: an empty editable text node with the hint as
        // its text, so accessibility services see an edit field and not a plain button. Loupe reports
        // its role as Input; TalkBack's spoken output has not been checked.
        pillModifier = Modifier
            .testTag(SEARCH_FIELD_TAG)
            .semantics { editableText = AnnotatedString("") },
        enabled = enabled,
        onPillClick = onClick,
        onHeightChanged = onHeightChanged,
        pill = {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = CodeTheme.dimens.grid.x2),
                contentAlignment = Alignment.CenterStart,
            ) { SearchHint() }
        },
    )
}

/**
 * The field's frame, shared by the pill in the list and the real field so the two are the same
 * picture: the magnifier and [pill] inside a rounded fill, with [trailing] beside it. The frame has
 * no background of its own; only the pill is filled.
 */
@Composable
private fun SearchFieldRow(
    modifier: Modifier,
    pillModifier: Modifier = Modifier,
    enabled: Boolean,
    onPillClick: () -> Unit,
    onHeightChanged: (Int) -> Unit,
    pill: @Composable RowScope.() -> Unit,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val noIndication = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .onSizeChanged { onHeightChanged(it.height) }
            .padding(horizontal = CodeTheme.dimens.inset, vertical = CodeTheme.dimens.grid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = pillModifier
                .weight(1f)
                .heightIn(min = SearchFieldHeight)
                .clip(CircleShape)
                // Opaque, so results blurring past a docked field do not show through the pill.
                .background(CodeTheme.colors.surfaceVariant.compositeOver(CodeTheme.colors.background))
                // The whole pill takes the tap, not only the text's own width.
                .clickable(
                    interactionSource = noIndication,
                    indication = null,
                    enabled = enabled,
                    onClick = onPillClick,
                )
                .padding(horizontal = CodeTheme.dimens.grid.x3),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = CodeTheme.colors.textSecondary,
                modifier = Modifier.size(CodeTheme.dimens.staticGrid.x5),
            )
            pill()
        }
        trailing()
    }
}

@Composable
private fun SearchHint() {
    Text(
        text = stringResource(Res.string.hint_search),
        style = CodeTheme.typography.textMedium,
        color = CodeTheme.colors.textSecondary,
        maxLines = 1,
    )
}
