package com.flipcash.app.tokens.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.flipcash.app.tokens.DepositWait
import com.flipcash.shared.tokens.R
import com.getcode.theme.CodeTheme
import com.getcode.theme.LocalDarkColorScheme
import com.getcode.theme.StayDarkSystemBars
import com.getcode.theme.White
import com.getcode.ui.components.Modal
import com.getcode.ui.components.text.AmountArea
import com.getcode.ui.theme.ButtonState
import com.getcode.ui.theme.CodeButton
import com.getcode.ui.utils.AnimationUtils
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import java.util.UUID

/** The session's [DepositWait], provided by `MainActivity`. Null in a preview, where no bill is shown. */
val LocalDepositWait = staticCompositionLocalOf<DepositWait?> { null }

/**
 * Presents the "You deposited" bill for a landed USDC deposit over its screen, once the app says so.
 *
 * Several hosts can be on screen at once (the app root, the Deposit USDC screen, a request's
 * details); the one that joined last is in front and presents the bill, so it appears over the
 * screen the user is on. The one at the app's root is [global]: it presents the bill only when no
 * screen hosts it. The sheet is not dismissible: only Put in Wallet clears it.
 *
 * [onPutInWallet] runs after the sheet has finished leaving, and only when the bill was cleared. A
 * host that loses the front seat while the bill is due sends no callback, because the bill is
 * still due.
 */
@Composable
fun DepositReceiptHost(
    modifier: Modifier = Modifier,
    global: Boolean = false,
    onPutInWallet: () -> Unit = {},
) {
    val wait = LocalDepositWait.current ?: return
    val id = remember { UUID.randomUUID().toString() }
    DisposableEffect(wait, id) {
        wait.addHost(id, global)
        onDispose { wait.removeHost(id) }
    }

    val state by wait.state.collectAsState()
    val hosts by wait.hosts.collectAsState()
    val receipt = state.receipt.takeIf { hosts.lastOrNull() == id }

    // The last bill stays drawn while the sheet slides out.
    var shown by remember { mutableStateOf<DepositWait.Receipt?>(null) }
    if (receipt != null) shown = receipt

    val visible = remember { MutableTransitionState(false) }
    visible.targetState = receipt != null

    val latestOnPutInWallet by rememberUpdatedState(onPutInWallet)
    LaunchedEffect(wait, visible) {
        snapshotFlow { visible.isIdle && !visible.currentState }
            .distinctUntilChanged()
            .filter { it }
            .collect {
                // The first idle-and-hidden emission is the initial state, not an exit.
                if (shown != null && wait.state.value.receipt == null) {
                    shown = null
                    latestOnPutInWallet()
                }
            }
    }

    if (receipt == null && visible.isIdle && !visible.currentState) return

    BackHandler(enabled = receipt != null) { /* Not dismissible. */ }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        AnimatedVisibility(
            visibleState = visible,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            // Light icons over the dark scrim while the bill is up.
            StayDarkSystemBars()
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // A bill is presented dark, scrim included, in both appearances (BillOverlay's).
                    .background(LocalDarkColorScheme.current.scrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    ),
            )
        }
        AnimatedVisibility(
            visibleState = visible,
            enter = AnimationUtils.modalEnter(),
            exit = AnimationUtils.modalExit,
        ) {
            shown?.let { bill ->
                DepositReceiptSheet(
                    amountText = bill.amount.formatted(),
                    onPutInWallet = wait::putInWallet,
                )
            }
        }
    }
}

/** The bill: "You deposited", the amount, and Put in Wallet. */
@Composable
internal fun DepositReceiptSheet(
    amountText: String,
    onPutInWallet: () -> Unit,
) {
    Modal {
        Text(
            style = CodeTheme.typography.textLarge.copy(fontWeight = FontWeight.Bold),
            color = White,
            text = stringResource(R.string.title_depositUsdcYouDeposited),
        )

        AmountArea(amountText = amountText, isClickable = false)

        CodeButton(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = CodeTheme.dimens.grid.x6,
                    bottom = CodeTheme.dimens.inset,
                ),
            onClick = onPutInWallet,
            buttonState = ButtonState.Filled,
            text = stringResource(R.string.action_depositUsdcPutInWallet),
        )
    }
}
