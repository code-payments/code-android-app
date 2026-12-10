package com.flipcash.app.tipping.internal.screens

import android.os.Parcelable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.flipcash.app.theme.hairline
import com.flipcash.app.theme.textMuted
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.flipcash.app.core.chat.NewGroupStep
import com.flipcash.app.core.navigation.LocalNavBarShell
import com.flipcash.app.core.navigation.NavBarShell
import com.flipcash.app.core.data.Loadable
import com.flipcash.app.core.data.isLoaded
import com.flipcash.app.core.ui.DisplayTextInput
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.app.tipping.internal.BalancePresets
import com.flipcash.app.tipping.internal.CreateGroupViewModel
import com.flipcash.features.tipping.R
import com.getcode.navigation.flow.rememberFlowNavigator
import com.getcode.opencode.model.financial.Fiat
import com.flipcash.shared.common.ui.amount.AmountChip
import com.flipcash.shared.common.ui.amount.AmountChipDefaults
import com.getcode.theme.CodeTheme
import com.getcode.theme.rememberDynamicAccent
import com.getcode.theme.extraSmall
import com.getcode.ui.components.AppBarDefaults
import com.getcode.ui.components.AppBarWithTitle
import com.getcode.ui.theme.CodeCircularProgressIndicator
import com.getcode.ui.utils.rememberKeyboardController

/**
 * "New Public Group" — node 10127:118014 empty, 10127:118237 ready to create.
 *
 * Everything on the screen edits one draft held by [CreateGroupViewModel], so the currency sheet and
 * the custom-amount keypad can be separate steps without the form losing what was typed.
 *
 * Create is inert until the draft is complete *and* the creator's own balance satisfies the rule
 * they are setting. The last part is not obvious from the button alone, so the caption under the
 * card says so while it holds, and the refusal names the currency when Create is tapped anyway —
 * which is reachable, because the balance behind the check is a live flow.
 */
@Composable
internal fun NewGroupFormScreen(viewModel: CreateGroupViewModel) {
    val flowNavigator = rememberFlowNavigator<NewGroupStep, Parcelable>()
    val keyboard = rememberKeyboardController()
    val state by viewModel.stateFlow.collectAsStateWithLifecycle()

    val pickPicture = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            viewModel.dispatchEvent(CreateGroupViewModel.Event.OnImageSelected(uri))
        }
    }

    NewGroupFormContent(
        state = state,
        onBack = { keyboard.hideIfVisible { flowNavigator.exitCanceled() } },
        onCreate = {
            keyboard.hideIfVisible {
                viewModel.dispatchEvent(CreateGroupViewModel.Event.CreateRequested)
            }
        },
        onPickPicture = { pickPicture.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) },
        onChangeCurrency = {
            keyboard.hideIfVisible {
                flowNavigator.navigateTo(NewGroupStep.SelectCurrency)
            }
        },
        onPresetSelected = {
            viewModel.dispatchEvent(CreateGroupViewModel.Event.OnAmountSelected(it))
        },
        onCustomAmount = {
            keyboard.hideIfVisible {
                flowNavigator.navigateTo(NewGroupStep.CustomAmount)
            }
        },
    )
}

/**
 * The form itself, drawn from [state] alone so it can be shown without the flow or the view model.
 *
 * The three currency callbacks only matter on the public form, which is the only one with a
 * requirement section.
 */
@Composable
internal fun NewGroupFormContent(
    state: CreateGroupViewModel.State,
    onBack: () -> Unit,
    onCreate: () -> Unit,
    onPickPicture: () -> Unit,
    onChangeCurrency: () -> Unit = {},
    onPresetSelected: (Fiat) -> Unit = {},
    onCustomAmount: () -> Unit = {},
) {
    val keyboard = rememberKeyboardController()
    // Group Money's form (frames 1-04, 1-05) asks only for a name: no "(Required)", no footnote, and
    // a Create filled with the wallpaper accent once the name is in.
    val groupMoney = LocalNavBarShell.current == NavBarShell.GroupMoney

    // A private group's form opens on its name with the keyboard up; the public form keeps its own.
    val nameFocus = remember { FocusRequester() }
    // Focus asked for before the push transition settles is dropped, so it waits the transition
    // out; the keyboard follows the focus.
    if (state.isPrivate) {
        LaunchedEffect(Unit) {
            delay(NameFocusDelayMs)
            nameFocus.requestFocus()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        AppBarWithTitle(
            title = stringResource(
                if (state.isPrivate) R.string.title_newPrivateGroup else R.string.title_newPublicGroup
            ),
            titleAlignment = Alignment.CenterHorizontally,
            onBackIconClicked = onBack,
            endContent = {
                CreateAction(
                    enabled = state.canCreate,
                    isLoading = state.processingState.loading,
                    isSuccess = state.processingState.success,
                    onClick = onCreate,
                    blueFallback = groupMoney,
                )
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CodeTheme.dimens.inset)
                .padding(top = CodeTheme.dimens.grid.x3)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x9),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x2)) {
                IdentityCard(
                    image = state.image,
                    titleField = {
                        DisplayTextInput(
                            state = state.titleFieldState,
                            placeholder = stringResource(
                                if (groupMoney) R.string.hint_groupNameEdit else R.string.hint_groupName
                            ),
                            modifier = Modifier.fillMaxWidth().focusRequester(nameFocus),
                            style = CodeTheme.typography.screenTitle.copy(
                                color = CodeTheme.colors.textMain,
                            ),
                            placeholderStyle = CodeTheme.typography.screenTitle.copy(
                                color = CodeTheme.colors.textMain.copy(alpha = 0.2f),
                            ),
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.Words,
                                imeAction = ImeAction.Done,
                            ),
                            onKeyboardAction = { keyboard.hideIfVisible { } },
                        )
                    },
                    onPick = onPickPicture,
                )

                // Node 11203:65: what a private group is, said once, where privacy is chosen, because
                // it can't be undone.
                if (state.isPrivate && !groupMoney) {
                    Text(
                        modifier = Modifier.padding(horizontal = CodeTheme.dimens.grid.x3),
                        text = stringResource(R.string.subtitle_privateGroupFootnote),
                        style = CodeTheme.typography.caption.copy(fontSize = 13.sp, lineHeight = 17.sp),
                        color = CodeTheme.colors.textMuted(),
                    )
                }
            }

            // A private group has no rules (StartChat's private_group case carries none).
            if (!state.isPrivate) RequirementSection(
                state = state,
                onChangeCurrency = onChangeCurrency,
                onPresetSelected = onPresetSelected,
                onCustomAmount = onCustomAmount,
            )
        }
    }
}

/**
 * The Create capsule in the nav bar — node 10127:118237.
 *
 * Painted with the filled primary, as the currency creator's bill step paints its Next capsule.
 *
 * Unlike Next, Create commits over the network, so the capsule reports progress and success in place
 * of its label. The label stays in the layout while that happens — the pill would otherwise shrink
 * to the width of a spinner and jump back.
 *
 * The enabled capsule takes the wallpaper accent. [blueFallback] (Group Money's Create, frame 1-05,
 * node 13729:552) swaps the below-API-31 fallback from the theme's secondary to its blue.
 */
@Composable
private fun CreateAction(
    enabled: Boolean,
    isLoading: Boolean,
    isSuccess: Boolean,
    onClick: () -> Unit,
    blueFallback: Boolean = false,
) {
    val (accent, onAccent) = rememberDynamicAccent(
        fallbackAccent = if (blueFallback) CodeTheme.colors.badgeFocus else CodeTheme.colors.secondary,
        fallbackOnAccent = CodeTheme.colors.onAction,
    )

    val clickable = enabled && !isLoading && !isSuccess
    // An incomplete draft dims the capsule rather than removing it: it is the only thing on screen
    // that says the form has an end, so it stays visible while it is inert.
    val container = when {
        !enabled -> CodeTheme.colors.fillControl
        else -> accent
    }
    val content = when {
        !enabled -> CodeTheme.colors.textMuted()
        else -> onAccent
    }

    Box(
        // Laid out as a bar control is, so the capsule's end lands on the bar's keyline.
        modifier = AppBarDefaults.ControlFrame
            .clip(CircleShape)
            .background(container)
            .clickable(enabled = clickable, onClick = onClick)
            .padding(
                horizontal = CodeTheme.dimens.grid.x2,
                vertical = CodeTheme.dimens.grid.x1,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.action_create),
            style = CodeTheme.typography.textMedium,
            color = content,
            modifier = Modifier.alpha(if (isLoading || isSuccess) 0f else 1f),
        )

        if (isLoading) {
            CodeCircularProgressIndicator(
                strokeWidth = CodeTheme.dimens.thickBorder,
                color = content,
                modifier = Modifier.size(CodeTheme.dimens.grid.x3),
            )
        }

        if (isSuccess) {
            Icon(
                painter = painterResource(R.drawable.ic_check),
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(CodeTheme.dimens.grid.x3),
            )
        }
    }
}

/**
 * The picture-and-name card at the top of the form.
 *
 * The tile shows the pick as soon as it is made and keeps showing it while the re-encode runs —
 * [Loadable.Loading] carries the source uri for exactly that — so the only spinner is over an image
 * the user already recognises.
 */
@Composable
private fun IdentityCard(
    image: Loadable<android.net.Uri>,
    titleField: @Composable () -> Unit,
    onPick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CodeTheme.shapes.extraSmall)
            .background(CodeTheme.colors.backgroundRow)
            .padding(CodeTheme.dimens.grid.x5),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(AvatarSize)
                .clip(CircleShape)
                .background(CodeTheme.colors.backgroundRow)
                .border(CodeTheme.dimens.border, CodeTheme.colors.hairline(0.2f), CircleShape)
                .clickable(onClick = onPick),
            contentAlignment = Alignment.Center,
        ) {
            Crossfade(targetState = image, label = "group picture") { picture ->
                when {
                    picture.isLoaded() -> AsyncImage(
                        model = ImageRequest.Builder(LocalPlatformContext.current)
                            .data(picture.data)
                            .build(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )

                    picture.dataOrNull != null -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model = ImageRequest.Builder(LocalPlatformContext.current)
                                .data(picture.dataOrNull)
                                .build(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        CodeCircularProgressIndicator()
                    }

                    else -> Icon(
                        painter = painterResource(R.drawable.ic_camera),
                        contentDescription = null,
                        tint = CodeTheme.colors.textMuted(),
                        modifier = Modifier.size(CameraIconSize),
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f)) { titleField() }
    }
}

/**
 * The balance rule: which currency (its own section, over the amount), and how much of it.
 */
@Composable
private fun RequirementSection(
    state: CreateGroupViewModel.State,
    onChangeCurrency: () -> Unit,
    onPresetSelected: (Fiat) -> Unit,
    onCustomAmount: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x2),
    ) {
        Text(
            modifier = Modifier.padding(horizontal = CodeTheme.dimens.grid.x3),
            text = stringResource(R.string.title_communityCurrency),
            style = LabelStyle,
            color = CodeTheme.colors.textMuted(),
        )

        MintRow(state = state, onClick = onChangeCurrency)

        Text(
            // Its own section: the extra top inset is the gap between sections, not a label's.
            modifier = Modifier.padding(
                start = CodeTheme.dimens.grid.x3,
                end = CodeTheme.dimens.grid.x3,
                top = CodeTheme.dimens.grid.x3,
            ),
            text = stringResource(R.string.title_minimumBalanceRequired),
            style = LabelStyle,
            color = CodeTheme.colors.textMuted(),
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CodeTheme.shapes.extraSmall)
                .background(CodeTheme.colors.backgroundRow)
                .padding(CodeTheme.dimens.grid.x3),
            verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x2),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.grid.x2),
            ) {
                BalancePresets.forEach { preset ->
                    AmountChip(
                        modifier = Modifier.weight(1f),
                        selected = state.amount == preset,
                        onClick = { onPresetSelected(preset) },
                    ) { textColor ->
                        Text(
                            text = preset.inDisplayCurrency().formatted(rule = Fiat.FormattingRule.Truncated),
                            style = ChipStyle,
                            color = textColor,
                        )
                    }
                }

                // The fourth slot is the keypad's. A custom amount has nowhere else to show, so it
                // takes this chip's face and the ellipsis is what an unused slot looks like.
                val custom = state.customAmount
                AmountChip(
                    modifier = Modifier.weight(1f),
                    selected = custom != null,
                    onClick = onCustomAmount,
                ) { textColor ->
                    Text(
                        text = custom?.inDisplayCurrency()?.formatted(rule = Fiat.FormattingRule.Truncated) ?: "•••",
                        style = ChipStyle,
                        color = textColor,
                    )
                }
            }
        }

        // Create dims for three reasons, and two of them — no name, no amount — are visible in the
        // form itself. The third is not: a rule the creator cannot meet looks exactly like a
        // complete draft. So the caption stops explaining what the requirement does to anyone else
        // and says what is holding this creator up instead.
        val unsatisfied = state.rules != null && !state.selfSatisfied

        Text(
            modifier = Modifier.padding(horizontal = CodeTheme.dimens.grid.x3),
            text = when {
                unsatisfied -> stringResource(R.string.error_description_groupRuleNotSelfSatisfied)
                // A picked token that has left the list has no name; the rule still holds for it.
                else -> state.currencyName?.let {
                    stringResource(R.string.subtitle_groupBalanceRequirementToken, it)
                } ?: stringResource(R.string.subtitle_groupBalanceRequirement)
            },
            style = CodeTheme.typography.caption.copy(fontSize = 13.sp, lineHeight = 17.sp),
            color = if (unsatisfied) CodeTheme.colors.textError else CodeTheme.colors.textMuted(),
        )
    }
}

/**
 * The currency row, dressed as the group info screen's Token row: 56 high, 16 in from the edges,
 * a 32 icon and the name, and a chevron in textSecondary on the 12-radius card background.
 */
@Composable
private fun MintRow(state: CreateGroupViewModel.State, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MintRowRadius))
            .background(CodeTheme.colors.backgroundRow)
            .height(MintRowHeight)
            .clickable(onClick = onClick)
            .padding(horizontal = MintRowInset),
        horizontalArrangement = Arrangement.spacedBy(CodeTheme.dimens.staticGrid.x2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = ImageRequest.Builder(LocalPlatformContext.current)
                .data(state.token?.imageUrl)
                .build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(MintIconSize)
                .clip(CircleShape)
                .background(CodeTheme.colors.fillControl),
        )

        // No currency yet, or a picked token whose balance has since left the list: there is no
        // name to show, so the row falls back to the sheet's own title rather than a blank line.
        val name = state.currencyName
        Text(
            modifier = Modifier.weight(1f),
            text = name ?: stringResource(R.string.title_selectCurrency),
            style = CodeTheme.typography.textMedium,
            color = if (name == null) CodeTheme.colors.textSecondary else CodeTheme.colors.textMain,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )

        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            tint = CodeTheme.colors.textSecondary,
        )
    }
}

private val AvatarSize = 74.dp
private val CameraIconSize = 40.dp
private val MintIconSize = 32.dp
private val MintRowHeight = 56.dp
private val MintRowInset = 16.dp
private val MintRowRadius = 12.dp

private val LabelStyle
    @Composable get() = CodeTheme.typography.textMedium.copy(
        fontSize = 17.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
    )

private val ChipStyle
    @Composable get() = AmountChipDefaults.TextStyle

/** Long enough for the form's push transition to finish before it asks for focus. */
private const val NameFocusDelayMs = 400L
