package com.flipcash.app.backupkey

import com.flipcash.app.accesskey.AccessKeyImage
import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.backupkey.internal.AccessKeyBackupPromptViewModel
import com.flipcash.app.core.backup.AccessKeyBackupBarOwner
import com.flipcash.app.core.backup.AccessKeyBackupPromptModel.ButtonState
import com.flipcash.core.R
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.theme.ButtonMetrics
import com.getcode.theme.CodeTheme
import com.getcode.ui.components.button.FlipcashButton
import com.getcode.ui.components.button.FlipcashButtonStyle
import com.getcode.ui.core.bottomEdgePadding
import com.getcode.ui.core.bottomEdgePaddingUnderTextLink
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.Executor

/**
 * The blocking Access Key backup prompt (spec A3–A6a). It has no close affordance and consumes the
 * back gesture; it leaves only when the coordinator reports the prompt finished.
 *
 * Meant to be hosted as a root overlay, so each presentation builds its own state and renders its
 * own image.
 */
@Composable
fun AccessKeyBackupPrompt(
    modifier: Modifier = Modifier,
    /** Reports a screenshot the system detected while the key shows, for tests and debug builds. */
    debugScreenshotTrigger: ((onScreenshot: () -> Unit) -> Unit)? = null,
    /** Runs when the success state ends, before the prompt leaves, so the host can route first. */
    onCompleted: () -> Unit = {},
) {
    // A fresh key per presentation, so a second presentation (or another account) renders its own
    // image instead of reusing the last one.
    val viewModelKey = remember { UUID.randomUUID().toString() }
    val viewModel = hiltViewModel<AccessKeyBackupPromptViewModel>(key = viewModelKey)
    val currentOnCompleted by rememberUpdatedState(onCompleted)
    val model = remember(viewModel) { viewModel.newModel(onCompleted = { currentOnCompleted() }) }

    val ui by viewModel.uiFlow.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    // Nothing leaves this prompt but a finished backup.
    BackHandler(enabled = true) { }

    DisposableEffect(model) {
        onDispose {
            model.promptDisappeared()
            viewModel.releaseImage()
        }
    }

    LifecycleResumeEffect(model) {
        model.activeChanged(true)
        onPauseOrDispose { model.activeChanged(false) }
    }

    // A prompt that replaces one which recorded the backup and left finishes it, not asks again.
    LaunchedEffect(model) { model.resumeIfBackedUp() }

    // The prompt's own save error and confirmation cover the key: a capture then shows no key.
    LaunchedEffect(model) {
        BottomBarManager.messages
            .map { messages -> messages.any { it.owner == AccessKeyBackupBarOwner } }
            .distinctUntilChanged()
            .collect { model.keyCoverChanged(it) }
    }

    val isImageShowing = ui.accessKeyCroppedBitmap != null
    val currentIsImageShowing by rememberUpdatedState(isImageShowing)
    val onScreenshot = {
        // A capture while the key isn't drawn yet shows no key, so it doesn't count (spec A2).
        if (currentIsImageShowing) scope.launch { model.screenshotTaken() }
        Unit
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        ScreenCaptureEffect(onCapture = { onScreenshot() })
    }
    if (debugScreenshotTrigger != null) {
        DisposableEffect(debugScreenshotTrigger) {
            debugScreenshotTrigger(onScreenshot)
            onDispose { }
        }
    }

    val confirmTitle = stringResource(R.string.title_accessKeyBackupConfirmScreenshot)
    val confirmMessage = stringResource(R.string.description_accessKeyBackupConfirmScreenshot)
    val confirmSaved = stringResource(R.string.action_accessKeyBackupConfirmSaved)
    val goBack = stringResource(R.string.action_goBack)
    LaunchedEffect(state.isConfirmingScreenshot) {
        if (!state.isConfirmingScreenshot) return@LaunchedEffect
        BottomBarManager.showMessage(
            BottomBarManager.BottomBarMessage(
                title = confirmTitle,
                subtitle = confirmMessage,
                actions = listOf(
                    BottomBarAction(
                        text = confirmSaved,
                        onClick = { scope.launch { model.screenshotConfirmed() } },
                    ),
                    BottomBarAction(
                        text = goBack,
                        style = BottomBarManager.BottomBarButtonStyle.Filled50,
                        onClick = { model.screenshotConfirmationDismissed() },
                    ),
                ),
                showCancel = false,
                type = BottomBarManager.BottomBarMessageType.DEFAULT,
                // Back and a tap outside answer like "Go Back".
                onClose = { model.screenshotConfirmationDismissed() },
                owner = AccessKeyBackupBarOwner,
            )
        )
    }

    // API 34+ detects the screenshot itself, so its description always ends with the sentence saying
    // so, and the link joins it only after a failed save. Older versions can't detect one: they offer
    // the link from the start and keep the plain description, since a screenshot alone wouldn't
    // continue (spec A5).
    val supportsDetection = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    val affordance = screenshotAffordance(supportsDetection, state.showsScreenshotLink)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CodeTheme.colors.backgroundMain)
            // The prompt covers the Groups list, which stays composed beneath it: take the touches
            // so a drag or tap doesn't reach the hidden rows.
            .pointerInput(Unit) {}
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
            )
            .padding(horizontal = CodeTheme.dimens.inset)
            .padding(top = CodeTheme.dimens.grid.x4),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                modifier = Modifier.fillMaxWidth(),
                text = stringResource(R.string.title_accessKeyBackupPrompt),
                style = CodeTheme.typography.screenTitle.copy(textAlign = TextAlign.Center),
                color = CodeTheme.colors.textMain,
            )

            AccessKeyImage(
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = CodeTheme.dimens.grid.x4),
                bitmap = ui.accessKeyCroppedBitmap,
                contentDescription = ui.wordsFormatted,
            )

            Text(
                modifier = Modifier.fillMaxWidth(),
                text = stringResource(
                    if (affordance.descriptionMentionsScreenshot) {
                        R.string.description_accessKeyBackupPromptScreenshot
                    } else {
                        R.string.description_accessKeyBackupPrompt
                    },
                ),
                style = CodeTheme.typography.textMedium.copy(textAlign = TextAlign.Center),
                color = CodeTheme.colors.textMain,
            )

            Spacer(Modifier.height(CodeTheme.dimens.grid.x4))

            AccessKeyBackupActions(
                showsLink = affordance.link,
                buttonState = state.buttonState,
                onSave = { scope.launch { model.saveTapped() } },
                onTookScreenshot = { model.screenshotLinkTapped() },
            )
        }
    }
}

/**
 * "Save Access Key to Photos", and the "Took a Screenshot Instead?" link under it when [showsLink].
 *
 * Without the link the button is the screen's last action and sits at the house bottom gap. After a
 * failed save the link takes its place there and the button moves up on the theme's spring: the save
 * error's scrim only dims the prompt, so a jump would show through it.
 */
@Composable
internal fun AccessKeyBackupActions(
    showsLink: Boolean,
    buttonState: ButtonState,
    onSave: () -> Unit,
    onTookScreenshot: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
            .then(if (showsLink) Modifier.bottomEdgePaddingUnderTextLink() else Modifier.bottomEdgePadding()),
        verticalArrangement = Arrangement.spacedBy(ButtonMetrics.Gap),
    ) {
        FlipcashButton(
            modifier = Modifier.fillMaxWidth(),
            onClick = onSave,
            text = stringResource(R.string.action_saveAccessKeyToPhotos),
            isLoading = buttonState == ButtonState.Loading,
            isSuccess = buttonState == ButtonState.Success,
            enabled = buttonState == ButtonState.Normal,
        )
        AnimatedVisibility(
            visible = showsLink,
            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
            exit = ExitTransition.None,
        ) {
            FlipcashButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = onTookScreenshot,
                text = stringResource(R.string.action_accessKeyBackupTookScreenshot),
                style = FlipcashButtonStyle.TextLink,
                enabled = buttonState == ButtonState.Normal,
            )
        }
    }
}

/** What the prompt offers beside "Save Access Key to Photos" for a backup made with a screenshot. */
internal data class ScreenshotAffordance(
    /** The description's last sentence: the system reports the capture, so nothing needs tapping. */
    val descriptionMentionsScreenshot: Boolean,
    /** The tappable "Took a Screenshot Instead?" button, for what the system can't report. */
    val link: Boolean,
)

/**
 * API 34+ detects a screenshot itself, so its description always ends with the screenshot sentence and
 * the link is added after a failed save. Older versions can't detect one: they show the link from the
 * start with the plain description, since the sentence would promise that a screenshot alone
 * continues.
 */
internal fun screenshotAffordance(
    supportsDetection: Boolean,
    showsScreenshotLink: Boolean,
): ScreenshotAffordance = ScreenshotAffordance(
    descriptionMentionsScreenshot = supportsDetection,
    link = !supportsDetection || showsScreenshotLink,
)

/**
 * Reports system screenshots while the prompt is started (spec A5, API 34+). The app's manifest
 * declares DETECT_SCREEN_CAPTURE; this library module can't see it, so lint can't either.
 */
@SuppressLint("MissingPermission")
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@Composable
private fun ScreenCaptureEffect(onCapture: () -> Unit) {
    val activity = LocalActivity.current ?: return
    val currentOnCapture by rememberUpdatedState(onCapture)
    LifecycleStartEffect(activity) {
        val callback = Activity.ScreenCaptureCallback { currentOnCapture() }
        val executor = Executor { command -> activity.runOnUiThread(command) }
        activity.registerScreenCaptureCallback(executor, callback)
        onStopOrDispose { activity.unregisterScreenCaptureCallback(callback) }
    }
}
