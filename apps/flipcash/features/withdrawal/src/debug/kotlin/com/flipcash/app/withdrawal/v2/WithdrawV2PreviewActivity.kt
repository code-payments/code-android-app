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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import com.flipcash.app.tokens.Rational
import com.flipcash.shared.payments.withdrawal.SellPricing
import com.flipcash.shared.payments.withdrawal.WithdrawalFunding
import com.flipcash.shared.payments.withdrawal.WithdrawalFundingInputs
import com.flipcash.shared.payments.withdrawal.WithdrawalHolding
import com.flipcash.shared.payments.withdrawal.WithdrawalPlanner
import com.flipcash.shared.payments.withdrawal.WithdrawalPricing
import com.getcode.manager.BottomBarAction
import com.getcode.manager.BottomBarManager
import com.getcode.opencode.exchange.Exchange
import com.getcode.opencode.model.financial.Currency
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Rate
import com.getcode.opencode.model.transactions.WithdrawalAvailability
import com.getcode.solana.keys.Mint
import com.getcode.solana.keys.PublicKey
import com.getcode.theme.CodeTheme
import com.flipcash.app.theme.FlipcashTheme
import com.getcode.ui.components.bars.BottomBarContainer
import com.getcode.ui.components.bars.rememberBarManager
import com.getcode.ui.components.text.NumberInputHelper
import com.getcode.util.resources.AndroidSettingsHelper
import com.getcode.util.resources.LocalSystemSettings
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

    /** The fee plus one cent: the smallest withdrawal the app takes. */
    const val MINIMUM_MICROS = FEE_MICROS + 10_000L
    const val MINIMUM_TEXT = "\$0.26"
    const val FEE_TEXT = "\$0.25"
    const val AMOUNT_MICROS = 5_000_000L

    /** Long enough for "Checking address…" to show after the model's 300 ms. */
    const val CHECK_MS = 1_500L

    /**
     * The bottom system-bar height, in dp, the breakdown fixtures clear instead of the device's own
     * navigation bar, so one run can stand in a gesture-sized and a 3-button-sized bar. Null takes the real
     * one. A device test sets it and puts it back.
     */
    @Volatile
    var bottomInsetDp: Int? = null
}

/** What the review fixtures stand in for the funding stream with. */
internal object ReviewFixtures {
    const val DOLLARS_ONLY_MICROS = 3_000_000L
    const val MIXED_MICROS = 10_000_000L

    /** Held long enough that a screenshot finds the pill still up. */
    const val HOLD_MS = 3_600_000L

    /** The flat fee at rest: 10.00 withdrawn receives 9.73, the callout's example. */
    const val FEE_REST = 270_000L
    const val FEE_RISE = 200_000L
    const val FEE_DIP = 350_000L
    const val FEE_DROP = 500_000L

    const val TOKEN_A = "fixture-coin-a"
    const val TOKEN_B = "fixture-coin-b"
    const val TOKEN_C = "fixture-coin-c"

    /** The CAD wallet's one token. It has the name the iOS fixture gives it, so the two breakdowns read alike. */
    const val TOKEN_LOCAL = "fixture-coin-jeffy"

    private val USD_RATE = Rational.parse("1")!!
    private val CAD_RATE = Rational.parse("1.4")!!

    /** One USD micro a quark less the 1% house fee: the fixtures state balances in money, off the curve. */
    private object FixturePricing : SellPricing {
        override val supplyQuarks: Long = 1_000_000_000_000
        override val feeBps: Int = 100
        override fun soldUsdMicros(quarks: Long): Long? = quarks.takeIf { it in 0..supplyQuarks }
        override fun netUsdMicros(quarks: Long): Long? = soldUsdMicros(quarks)?.let { it * (10_000 - feeBps) / 10_000 }
    }

    private fun dollars(displayMicros: Long, rate: Rational = USD_RATE): WithdrawalHolding =
        WithdrawalHolding.dollars(WithdrawalPricing.usdMicros(displayMicros, rate))

    private fun token(id: String, displayMicros: Long, rate: Rational = USD_RATE): WithdrawalHolding =
        WithdrawalHolding.token(id, WithdrawalPricing.usdMicros(displayMicros, rate), FixturePricing)!!

    /** What a 54-currency wallet shows when a currency's name is as long as a name can be. */
    fun longName(n: String) = "Fixture Coin With An Extremely Long Currency Name That Cannot Fit On One Line $n"

    fun name(id: String): String = when {
        id == WithdrawalFunding.DOLLARS_ID -> "Dollars"
        id == TOKEN_A -> "Fixture Coin A"
        id == TOKEN_B -> "Fixture Coin B"
        id == TOKEN_C -> "Fixture Coin C"
        id == TOKEN_LOCAL -> "Jeffy"
        id.startsWith("tok-") -> "Fixture Coin ${id.removePrefix("tok-")}"
        id.startsWith("long-") -> longName(id.removePrefix("long-"))
        else -> id
    }

    /** Dollars 4.00 and three other balances: 10.00 is mixed, 3.00 is Dollars-only. */
    fun inputs(flat: Long = FEE_REST) = WithdrawalFundingInputs(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        flatFeeMicros = flat,
        balances = listOf(
            dollars(4_000_000),
            token(TOKEN_C, 20_000_000),
            token(TOKEN_A, 3_000_000),
            token(TOKEN_B, 4_500_000),
        ),
        usdRate = USD_RATE,
    )

    /** The CAD review's amount: CA$300 draws on Dollars and the token, so it is mixed. */
    const val LOCAL_AMOUNT_MICROS = 300_000_000L

    /** The flat fee at the resting CAD rate: US$0.50 shown in CA$ and rounded half up to the cent. */
    const val LOCAL_FEE_MICROS = 700_000L

    /** The flat fee, stated once in USD: the CAD fixtures convert it at each rate, as the app does. */
    private const val LOCAL_FLAT_FEE_USD_MICROS = 500_000L

    /** Dollars in the CAD wallet: US$200.00. */
    private const val LOCAL_DOLLARS_USD_MICROS = 200_000_000L

    /** The token in the CAD wallet: US$54.65, so CA$300 at 1.40 takes about CA$20 of it. */
    private const val LOCAL_TOKEN_USD_MICROS = 54_650_000L

    /** The rates the CAD review moves through: at rest, the quote rising (3.5b) and the quote falling (3.5c). */
    val CAD_REST = CAD_RATE
    val CAD_RISE: Rational = Rational.parse("1.39")!!
    val CAD_DROP: Rational = Rational.parse("1.43")!!

    /** CA$0.50: under the CA$0.70 fee, so the address step's "fee covers amount" tray opens. */
    const val LOCAL_FEE_COVERED_MICROS = 500_000L

    /**
     * The CAD wallet at [rate]: US$200.00 of Dollars and US$54.65 of a token, with a US$0.50 flat fee shown in
     * CA$ at [rate]. Nothing here is a typed-in total: the fee, the conversion fees and the receive come from the
     * real planner.
     */
    fun localInputs(rate: Rational = CAD_REST): WithdrawalFundingInputs {
        val unit = WithdrawalPlanner.minorUnitMicros(2)
        val fee = WithdrawalPricing.displayMicros(LOCAL_FLAT_FEE_USD_MICROS, rate)
        return WithdrawalFundingInputs(
            currency = CurrencyCode.CAD,
            minorDigits = 2,
            flatFeeMicros = (fee + unit / 2) / unit * unit,
            balances = listOf(
                WithdrawalHolding.dollars(LOCAL_DOLLARS_USD_MICROS),
                WithdrawalHolding.token(TOKEN_LOCAL, LOCAL_TOKEN_USD_MICROS, FixturePricing)!!,
            ),
            usdRate = rate,
            flatFeeUsdMicros = LOCAL_FLAT_FEE_USD_MICROS,
        )
    }

    /** Dollars 1.00 and 54 balances: the breakdown at the ceiling lists all 55 and scrolls. */
    fun manyInputs(long: Boolean = false): WithdrawalFundingInputs {
        val prefix = if (long) "long-" else "tok-"
        return WithdrawalFundingInputs(
            currency = CurrencyCode.USD,
            minorDigits = 2,
            flatFeeMicros = FEE_REST,
            balances = listOf(dollars(1_000_000)) +
                (1..54).map { token("$prefix%02d".format(it), 2_000_000L + it * 10_000L) },
            usdRate = USD_RATE,
        )
    }

    /** Every row of the 54-currency wallet withdrawn at the ceiling. */
    fun manyRows(): List<BreakdownRow> {
        val inputs = manyInputs()
        return WithdrawBreakdown.rows(inputs.shownLegs(inputs.plan(inputs.ceilingMicros())), nameOf = ::name)
    }

    /** A little under the ceiling, so the last row is a partial one: "used of balance" beside a long name. */
    fun longRows(): List<BreakdownRow> {
        val inputs = manyInputs(long = true)
        return WithdrawBreakdown.rows(inputs.shownLegs(inputs.plan(inputs.ceilingMicros() - 1_230_000L)), nameOf = ::name)
    }

    /**
     * The CAD amount step's wallet: Dollars worth CA$254.1099 and the CA$0.70 flat fee. The ceiling floors
     * to the spec's A6 example, "Enter up to CA$254.10", and the minimum is CA$0.71.
     */
    fun localAmountInputs() = WithdrawalFundingInputs(
        currency = CurrencyCode.CAD,
        minorDigits = 2,
        flatFeeMicros = LOCAL_FEE_MICROS,
        balances = listOf(dollars(254_109_900, CAD_RATE)),
        usdRate = CAD_RATE,
    )

    /** The hint the real model writes for [localAmountInputs]' ceiling, from the same helpers. */
    fun localCeilingText(): String {
        val i = localAmountInputs()
        return WithdrawReviewCopy.money(WithdrawalPlanner.displayCeilingMicros(i.ceilingMicros(), i.minorDigits), i.currency)
    }

    /** What the real model writes for [localAmountInputs]' minimum: the fee plus one cent. */
    fun localMinimumText(): String {
        val i = localAmountInputs()
        return WithdrawReviewCopy.money(WithdrawalPlanner.minimumMicros(i.flatFeeMicros, i.minorDigits), i.currency)
    }
}

/** What a review fixture does after it opens. */
internal enum class ReviewScript {
    /** Nothing: the review at rest. */
    Rest,

    /** The funding changes once and the quote stays refreshing: 3.5. */
    Refreshing,

    /** The funding rises once and "Updated" stays up: 3.5b. */
    Updated,

    /** The funding drops once: 3.5c. */
    Dropped,

    /** Taps on the screen change the funding and everything runs at its real pace. */
    Live,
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
    val script: ReviewScript? = null,
) {
    Amount("Fixture: amount", "amount"),
    AmountLocal("Fixture: amount, local currency", "amount-local"),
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
    AddressFeeCoversAmountLocal(
        "Fixture: address, fee covers amount, local currency",
        "address-fee-local",
        clip = WithdrawV2Fixtures.VALID,
        pasted = true,
        amountMicros = ReviewFixtures.LOCAL_FEE_COVERED_MICROS,
    ),
    ReviewDollars(
        "Fixture: review, Dollars only",
        "review-dollars",
        amountMicros = ReviewFixtures.DOLLARS_ONLY_MICROS,
        script = ReviewScript.Rest,
    ),
    ReviewMixed(
        "Fixture: review, mixed",
        "review-mixed",
        amountMicros = ReviewFixtures.MIXED_MICROS,
        script = ReviewScript.Rest,
    ),
    ReviewLocalCurrency(
        "Fixture: review, local currency",
        "review-local",
        amountMicros = ReviewFixtures.LOCAL_AMOUNT_MICROS,
        script = ReviewScript.Rest,
    ),
    ReviewLocalRefreshing(
        "Fixture: review, local currency, updating quote",
        "review-local-refreshing",
        amountMicros = ReviewFixtures.LOCAL_AMOUNT_MICROS,
        script = ReviewScript.Refreshing,
    ),
    ReviewLocalUpdated(
        "Fixture: review, local currency, quote updated",
        "review-local-updated",
        amountMicros = ReviewFixtures.LOCAL_AMOUNT_MICROS,
        script = ReviewScript.Updated,
    ),
    ReviewLocalDropped(
        "Fixture: review, local currency, receive amount changed",
        "review-local-dropped",
        amountMicros = ReviewFixtures.LOCAL_AMOUNT_MICROS,
        script = ReviewScript.Dropped,
    ),
    ReviewRefreshing(
        "Fixture: review, updating quote",
        "review-refreshing",
        amountMicros = ReviewFixtures.MIXED_MICROS,
        script = ReviewScript.Refreshing,
    ),
    ReviewUpdated(
        "Fixture: review, quote updated",
        "review-updated",
        amountMicros = ReviewFixtures.MIXED_MICROS,
        script = ReviewScript.Updated,
    ),
    ReviewDropped(
        "Fixture: review, receive amount changed",
        "review-dropped",
        amountMicros = ReviewFixtures.MIXED_MICROS,
        script = ReviewScript.Dropped,
    ),
    ReviewLive(
        "Fixture: review, live quote",
        "review-live",
        amountMicros = ReviewFixtures.MIXED_MICROS,
        script = ReviewScript.Live,
    ),
    BreakdownMixed("Fixture: breakdown", "breakdown", amountMicros = ReviewFixtures.MIXED_MICROS),
    BreakdownMany("Fixture: breakdown, 54 currencies", "breakdown-many"),
    BreakdownLong("Fixture: breakdown, long names", "breakdown-long"),
    ;

    /** Runs in CAD: the amount step on the real model, and the address step's fee in CAD. */
    val isLocal: Boolean get() = key.endsWith("-local") && !isReview

    val isAmount: Boolean get() = key.startsWith("amount")
    val isReview: Boolean get() = script != null

    /** A review that runs in CAD, on the wallet and address the iOS sandbox uses. */
    val isLocalReview: Boolean get() = isReview && key.startsWith("review-local")
    val isBreakdown: Boolean get() = key.startsWith("breakdown")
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
            // The app provides the system settings in MainActivity; without them Reduce Motion reads as off.
            CompositionLocalProvider(LocalSystemSettings provides AndroidSettingsHelper(this)) {
                WithdrawV2PreviewTheme {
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
}

/**
 * The theme the app wraps every screen in, so the preview shows the production colours. The generic
 * Code `DesignSystem` is purple-tinted and made the preview differ from the app and from iOS.
 */
@Composable
internal fun WithdrawV2PreviewTheme(content: @Composable () -> Unit) {
    FlipcashTheme(darkTheme = true, content = content)
}

private sealed interface FixtureScreen {
    data object Picker : FixtureScreen
    data class Show(val fixture: WithdrawV2Fixture, val amountMicros: Long = fixture.amountMicros) : FixtureScreen
    data class Review(val address: String, val amountMicros: Long, val fixture: WithdrawV2Fixture) : FixtureScreen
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

        is FixtureScreen.Show -> if (current.fixture.isReview) {
            ReviewFixture(
                fixture = current.fixture,
                address = if (current.fixture.isLocalReview) WithdrawV2Fixtures.TOKEN_ACCOUNT else WithdrawV2Fixtures.VALID,
                amountMicros = current.amountMicros,
                onBack = toPicker,
            )
        } else if (current.fixture.isBreakdown) {
            BreakdownFixture(current.fixture, onBack = toPicker)
        } else if (current.fixture.isAmount) {
            val onAddress = { micros: Long ->
                screen = FixtureScreen.Show(WithdrawV2Fixture.AddressEmpty, micros)
            }
            if (current.fixture.isLocal) {
                LocalAmountFixture(onBack = toPicker, onAddress = onAddress)
            } else {
                AmountFixture(fixture = current.fixture, onBack = toPicker, onAddress = onAddress)
            }
        } else {
            AddressFixture(
                fixture = current.fixture,
                amountMicros = current.amountMicros,
                onBack = toPicker,
                onChangeAmount = {
                    screen = FixtureScreen.Show(
                        if (current.fixture.isLocal) WithdrawV2Fixture.AmountLocal else WithdrawV2Fixture.Amount,
                    )
                },
                onReview = { address ->
                    screen = FixtureScreen.Review(address, current.amountMicros, WithdrawV2Fixture.ReviewMixed)
                },
            )
        }

        // Back from the review is the address step, with the address kept (3.1).
        is FixtureScreen.Review -> ReviewFixture(
            fixture = current.fixture,
            address = current.address,
            amountMicros = current.amountMicros,
            onBack = { screen = FixtureScreen.Show(WithdrawV2Fixture.AddressValid, current.amountMicros) },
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
            minimum = resources.getString(R.string.withdrawV2_amount_minimum, WithdrawV2Fixtures.MINIMUM_TEXT),
            next = resources.getString(R.string.withdrawV2_amount_next),
        ).also { it.type(fixture.typed) }
    }
    WithdrawAmountContent(
        controller = controller,
        onBack = onBack,
        onNext = {
            val micros = (controller.entered * 1_000_000).roundToLong()
            // The minimum is the fee plus one cent; under it the app explains with this tray.
            if (micros < WithdrawV2Fixtures.MINIMUM_MICROS) showTooSmallTray(resources) else onAddress(micros)
        },
    )
}

/**
 * The amount step in CAD on the real [WithdrawAmountModel] and [AmountEntryDelegate], so the prefix, the
 * hint, the minimum and the too-small tray are the production ones. Only the exchange and the funding
 * are stood in for. CAD carries the bare "$" the exchange gives it, which is what A6 is about.
 */
@Composable
private fun LocalAmountFixture(onBack: () -> Unit, onAddress: (Long) -> Unit) {
    val resources = LocalContext.current.resources
    val scope = rememberCoroutineScope()
    val model = remember {
        WithdrawAmountModel(
            scope = scope,
            exchange = FixtureExchange(CurrencyCode.CAD, "Canadian Dollar", perUsd = 1.4),
            funding = flowOf(ReviewFixtures.localAmountInputs()),
            copy = AmountCopy(
                next = resources.getString(R.string.withdrawV2_amount_next),
                enterUpTo = { resources.getString(R.string.withdrawV2_amount_enterUpTo, it) },
                minimum = { resources.getString(R.string.withdrawV2_amount_minimum, it) },
            ),
        )
    }
    LaunchedEffect(model) {
        model.effects.collect { effect ->
            when (effect) {
                AmountEffect.TooSmall -> showTooSmallTray(resources)
                is AmountEffect.Review -> onAddress(effect.amountMicros)
            }
        }
    }
    WithdrawAmountContent(controller = model.delegate, onBack = onBack, onNext = model::onNext)
}

/** An exchange with one currency and a "$" for its symbol, as the app's has for CAD. */
private class FixtureExchange(code: CurrencyCode, name: String, perUsd: Double) : Exchange {
    private val currency = Currency(code = code.name, name = name, symbol = "\$", rate = perUsd)
    private val rate = Rate(perUsd, code)
    private val usd = Rate(1.0, CurrencyCode.USD)

    override val preferredRate: Rate = rate
    override fun observePreferredRate(): Flow<Rate> = flowOf(rate)
    override suspend fun setPreferredCurrency(currencyCode: CurrencyCode) = Unit
    override fun updateUserMints(mints: List<Mint>) = Unit
    override fun rates(): Map<CurrencyCode, Rate> = mapOf(rate.currency to rate, CurrencyCode.USD to usd)
    override fun observeRates(): Flow<Map<CurrencyCode, Rate>> = flowOf(rates())
    override suspend fun getCurrenciesWithRates(rates: Map<CurrencyCode, Rate>): List<Currency> = listOf(currency)
    override fun getCurrency(code: String): Currency? = currency.takeIf { it.code == code }
    override fun getCurrencyWithRate(code: String, rate: Double): Currency? = getCurrency(code)
    override fun getFlagByCurrency(currencyCode: String?): Int? = null
    override fun getFlag(countryCode: String): Int? = null
    override fun rateFor(currencyCode: CurrencyCode): Rate? = rates()[currencyCode]
    override fun rateForUsd(): Rate = usd
    override fun rateToUsd(from: CurrencyCode): Rate? = rates()[from]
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
    val flatFee = if (fixture.isLocal) ReviewFixtures.LOCAL_FEE_MICROS else WithdrawV2Fixtures.FEE_MICROS
    val currencyCode = if (fixture.isLocal) CurrencyCode.CAD else CurrencyCode.USD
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
            flatFeeMicros = flatFee,
        ).also { if (fixture.pasted) it.onPaste() }
    }
    val state by model.state.collectAsStateWithLifecycle()
    val field = remember(model) { TextFieldState() }

    LaunchedEffect(model) {
        model.effects.collect { effect ->
            when (effect) {
                is AddressEffect.Proceed -> onReview(effect.address)
                // The production tray, so the fee and the amount are named as the app names them.
                AddressEffect.FeeCoversAmount -> showFeeCoversAmountTray(
                    string = { id, args -> context.resources.getString(id, *args) },
                    result = WithdrawAmountResult(amountMicros, currencyCode.name, flatFee),
                    onChange = onChangeAmount,
                )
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

/**
 * The review, the breakdown it opens and the conversion-fees tray, on [WithdrawReviewModel] with a funding
 * stream this host drives. The swipe commits nowhere: D1 has no submit.
 */
@Composable
private fun ReviewFixture(
    fixture: WithdrawV2Fixture,
    address: String,
    amountMicros: Long,
    onBack: () -> Unit,
) {
    val resources = LocalContext.current.resources
    val scope = rememberCoroutineScope()
    val script = fixture.script ?: ReviewScript.Rest
    val feed = remember(fixture, amountMicros) { MutableSharedFlow<WithdrawalFundingInputs?>() }
    val model = remember(fixture, amountMicros, address) {
        WithdrawReviewModel(
            scope = scope,
            address = address,
            amountMicros = amountMicros,
            initial = if (fixture.isLocalReview) {
                ReviewFixtures.localInputs()
            } else {
                ReviewFixtures.inputs()
            },
            funding = feed,
            refreshMillis = if (script == ReviewScript.Refreshing) {
                ReviewFixtures.HOLD_MS
            } else {
                WithdrawReviewModel.DEFAULT_REFRESH_MILLIS
            },
            pillMillis = if (script == ReviewScript.Updated) {
                ReviewFixtures.HOLD_MS
            } else {
                WithdrawReviewModel.UPDATED_PILL_MILLIS
            },
        )
    }
    val state by model.state.collectAsStateWithLifecycle()
    var showBreakdown by remember(model) { mutableStateOf(false) }

    LaunchedEffect(model) {
        delay(400)
        when (script) {
            ReviewScript.Refreshing, ReviewScript.Updated -> feed.emit(
                if (fixture.isLocalReview) {
                    ReviewFixtures.localInputs(ReviewFixtures.CAD_RISE)
                } else {
                    ReviewFixtures.inputs(ReviewFixtures.FEE_RISE)
                },
            )
            ReviewScript.Dropped -> feed.emit(
                if (fixture.isLocalReview) {
                    ReviewFixtures.localInputs(ReviewFixtures.CAD_DROP)
                } else {
                    ReviewFixtures.inputs(ReviewFixtures.FEE_DROP)
                },
            )
            ReviewScript.Rest, ReviewScript.Live -> Unit
        }
    }

    BackHandler(enabled = showBreakdown) { showBreakdown = false }
    if (showBreakdown) {
        WithdrawBreakdownContent(
            rows = WithdrawBreakdown.rows(state.legs, nameOf = ReviewFixtures::name),
            totalMicros = state.amountMicros,
            currencyCode = state.currency,
            onBack = { showBreakdown = false },
        )
        return
    }
    Box(modifier = Modifier.fillMaxSize()) {
        WithdrawReviewContent(
            state = state,
            onConfirm = { generation -> model.onConfirm(generation) },
            onAccept = model::onAccept,
            onShowBreakdown = { showBreakdown = true },
            onShowFeesInfo = { showConversionFeesTray(resources, state.conversionRateBps) },
            onBack = onBack,
        )
        if (script == ReviewScript.Live) {
            Column(modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 190.dp, start = 16.dp)) {
                listOf(
                    "Fixture: fee rises" to ReviewFixtures.FEE_RISE,
                    "Fixture: fee dips" to ReviewFixtures.FEE_DIP,
                    "Fixture: fee drops" to ReviewFixtures.FEE_DROP,
                    "Fixture: fee resets" to ReviewFixtures.FEE_REST,
                ).forEach { (label, fee) ->
                    Text(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .clickable { scope.launch { feed.emit(ReviewFixtures.inputs(fee)) } }
                            .wrapContentHeight(),
                        text = label,
                        style = CodeTheme.typography.caption,
                        color = CodeTheme.colors.textSecondary,
                    )
                }
            }
        }
    }
}

/** 3.7 on its own: the mixed plan's rows, all 55 rows at the ceiling, or 55 long-named rows. */
@Composable
private fun BreakdownFixture(fixture: WithdrawV2Fixture, onBack: () -> Unit) {
    val rows = remember(fixture) {
        when (fixture) {
            WithdrawV2Fixture.BreakdownLong -> ReviewFixtures.longRows()
            WithdrawV2Fixture.BreakdownMany -> ReviewFixtures.manyRows()
            else -> {
                val inputs = ReviewFixtures.inputs()
                WithdrawBreakdown.rows(inputs.shownLegs(inputs.plan(fixture.amountMicros)), nameOf = ReviewFixtures::name)
            }
        }
    }
    val bottom = WithdrawV2Fixtures.bottomInsetDp
    WithdrawBreakdownContent(
        rows = rows,
        totalMicros = fixture.amountMicros,
        currencyCode = CurrencyCode.USD,
        onBack = onBack,
        bottomInsets = if (bottom != null) WindowInsets(bottom = bottom.dp) else WindowInsets.navigationBars,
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
    private val minimum: String,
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
        // Under the minimum the hint turns to an error but "Next" stays on; the tray explains.
        val belowMinimum = entered > 0.0 && (entered * 1_000_000).roundToLong() < WithdrawV2Fixtures.MINIMUM_MICROS
        return AmountEntryConfig(
            hint = when {
                over -> AmountEntryHint.Error(enterUpTo)
                belowMinimum -> AmountEntryHint.Error(minimum)
                else -> AmountEntryHint.Info(enterUpTo)
            },
            canConfirm = entered > 0.0 && !over,
            action = AmountEntryAction(label = AmountEntryLabel.Plain(next)),
        )
    }
}
