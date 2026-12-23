package com.flipcash.app.withdrawal.v2

import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Resources
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.flipcash.app.core.ui.CurrencyHolder
import com.flipcash.features.withdrawal.R
import com.flipcash.shared.amountentry.AmountEntryAction
import com.flipcash.shared.amountentry.AmountEntryConfig
import com.flipcash.shared.amountentry.AmountEntryController
import com.flipcash.shared.amountentry.AmountEntryDelegate
import com.flipcash.shared.amountentry.AmountEntryHint
import com.flipcash.shared.amountentry.AmountEntryLabel
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.solana.keys.PublicKey
import com.getcode.theme.CodeTheme
import com.getcode.theme.DesignSystem
import com.getcode.ui.components.bars.BottomBarContainer
import com.getcode.ui.components.bars.rememberBarManager
import com.getcode.ui.components.text.NumberInputHelper
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import kotlin.math.roundToLong

/** What the fixtures stand in for an account, a balance and the server with. */
internal object WithdrawV2Fixtures {
    /** The owner account the fixture check accepts. */
    const val VALID = "4Nd1mBQtrMJVYVfKf2PJy9NZUZdTAsp7D4xWLs4gDB4T"

    /** The fixture check answers "token account" for this one. */
    const val TOKEN_ACCOUNT = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"

    /** The fixture check fails once for this one, then accepts it, so "Retry" has somewhere to go. */
    const val CHECK_FAILS_ONCE = "So11111111111111111111111111111111111111112"

    /** The fixture check never answers this one, so "Checking address…" stays up. */
    const val NEVER_ANSWERS = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"

    /** Too short to be a key: the model rejects it without a check. */
    const val MALFORMED = "4Nd1mBQtrM"

    const val CEILING = 187.82
    const val CEILING_TEXT = "\$187.82"
    const val FEE_MICROS = 250_000L
    const val FEE_TEXT = "\$0.25"
    const val AMOUNT_MICROS = 5_000_000L

    /** Long enough for "Checking address…" to show after the model's 300 ms. */
    const val CHECK_MS = 1_500L
}

/**
 * One row of the picker. [label] is what the picker shows and a device check taps; [key] is the
 * optional `state` intent extra that opens the row directly.
 */
internal enum class WithdrawV2Fixture(
    val label: String,
    val key: String,
    /** Typed on the keypad before the amount step shows. */
    val typed: String = "",
    /** Put on the device clipboard before the address step shows; null clears it. */
    val clip: String? = null,
    /** Whether the address step starts with [clip] pasted. */
    val pasted: Boolean = false,
    val amountMicros: Long = WithdrawV2Fixtures.AMOUNT_MICROS,
) {
    Amount("Fixture: amount", "amount"),
    AmountOver("Fixture: amount over ceiling", "amount-over", typed = "250"),
    AmountTooSmall("Fixture: amount too small", "amount-small", typed = "0.15"),
    AddressEmpty("Fixture: address empty", "address-empty", clip = WithdrawV2Fixtures.VALID),
    AddressNoClipboard("Fixture: address, clipboard empty", "address-noclip"),
    AddressChecking(
        "Fixture: address checking",
        "address-checking",
        clip = WithdrawV2Fixtures.NEVER_ANSWERS,
        pasted = true,
    ),
    AddressValid("Fixture: address valid", "address-valid", clip = WithdrawV2Fixtures.VALID, pasted = true),
    AddressInvalid(
        "Fixture: address invalid",
        "address-invalid",
        clip = WithdrawV2Fixtures.MALFORMED,
        pasted = true,
    ),
    AddressTokenAccount(
        "Fixture: address token account",
        "address-token",
        clip = WithdrawV2Fixtures.TOKEN_ACCOUNT,
        pasted = true,
    ),
    AddressCheckFailed(
        "Fixture: address check failed",
        "address-failed",
        clip = WithdrawV2Fixtures.CHECK_FAILS_ONCE,
        pasted = true,
    ),
    AddressFeeCoversAmount(
        "Fixture: address, fee covers amount",
        "address-fee",
        clip = WithdrawV2Fixtures.VALID,
        pasted = true,
        amountMicros = 200_000L,
    ),
    ;

    val isAmount: Boolean get() = key.startsWith("amount")
}

/**
 * Fixture screens for a device check. No Hilt, no account, no network and no Money: the amount
 * step runs on [FixtureAmountController] and the address step on the real [WithdrawAddressModel]
 * with [FixtureChecks] for the server. It opens on a picker, so a check needs no intent extra.
 *
 * The trays here are raised by this host with the production strings. The view models that raise
 * them in the app need an account, so this shows the copy and the tray, not the view models.
 */
class WithdrawV2PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // The screens are dark in either system theme, so the bars take light icons, as in the app.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        window.isNavigationBarContrastEnforced = false
        super.onCreate(savedInstanceState)
        BottomBarManager.clear()
        val initial = intent.getStringExtra("state")?.let { key ->
            WithdrawV2Fixture.entries.firstOrNull { it.key == key }
        }
        setContent {
            DesignSystem {
                Box(modifier = Modifier.fillMaxSize().background(CodeTheme.colors.backgroundMain)) {
                    Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.statusBars)) {
                        WithdrawV2FixtureHost(initial)
                    }
                    BottomBarContainer(rememberBarManager().barMessages)
                }
            }
        }
    }
}

private sealed interface FixtureScreen {
    data object Picker : FixtureScreen
    data class Show(val fixture: WithdrawV2Fixture, val amountMicros: Long = fixture.amountMicros) : FixtureScreen
    data class Review(val address: String, val amountMicros: Long) : FixtureScreen
}

@Composable
private fun WithdrawV2FixtureHost(initial: WithdrawV2Fixture?) {
    var screen by remember {
        mutableStateOf(initial?.let { FixtureScreen.Show(it) } ?: FixtureScreen.Picker)
    }
    val toPicker = {
        BottomBarManager.clear()
        screen = FixtureScreen.Picker
    }
    BackHandler(enabled = screen != FixtureScreen.Picker, onBack = toPicker)

    when (val current = screen) {
        FixtureScreen.Picker -> Picker(onPick = { screen = FixtureScreen.Show(it) })

        is FixtureScreen.Show -> if (current.fixture.isAmount) {
            AmountFixture(
                fixture = current.fixture,
                onBack = toPicker,
                onAddress = { micros -> screen = FixtureScreen.Show(WithdrawV2Fixture.AddressEmpty, micros) },
            )
        } else {
            AddressFixture(
                fixture = current.fixture,
                amountMicros = current.amountMicros,
                onBack = toPicker,
                onChangeAmount = { screen = FixtureScreen.Show(WithdrawV2Fixture.Amount) },
                onReview = { address -> screen = FixtureScreen.Review(address, current.amountMicros) },
            )
        }

        is FixtureScreen.Review -> FixtureNote(
            "Fixture: review opens with ${current.address} and ${current.amountMicros} micros",
        )
    }
}

@Composable
private fun Picker(onPick: (WithdrawV2Fixture) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = CodeTheme.dimens.inset),
    ) {
        FixtureNote("Withdraw v2 fixtures")
        WithdrawV2Fixture.entries.forEach { fixture ->
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onPick(fixture) }
                    .wrapContentHeight(),
                text = fixture.label,
                style = CodeTheme.typography.textMedium,
                color = CodeTheme.colors.textMain,
            )
        }
    }
}

@Composable
private fun FixtureNote(text: String) {
    Text(
        modifier = Modifier.padding(vertical = CodeTheme.dimens.grid.x3),
        text = text,
        style = CodeTheme.typography.textLarge,
        color = CodeTheme.colors.textMain,
    )
}

@Composable
private fun AmountFixture(fixture: WithdrawV2Fixture, onBack: () -> Unit, onAddress: (Long) -> Unit) {
    val resources = LocalContext.current.resources
    val controller = remember(fixture) {
        FixtureAmountController(
            enterUpTo = resources.getString(R.string.withdrawV2_amount_enterUpTo, WithdrawV2Fixtures.CEILING_TEXT),
            next = resources.getString(R.string.withdrawV2_amount_next),
        ).also { it.type(fixture.typed) }
    }
    WithdrawAmountContent(
        controller = controller,
        onBack = onBack,
        onNext = {
            val micros = (controller.entered * 1_000_000).roundToLong()
            // The minimum is the fee plus one cent; under it the app explains with this tray.
            if (micros < WithdrawV2Fixtures.FEE_MICROS + 10_000L) showTooSmallTray(resources) else onAddress(micros)
        },
    )
}

@Composable
private fun AddressFixture(
    fixture: WithdrawV2Fixture,
    amountMicros: Long,
    onBack: () -> Unit,
    onChangeAmount: () -> Unit,
    onReview: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val model = remember(fixture, amountMicros) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (fixture.clip != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("address", fixture.clip))
        } else {
            clipboard.clearPrimaryClip()
        }
        WithdrawAddressModel(
            scope = scope,
            clipboard = AndroidClipboardGateway(clipboard),
            check = FixtureChecks()::check,
            amountMicros = amountMicros,
            flatFeeMicros = WithdrawV2Fixtures.FEE_MICROS,
        ).also { if (fixture.pasted) it.onPaste() }
    }
    val state by model.state.collectAsStateWithLifecycle()
    val field = remember(model) { TextFieldState() }

    LaunchedEffect(model) {
        model.effects.collect { effect ->
            when (effect) {
                is AddressEffect.Proceed -> onReview(effect.address)
                AddressEffect.FeeCoversAmount -> showFeeTray(context.resources, amountMicros, onChangeAmount)
            }
        }
    }

    WithdrawAddressContent(
        state = state,
        textField = field,
        onTextChanged = model::onTextChanged,
        onFocusChanged = model::onFocusChanged,
        onPaste = model::onPaste,
        onClear = model::onClear,
        onRetry = model::onRetry,
        onNext = model::onNext,
        onNoWallet = { showWalletTray(context.resources) },
        onBack = onBack,
    )
}

/** Tray 2.9, as `WithdrawAddressViewModel.showNoWalletTray` raises it. */
private fun showWalletTray(resources: Resources) {
    BottomBarManager.showInfo(
        title = resources.getString(R.string.withdrawV2_tray_wallet_title),
        message = resources.getString(R.string.withdrawV2_tray_wallet_body),
        actions = listOf(BottomBarAction(text = resources.getString(R.string.withdrawV2_tray_ok))),
    )
}

/** Tray 2.10, as `WithdrawAddressViewModel` raises it for `AddressEffect.FeeCoversAmount`. */
private fun showFeeTray(resources: Resources, amountMicros: Long, onChangeAmount: () -> Unit) {
    val amount = "\$%.2f".format(amountMicros / 1_000_000.0)
    BottomBarManager.showInfo(
        title = resources.getString(R.string.withdrawV2_tray_larger_title),
        message = resources.getString(R.string.withdrawV2_tray_larger_body, WithdrawV2Fixtures.FEE_TEXT, amount),
        actions = listOf(
            BottomBarAction(
                text = resources.getString(R.string.withdrawV2_tray_larger_change),
                onClick = onChangeAmount,
            ),
        ),
        showCancel = true,
    )
}

/** The too-small dialog, as `WithdrawAmountViewModel` raises it for `AmountEffect.TooSmall`. */
private fun showTooSmallTray(resources: Resources) {
    BottomBarManager.showInfo(
        title = resources.getString(R.string.withdrawV2_amount_tooSmall_title),
        message = resources.getString(R.string.withdrawV2_amount_tooSmall_body),
    )
}

/** The server's address check, answered from [WithdrawV2Fixtures]. */
private class FixtureChecks {
    private var failedOnce = false

    suspend fun check(address: String): Result<WithdrawalAvailability> {
        delay(WithdrawV2Fixtures.CHECK_MS)
        return when (address) {
            WithdrawV2Fixtures.NEVER_ANSWERS -> awaitCancellation()
            WithdrawV2Fixtures.VALID -> Result.success(availability())
            WithdrawV2Fixtures.TOKEN_ACCOUNT ->
                Result.success(availability(kind = WithdrawalAvailability.Kind.TokenAccount))

            WithdrawV2Fixtures.CHECK_FAILS_ONCE -> if (failedOnce) {
                Result.success(availability())
            } else {
                failedOnce = true
                Result.failure(IOException("fixture: the check did not complete"))
            }

            else -> Result.success(availability(valid = false, kind = WithdrawalAvailability.Kind.Unknown))
        }
    }

    private fun availability(
        valid: Boolean = true,
        kind: WithdrawalAvailability.Kind = WithdrawalAvailability.Kind.OwnerAccount,
    ) = WithdrawalAvailability(
        destination = KEY,
        isValid = valid,
        kind = kind,
        hasResolvedDestination = kind == WithdrawalAvailability.Kind.OwnerAccount,
        resolvedDestination = KEY,
        requiresInitialization = false,
        feeAmount = null,
    )

    private companion object {
        val KEY = PublicKey(List(32) { (it + 1).toByte() })
    }
}

/**
 * A keypad the fixture can type on. The hint turns to an error over [WithdrawV2Fixtures.CEILING]
 * and "Next" needs a positive amount at or under it. `WithdrawAmountModel` owns the real rule and
 * `WithdrawAmountModelTest` covers it; this one only moves the screen between its states.
 */
private class FixtureAmountController(
    private val enterUpTo: String,
    private val next: String,
) : AmountEntryController {
    private val helper = NumberInputHelper()

    private val _state = MutableStateFlow(
        AmountEntryDelegate.State(currency = CurrencyHolder(Currency(code = "USD", name = "US Dollar", symbol = "\$"))),
    )
    override val state: StateFlow<AmountEntryDelegate.State> = _state.asStateFlow()

    private val _config = MutableStateFlow(configFor(0.0))
    override val config: StateFlow<AmountEntryConfig> = _config.asStateFlow()

    val entered: Double get() = _state.value.enteredAmount

    override fun onNumber(number: Int) {
        helper.onNumber(number)
        publish(backspace = false)
    }

    override fun onDecimal() {
        helper.onDot()
        publish(backspace = false)
    }

    override fun onBackspace() {
        helper.onBackspace()
        publish(backspace = true)
    }

    fun type(text: String) = text.forEach { if (it == '.') onDecimal() else onNumber(it.digitToInt()) }

    private fun publish(backspace: Boolean) {
        _state.update {
            val shown = it.amountAnimatedModel
            it.copy(
                amountAnimatedModel = shown.copy(
                    amountDataLast = shown.amountData,
                    amountData = helper.getFormattedStringForAnimation(includeCommas = true),
                    lastPressedBackspace = backspace,
                ),
            )
        }
        _config.value = configFor(entered)
    }

    private fun configFor(entered: Double): AmountEntryConfig {
        val over = entered > WithdrawV2Fixtures.CEILING
        return AmountEntryConfig(
            hint = if (over) AmountEntryHint.Error(enterUpTo) else AmountEntryHint.Info(enterUpTo),
            canConfirm = entered > 0.0 && !over,
            action = AmountEntryAction(label = AmountEntryLabel.Plain(next)),
        )
    }
}
