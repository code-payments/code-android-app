package com.flipcash.app.messenger.internal.request

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.flipcash.app.core.ui.TokenIcon
import com.flipcash.app.core.ui.inDisplayCurrency
import com.flipcash.features.messenger.R
import com.flipcash.services.models.chat.ChatMember
import com.getcode.opencode.model.core.ID
import com.getcode.opencode.model.financial.Fiat
import com.getcode.theme.CodeTheme
import com.getcode.theme.SwipeMetrics
import com.getcode.theme.DurationBounce
import com.getcode.ui.components.FlipcashIcon
import com.getcode.util.resources.icons.CentralIcon
import com.getcode.ui.components.tray.TrayAction
import com.getcode.ui.components.tray.TrayFlow
import com.getcode.ui.components.tray.TrayOptionRow
import com.getcode.ui.components.tray.TrayPage
import com.getcode.ui.components.tray.TrayStack
import com.getcode.ui.components.tray.rememberTrayFlow
import com.getcode.ui.core.rememberAnimationScale
import com.getcode.navigation.scenes.InWindowTraySheet
import com.getcode.navigation.scenes.rememberInWindowSheetState
import com.getcode.util.resources.ResourceHelper
import com.google.pay.button.ButtonTheme
import com.google.pay.button.ButtonType
import com.google.pay.button.PayButton
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal const val PAY_TRAY_SWIPE_TAG = "pay-tray-swipe"
internal const val PAY_TRAY_PILL_TAG = "pay-tray-pill"
internal const val PAY_TRAY_FUNDING_LINE_TAG = "pay-tray-funding-line"
internal const val PAY_TRAY_PAY_BUTTON_TAG = "pay-tray-pay-button"
internal const val PAY_TRAY_RING_TAG = "pay-tray-ring"

/** Google Pay's card methods, for the button's look only: the sheet it fronts is Coinbase's. */
private const val GooglePayAllowedMethods =
    """[{"type":"CARD","parameters":{"allowedAuthMethods":["PAN_ONLY","CRYPTOGRAM_3DS"],"allowedCardNetworks":["VISA","MASTERCARD"]}}]"""

/** Google's own Pay button, plain and dark at 56dp. Its press is the Coinbase top-up (D4=A). */
@Composable
internal fun GooglePayTrayButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    PayButton(
        onClick = onClick,
        allowedPaymentMethods = GooglePayAllowedMethods,
        modifier = modifier.fillMaxWidth().height(56.dp),
        theme = ButtonTheme.Dark,
        type = ButtonType.Plain,
        enabled = enabled,
    )
}

/**
 * The one Pay tray (spec R11–R23), for a collection in a group or a DM request: drawn while
 * [pay] is open in the tray, and held on its last frame while it slides down. Every next step is a
 * page of this tray; nothing opens over it. Mirrors iOS `PaymentRequestPayTrayView`.
 *
 * @param onSwipe the swipe: true when the payment started, false when it was refused before it ran.
 * @param onPaid runs once, as a payment shows Paid.
 * @param payButton the slot's platform pay button, replaced in tests.
 */
@Composable
internal fun PaymentRequestPayTraySheet(
    pay: RequestPayFlow.State,
    members: Map<ID, ChatMember>,
    funding: PaymentRequestPayFunding?,
    details: PaymentDetailsUi?,
    resources: ResourceHelper,
    onSwipe: () -> Boolean,
    onAddAndPay: () -> Unit,
    onPickCurrency: (String) -> Unit,
    onTryAgain: () -> Unit,
    onDepositUsdc: () -> Unit,
    onPayAnotherWay: (recipientName: String) -> Unit,
    onDismiss: () -> Unit,
    onPaid: () -> Unit = {},
    payButton: @Composable (onClick: () -> Unit, enabled: Boolean, modifier: Modifier) -> Unit =
        { onClick, enabled, modifier -> GooglePayTrayButton(onClick, enabled, modifier) },
) {
    val visible = pay.open && pay.tray
    val held = remember { HeldTrayFrame() }
    // Bumped once a closed tray has slid down: the next open gets a sheet and a path of its own.
    var trays by remember { mutableIntStateOf(0) }
    val frame = if (visible) {
        PayTrayFrame(pay, members, funding, details)
    } else {
        held.frame ?: return
    }
    if (visible) SideEffect { held.frame = frame }
    key(trays) {
        PayTrayFrameSheet(
            frame = frame,
            closing = !visible,
            resources = resources,
            onSwipe = onSwipe,
            onAddAndPay = onAddAndPay,
            onPickCurrency = onPickCurrency,
            onTryAgain = onTryAgain,
            onDepositUsdc = onDepositUsdc,
            onPayAnotherWay = onPayAnotherWay,
            onDismiss = onDismiss,
            onPaid = onPaid,
            payButton = payButton,
            onHidden = {
                held.frame = null
                trays++
            },
        )
    }
}

/** What the tray draws, as of its last composition open. */
private data class PayTrayFrame(
    val pay: RequestPayFlow.State,
    val members: Map<ID, ChatMember>,
    val funding: PaymentRequestPayFunding?,
    val details: PaymentDetailsUi?,
)

/** The frame a closed tray slides down on. Not observed: set after each open composition. */
private class HeldTrayFrame {
    var frame: PayTrayFrame? = null
}

@Composable
private fun PayTrayFrameSheet(
    frame: PayTrayFrame,
    closing: Boolean,
    resources: ResourceHelper,
    onSwipe: () -> Boolean,
    onAddAndPay: () -> Unit,
    onPickCurrency: (String) -> Unit,
    onTryAgain: () -> Unit,
    onDepositUsdc: () -> Unit,
    onPayAnotherWay: (String) -> Unit,
    onDismiss: () -> Unit,
    onPaid: () -> Unit,
    payButton: @Composable (onClick: () -> Unit, enabled: Boolean, modifier: Modifier) -> Unit,
    onHidden: () -> Unit,
) {
    val pay = frame.pay
    // The ring is the payment itself (D4/R15/R18): not Google Pay opening, only a charge that landed
    // or a payment that started. The tray stays locked from Google Pay's open all the same.
    val target = payTrayPhase(
        isPaid = pay.progress.success,
        isRunning = pay.finishing,
        topUpStillOnItsWay = pay.topUpPending,
        topUpSafe = pay.topUpSafe,
        // Dollars is the one balance a top-up lands in, so the Retry title still reads whole
        // when the funding plan is gone.
        dollarsName = frame.funding?.dollarsName ?: resources.getString(R.string.displayName_dollars),
    )
    // Keep the ring and its lock until the failure shake has finished. Restoring a tray
    // already on Retry must not replay either the movement or the haptic.
    val reduced = rememberAnimationScale().value == 0f
    var heard by remember { mutableStateOf(target) }
    val shake = remember { Animatable(0f) }
    val retry = target is PaymentRequestPayTrayPage.Retry
    val shaking = retry && heard !is PaymentRequestPayTrayPage.Retry && !reduced
    val shown = if (shaking) PaymentRequestPayTrayPage.Finishing else target
    val locked = shown?.holdsTray == true || pay.progress.loading
    val currentHolds by rememberUpdatedState(locked)
    val sheet = rememberInWindowSheetState(isLocked = { currentHolds })
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnHidden by rememberUpdatedState(onHidden)

    // The flow closed the tray (paid, a deposit, the request gone): slide down, then let it go.
    LaunchedEffect(closing) {
        if (!closing) return@LaunchedEffect
        try {
            sheet.hide()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
        }
        currentOnHidden()
    }

    val creator = frame.members[pay.creator]
    val payee = firstName(memberName(creator, resources.getString(R.string.title_unnamedUser)))

    // The success haptic as the ring lands on Paid (R19), the failure haptic as the Retry page
    // takes over (R21), as iOS fires them from the tray view on the same two pages.
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(retry, target == PaymentRequestPayTrayPage.Paid) {
        payTrayHaptic(heard, target)?.let(haptics::performHapticFeedback)
        if (shaking) {
            shake.snapTo(0f)
            shake.animateTo(1f, tween(SwipeMetrics.ShakeDurationMillis, easing = LinearEasing))
        }
        heard = target
    }

    // TalkBack hears "Paying Sam" as the ring starts, then "Paid. Payment sent."
    val view = LocalView.current
    LaunchedEffect(shown) {
        shown?.announcement(payee, resources)?.let(view::announceForAccessibility)
    }
    val currentOnPaid by rememberUpdatedState(onPaid)
    LaunchedEffect(shown == PaymentRequestPayTrayPage.Paid) {
        if (shown == PaymentRequestPayTrayPage.Paid) currentOnPaid()
    }

    InWindowTraySheet(
        state = sheet,
        // The sheet settled down by a drag, the scrim or the X; the flow ignores it mid-payment.
        onDismissRequest = { if (!closing) currentOnDismiss() },
        dismissOnScrimTap = !locked,
        gesturesEnabled = !locked,
    ) {
        val flow = rememberTrayFlow<PaymentRequestPayTrayPage>(PaymentRequestPayTrayPage.Pay)
        // A page the payment puts up stands at the root: no back arrow over "Paying Sam".
        LaunchedEffect(shown != null) {
            if (shown != null) while (flow.canGoBack) flow.back()
        }
        PayTrayContent(
            flow = flow,
            shown = shown ?: flow.current,
            ringModifier = if (!shaking) Modifier else Modifier.graphicsLayer {
                val p = shake.value
                translationX = SwipeMetrics.ShakeDistance.toPx() *
                    sin(p * SwipeMetrics.ShakeCount * 2f * PI.toFloat()) * (1f - p)
            },
            pay = pay,
            payee = payee,
            creator = creator,
            funding = frame.funding,
            details = frame.details,
            resources = resources,
            onClose = if (locked) null else ({ sheet.dismiss() }),
            onSwipe = onSwipe,
            onAddAndPay = onAddAndPay,
            onPickCurrency = onPickCurrency,
            onTryAgain = onTryAgain,
            onDepositUsdc = onDepositUsdc,
            onPayAnotherWay = { onPayAnotherWay(payee) },
            payButton = payButton,
        )
    }
}

/** The tray's card: its pages and their actions, all read from [shown] rather than the path's step. */
@Composable
internal fun PayTrayContent(
    flow: TrayFlow<PaymentRequestPayTrayPage>,
    shown: PaymentRequestPayTrayPage,
    ringModifier: Modifier = Modifier,
    pay: RequestPayFlow.State,
    payee: String,
    creator: ChatMember?,
    funding: PaymentRequestPayFunding?,
    details: PaymentDetailsUi?,
    resources: ResourceHelper,
    onClose: (() -> Unit)?,
    onSwipe: () -> Boolean,
    onAddAndPay: () -> Unit,
    onPickCurrency: (String) -> Unit,
    onTryAgain: () -> Unit,
    onDepositUsdc: () -> Unit,
    onPayAnotherWay: () -> Unit,
    payButton: @Composable (onClick: () -> Unit, enabled: Boolean, modifier: Modifier) -> Unit,
) {
    // "$90.00", in the currency's minor digits, for a collection and a DM alike (R31, D11).
    val amount = pay.amount?.inDisplayCurrency()?.trayAmountText().orEmpty()
    val content = payTrayContent(
        payee = payee,
        amount = amount,
        title = pay.title,
        funding = funding,
        offersRail = pay.offersRail,
        isOverLimit = pay.overLimit,
        resources = resources,
    )
    val swipe = TrayAction.swipe(
        title = resources.getString(R.string.action_swipeToPay),
        testTag = PAY_TRAY_SWIPE_TAG,
        accessibilityLabel = funding?.swipeLabel(payee, resources),
        action = traySwipeAction(onSwipe),
    )
    val tryAgain = TrayAction(title = resources.getString(R.string.action_tryAgain), onClick = onTryAgain)
    TrayStack(
        flow = flow,
        onClose = onClose,
        headerTitle = {
            if (shown == PaymentRequestPayTrayPage.PaymentDetails) {
                resources.getString(R.string.title_paymentDetails)
            } else {
                null
            }
        },
        actions = {
            when (shown) {
                PaymentRequestPayTrayPage.Pay -> when (content.slot) {
                    PaymentRequestPayTraySlot.SwipeToPay -> listOf(swipe)
                    PaymentRequestPayTraySlot.PayButton -> emptyList()
                    PaymentRequestPayTraySlot.AddMoney -> listOf(
                        TrayAction(title = resources.getString(R.string.title_payTrayAddMoney)) {
                            flow.push(PaymentRequestPayTrayPage.AddMoney)
                        },
                    )
                    // As on iOS: over the limit with nowhere to message, the note stands alone.
                    PaymentRequestPayTraySlot.PayAnotherWay -> if (pay.offersAnotherWay) {
                        listOf(
                            TrayAction(
                                title = resources.getString(R.string.action_payTrayAnotherWay, payee),
                                onClick = onPayAnotherWay,
                            ),
                        )
                    } else {
                        emptyList()
                    }
                    PaymentRequestPayTraySlot.TryAgain -> listOf(tryAgain)
                }
                is PaymentRequestPayTrayPage.Retry -> listOf(swipe)
                is PaymentRequestPayTrayPage.TopUpPending -> listOf(tryAgain)
                else -> emptyList()
            }
        },
    ) {
        when (val page = shown) {
            PaymentRequestPayTrayPage.Pay -> PayPage(
                content = content,
                funding = funding,
                payee = payee,
                resources = resources,
                adding = pay.progress.loading,
                onOpenDetails = { flow.push(PaymentRequestPayTrayPage.PaymentDetails) },
                onPickCurrency = onPickCurrency,
                onAddAndPay = onAddAndPay,
                payButton = payButton,
            )
            PaymentRequestPayTrayPage.PaymentDetails -> TrayPage(title = null) {
                // Up to 29 currencies are more than a tray holds, so the page scrolls (iOS: ScrollView).
                details?.let {
                    PaymentDetailsRows(
                        details = it,
                        modifier = Modifier
                            .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.6f)
                            .verticalScroll(rememberScrollState()),
                        payHeading = resources.getString(R.string.subtitle_payTrayGets, payee),
                        footer = funding?.minimumFooter(
                            rail = resources.getString(R.string.label_topUpSourceGooglePay),
                            resources = resources,
                        ),
                    )
                }
            }
            PaymentRequestPayTrayPage.AddMoney -> TrayPage(
                title = resources.getString(R.string.title_payTrayAddMoney),
                message = funding?.needMore(payee, resources),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AddMoneyRow(
                        title = resources.getString(R.string.action_depositUsdc),
                        subtitle = resources.getString(R.string.label_depositUsdcRowSubtitle),
                        icon = CentralIcon.arrowDown,
                        onClick = onDepositUsdc,
                    )
                    if (pay.offersAnotherWay) {
                        AddMoneyRow(
                            title = resources.getString(R.string.action_payTrayAnotherWay, payee),
                            subtitle = resources.getString(R.string.label_payTrayAnotherWaySubtitle, payee),
                            icon = CentralIcon.chatBubbles,
                            onClick = onPayAnotherWay,
                        )
                    }
                }
            }
            PaymentRequestPayTrayPage.Finishing -> TrayPage(
                title = resources.getString(R.string.title_payTrayPaying, payee),
                message = resources.getString(R.string.subtitle_payTrayPaying),
            ) { Box(ringModifier) { PayRing(creator = creator, paid = false) } }
            PaymentRequestPayTrayPage.Paid -> TrayPage(
                title = resources.getString(R.string.title_payTrayPaid),
                message = resources.getString(R.string.subtitle_payTrayPaid),
            ) { PayRing(creator = creator, paid = true) }
            is PaymentRequestPayTrayPage.TopUpPending -> TrayPage(
                title = resources.getString(R.string.title_payTrayTopUpPending, page.topUp),
                message = resources.getString(R.string.subtitle_payTrayTopUpPending),
            )
            is PaymentRequestPayTrayPage.Retry -> TrayPage(
                title = resources.getString(R.string.title_payTrayRetry, page.topUp, page.currencyName),
                message = resources.getString(R.string.subtitle_payTrayRetry, payee),
            )
        }
    }
}

/** The tray's amount, already in the viewer's currency, in its minor digits: "$90.00", never "$90". */
internal fun Fiat.trayAmountText(): String = formatted(Fiat.FormattingRule.None)

/**
 * The swipe's action. Refused before it ran (a gate, today's limit): it throws, so the thumb slides
 * back and the tray says why. Started: it returns, because the flow's state (finishing, from the
 * swipe's first frame) already swaps the page for the ring and the swipe leaves with the bar. It
 * never waits: [com.getcode.ui.components.SwipeCommit] runs the action uncancellably, so a wait
 * would outlive the swipe.
 */
internal fun traySwipeAction(onSwipe: () -> Boolean): suspend () -> Unit = {
    if (!onSwipe()) throw PayTrayNotStarted()
}

/** The swipe was refused before it ran; the thumb returns to rest without a cross. */
internal class PayTrayNotStarted : IllegalStateException("payment not started")

/** "Pay Sam": the amount and note beside the pill, the funding line, and the platform pay button. */
@Composable
private fun PayPage(
    content: PaymentRequestPayTrayContent,
    funding: PaymentRequestPayFunding?,
    payee: String,
    resources: ResourceHelper,
    adding: Boolean,
    onOpenDetails: () -> Unit,
    onPickCurrency: (String) -> Unit,
    onAddAndPay: () -> Unit,
    payButton: @Composable (onClick: () -> Unit, enabled: Boolean, modifier: Modifier) -> Unit,
) {
    TrayPage(title = content.title) {
        Column {
            Text(
                text = content.amount,
                style = CodeTheme.typography.displayMedium,
                color = CodeTheme.colors.textMain,
                modifier = Modifier.semantics {
                    funding?.spokenAmount?.let { contentDescription = it }
                },
            )
            // The pill trails the note, on its row (node 16454:15792), not centred against the amount.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    content.note?.let { note ->
                        val spoken = (content.funding ?: funding?.line)?.shortSpoken
                        Text(
                            text = note.text(resources),
                            style = CodeTheme.typography.textMedium,
                            color = if (note is PaymentRequestPayTrayNote.Title) {
                                CodeTheme.colors.textSecondary
                            } else {
                                CodeTheme.colors.textError
                            },
                            modifier = Modifier.semantics {
                                if (note is PaymentRequestPayTrayNote.Short && spoken != null) {
                                    contentDescription = spoken
                                }
                            },
                        )
                    }
                }
                content.pill?.let { pill ->
                    CurrencyPill(
                        name = pill,
                        image = content.pillImage,
                        header = resources.getString(R.string.title_payTrayCurrencyMenu, payee),
                        rows = content.currencies,
                        onPick = onPickCurrency,
                    )
                }
            }
            content.funding?.let { line ->
                val detailsLabel = resources.getString(R.string.cd_payTrayPaymentDetails)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .fillMaxWidth()
                        .testTag(PAY_TRAY_FUNDING_LINE_TAG)
                        .clickable(onClickLabel = detailsLabel, role = Role.Button, onClick = onOpenDetails)
                        .clearAndSetSemantics {
                            contentDescription = line.spoken
                            role = Role.Button
                            onClick(label = detailsLabel) { onOpenDetails(); true }
                        },
                ) {
                    Text(
                        text = line.lines.joinToString("\n"),
                        style = CodeTheme.typography.textSmall,
                        color = CodeTheme.colors.textSecondary,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(6.dp))
                    FlipcashIcon(
                        CentralIcon.circleInfo,
                        size = 16.dp,
                        tint = CodeTheme.colors.textSecondary,
                    )
                }
            }
            if (content.slot == PaymentRequestPayTraySlot.PayButton) {
                val hint = funding?.payButtonHint(payee, resources)
                Box(
                    Modifier
                        .padding(top = 12.dp)
                        .testTag(PAY_TRAY_PAY_BUTTON_TAG)
                        .semantics { hint?.let { contentDescription = it } },
                ) {
                    payButton(onAddAndPay, !adding, Modifier)
                }
            }
        }
    }
}

/** The pill that opens the tonal "Pay Sam In" menu (Android nodes 16454:15792, 16439:19326). */
@Composable
private fun CurrencyPill(
    name: String,
    image: Any?,
    header: String,
    rows: List<PaymentRequestPayCurrencyRow>,
    onPick: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(CircleShape)
                .background(CodeTheme.colors.backgroundRow)
                .clickable(role = Role.Button) { open = true }
                // Role rides the node that carries the click, so TalkBack and UI Automator see a button.
                .semantics(mergeDescendants = true) { role = Role.Button }
                .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)
                .testTag(PAY_TRAY_PILL_TAG),
        ) {
            TokenIcon(image = image, modifier = Modifier.size(PillCoinSize))
            Spacer(Modifier.width(8.dp))
            Text(text = name, style = CodeTheme.typography.textMedium, color = CodeTheme.colors.textMain)
            Spacer(Modifier.width(6.dp))
            FlipcashIcon(
                CentralIcon.chevronDownMedium,
                size = PillChevronSize,
                tint = CodeTheme.colors.textSecondary,
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(16.dp),
            // Opaque tonal container, the one the other tray popups use, so ticket text behind never shows through.
            containerColor = CodeTheme.colors.surfaceContainerHigh,
            // A long balance list scrolls inside the popup instead of filling the screen.
            modifier = Modifier.heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.6f),
        ) {
            Text(
                text = header,
                style = CodeTheme.typography.textSmall,
                color = CodeTheme.colors.textSecondary,
                // Starts where the row text does, past the check's column.
                modifier = Modifier.padding(start = 16.dp + MenuCheckSlot, end = 16.dp, top = 8.dp, bottom = 8.dp),
            )
            rows.forEach { row ->
                DropdownMenuItem(
                    // The check holds its column on every row, so the names line up.
                    leadingIcon = {
                        Box(Modifier.width(MenuCheckSlot)) {
                            if (row.isSelected) {
                                FlipcashIcon(CentralIcon.checkmark1, size = 20.dp, tint = CodeTheme.colors.textMain)
                            }
                        }
                    },
                    text = {
                        Column {
                            Text(row.name, style = CodeTheme.typography.textMedium, color = CodeTheme.colors.textMain)
                            Text(row.detail, style = CodeTheme.typography.textSmall, color = CodeTheme.colors.textSecondary)
                        }
                    },
                    trailingIcon = { TokenIcon(image = row.image, modifier = Modifier.size(MenuCoinSize)) },
                    onClick = {
                        open = false
                        onPick(row.id)
                    },
                )
            }
        }
    }
}

private val PillCoinSize = 18.dp
private val PillChevronSize = 12.dp
private val MenuCoinSize = 28.dp
private val MenuCheckSlot = 28.dp

/** A row of the Add Money page: an icon, then a title over its subtitle. */
@Composable
private fun AddMoneyRow(title: String, subtitle: String, icon: CentralIcon, onClick: () -> Unit) {
    TrayOptionRow(onClick = onClick) {
        FlipcashIcon(icon, size = 24.dp, tint = CodeTheme.colors.textMain)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = CodeTheme.typography.textMedium, color = CodeTheme.colors.textMain)
            Text(subtitle, style = CodeTheme.typography.textSmall, color = CodeTheme.colors.textSecondary)
        }
    }
}

/** The finishing ring's geometry and motion (node 16224:73781): one place for the numbers. */
internal object PayRingMotion {
    const val RingDp = 104
    const val StrokeDp = 3
    const val ArcSweep = 300f
    const val ClosedSweep = 360f

    /** The green close and the check badge settle on the delivered spring (0.40 s, bounce 0.12). */
    val Close = DurationBounce(duration = 0.40f, bounce = 0.12f)

    /** The arc's sweep: the paying 300 degrees, closing to the full circle once paid. */
    fun sweep(paid: Boolean, closeProgress: Float): Float =
        if (paid) ArcSweep + (ClosedSweep - ArcSweep) * closeProgress else ArcSweep
}

/**
 * The requester's avatar inside the ring: a 300 degree arc turning while the payment runs, closing
 * to a full green circle with a check badge once paid. Under Remove animations the arc holds still
 * and the close and badge snap. Hidden from TalkBack, which hears the page's title instead.
 */
@Composable
private fun PayRing(creator: ChatMember?, paid: Boolean) {
    val reduceMotion = rememberAnimationScale().value == 0f
    val spin = if (paid || reduceMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "pay ring")
        val angle by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing), RepeatMode.Restart),
            label = "pay ring spin",
        )
        angle
    }
    // The Paid page is a fresh ring, so both springs start from the paying look and run once.
    val close = remember { Animatable(0f) }
    val badge = remember { Animatable(0f) }
    LaunchedEffect(paid, reduceMotion) {
        when {
            !paid -> Unit
            reduceMotion -> {
                close.snapTo(1f)
                badge.snapTo(1f)
            }
            else -> {
                val spec = spring<Float>(PayRingMotion.Close.dampingRatio, PayRingMotion.Close.stiffness)
                launch { close.animateTo(1f, spec) }
                launch { badge.animateTo(1f, spec) }
            }
        }
    }
    val track = CodeTheme.colors.textMain.copy(alpha = 0.1f)
    val arc = if (paid) CodeTheme.colors.textSuccess else CodeTheme.colors.textMain
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .testTag(PAY_TRAY_RING_TAG)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(PayRingMotion.RingDp.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(PayRingMotion.RingDp.dp).rotate(spin)) {
                val stroke = PayRingMotion.StrokeDp.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                val sweep = PayRingMotion.sweep(paid, close.value)
                drawArc(arc, -90f, sweep, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            }
            MemberAvatar(creator, Modifier.size(84.dp))
            if (paid) {
                Box(
                    Modifier
                        .offset(34.dp, 34.dp)
                        .size(28.dp)
                        .graphicsLayer {
                            scaleX = badge.value
                            scaleY = badge.value
                        }
                        .clip(CircleShape)
                        .background(CodeTheme.colors.textSuccess),
                    contentAlignment = Alignment.Center,
                ) {
                    FlipcashIcon(CentralIcon.checkmark1, size = 16.dp, tint = CodeTheme.colors.backgroundMain)
                }
            }
        }
    }
}
