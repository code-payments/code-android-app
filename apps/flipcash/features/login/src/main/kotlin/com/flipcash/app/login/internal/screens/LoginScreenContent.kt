package com.flipcash.app.login.internal.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.Icon
import androidx.compose.material.IconButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Science
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import com.flipcash.app.core.chrome.ChromeTabsUtils
import com.flipcash.features.login.R
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.ui.core.noRippleClickable
import com.getcode.view.LoadingSuccessState

@Composable
internal fun LoginRouterScreenContent(
    isLoggingIn: LoadingSuccessState = LoadingSuccessState(),
    isCreatingAccount: LoadingSuccessState = LoadingSuccessState(),
    isLabsOpen: Boolean,
    createAccount: () -> Unit,
    login: () -> Unit,
    onLogoTapped: () -> Unit,
    openBetaFlags: () -> Unit,
) {
    val context = LocalContext.current
    val isDark = CodeTheme.colors.isDark

    Box(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(Modifier.weight(1f))

            Column(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .noRippleClickable(enabled = !isLabsOpen) { onLogoTapped() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(CodeTheme.dimens.inset)
            ) {
                Image(
                    painter = painterResource(R.drawable.ic_flipcash_logo_w_name_large),
                    // White-baked: tinted so it takes the text colour in either appearance.
                    colorFilter = ColorFilter.tint(CodeTheme.colors.textMain),
                    contentDescription = "",
                )
            }

            Spacer(Modifier.weight(1f))

            Column(verticalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap)) {
                FlipcashButton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .testTag("create_account_button"),
                    enabled = !isCreatingAccount.loading && !isCreatingAccount.success && !isLoggingIn.loading,
                    isLoading = isCreatingAccount.loading,
                    isSuccess = isCreatingAccount.success,
                    onClick = createAccount,
                    text = stringResource(R.string.action_createNewAccount),
                )
                FlipcashButton(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = CodeTheme.dimens.inset)
                        .testTag("login_button"),
                    onClick = login,
                    isLoading = isLoggingIn.loading,
                    isSuccess = isLoggingIn.success,
                    text = stringResource(R.string.action_logIn),
                    style = FlipcashButtonStyle.TextLink,
                )
            }


            val bottomString = buildAnnotatedString {
                append(stringResource(R.string.login_description_byTapping))
                append(" ")
                append(stringResource(R.string.login_description_agreeToOur))
                append(" ")
                pushStringAnnotation(tag = "tos", annotation = stringResource(R.string.app_tos))
                withStyle(style = SpanStyle(textDecoration = TextDecoration.Underline)) {
                    append(stringResource(R.string.title_termsOfService))
                }
                pop()
                append(" ")
                append(stringResource(R.string.core_and))
                append(" ")
                pushStringAnnotation(
                    tag = "policy",
                    annotation = stringResource(R.string.app_privacy_policy)
                )
                withStyle(style = SpanStyle(textDecoration = TextDecoration.Underline)) {
                    append(stringResource(R.string.title_privacyPolicy))
                }
                pop()
            }

            ClickableText(
                text = bottomString,
                style = CodeTheme.typography.caption.copy(
                    textAlign = TextAlign.Center,
                    color = CodeTheme.colors.textSecondary
                ),
                modifier = Modifier
                    .padding(CodeTheme.dimens.grid.x4),
                onClick = { offset ->
                    bottomString.getStringAnnotations(tag = "tos", start = offset, end = offset)
                        .firstOrNull()?.let {
                            ChromeTabsUtils.launchUrl(context, it.item, isDark = isDark)
                        }
                    bottomString.getStringAnnotations(tag = "policy", start = offset, end = offset)
                        .firstOrNull()?.let {
                            ChromeTabsUtils.launchUrl(context, it.item, isDark = isDark)
                        }
                }
            )
        }

        if (isLabsOpen) {
            IconButton(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = CodeTheme.dimens.grid.x2),
                onClick = openBetaFlags
            ) {
                Icon(Icons.Filled.Science, contentDescription = null, tint = CodeTheme.colors.textMain)
            }
        }
    }
}