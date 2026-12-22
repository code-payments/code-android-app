package com.flipcash.app.messenger.internal.request

import com.flipcash.app.tokens.CollectionFundingFormatter
import com.flipcash.app.tokens.FundingBalance
import com.flipcash.app.tokens.ResourceCollectionFundingStrings
import com.flipcash.app.tokens.planCollectionFunding
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import com.getcode.opencode.model.financial.CurrencyCode
import com.getcode.opencode.model.financial.Fiat
import com.getcode.ui.components.SwipeCommit
import com.getcode.util.resources.AndroidResources
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the Pay tray's Pay page draws from a collection's funding plan (R11-R16, R22), the words
 * TalkBack says for it, and which page a running payment puts on top. Ported from iOS
 * `PaymentRequestPayTrayTests`, with "Google Pay" where iOS says "Apple Pay".
 */
@RunWith(RobolectricTestRunner::class)
class PaymentRequestPayTrayTest {

    private val resources = AndroidResources(RuntimeEnvironment.getApplication())

    private val formatter = CollectionFundingFormatter(
        currency = CurrencyCode.USD,
        minorDigits = 2,
        topUpSourceName = "Google Pay",
        strings = ResourceCollectionFundingStrings(resources),
    )

    private data class Balance(val id: String, val name: String, val micros: Long, val feeBps: Int = 0)

    private fun funding(
        amountMicros: Long = 10_000_000,
        selected: String? = null,
        balances: List<Balance>,
    ): PaymentRequestPayFunding {
        val core = balances.map { FundingBalance(it.id, it.micros, it.feeBps) }
        val names = balances.associate { it.id to it.name } + (DOLLARS to "Dollars")
        val plan = planCollectionFunding(
            amountMicros = amountMicros,
            minorDigits = 2,
            minTopUpMicros = MINIMUM,
            dollarsId = DOLLARS,
            selected = selected,
            lastPaid = null,
            balances = core,
        )
        return PaymentRequestPayFunding(plan, amountMicros, core, MINIMUM, DOLLARS, { names[it] ?: it }, formatter)
    }

    private fun content(
        funding: PaymentRequestPayFunding?,
        title: String? = "Dinner",
        offersRail: Boolean = true,
        isOverLimit: Boolean = false,
    ) = payTrayContent("Sam", "$10.00", title, funding, offersRail, isOverLimit, resources)

    // Pay page

    @Test
    fun `R11 covered in Dollars is the swipe with the title and no pill`() {
        val content = content(funding(balances = listOf(Balance(DOLLARS, "Dollars", 12_000_000))))

        assertEquals("Pay Sam", content.title)
        assertEquals("$10.00", content.amount)
        assertEquals(PaymentRequestPayTrayNote.Title("Dinner"), content.note)
        assertEquals("For Dinner", content.note?.text(resources))
        assertNull(content.pill)
        assertTrue(content.currencies.isEmpty())
        assertNull(content.funding)
        assertEquals(PaymentRequestPayTraySlot.SwipeToPay, content.slot)
    }

    @Test
    fun `an untitled request or a DM has no note`() {
        val funding = funding(balances = listOf(Balance(DOLLARS, "Dollars", 12_000_000)))

        assertNull(content(funding, title = null).note)
        assertNull(content(funding, title = "").note)
    }

    @Test
    fun `R15 short with Google Pay on is the pay button with what Google Pay adds`() {
        val content = content(funding(balances = listOf(Balance(DOLLARS, "Dollars", 6_000_000))))

        assertEquals(PaymentRequestPayTraySlot.PayButton, content.slot)
        assertEquals(PaymentRequestPayTrayNote.Title("Dinner"), content.note)
        assertEquals(listOf("Google Pay adds $5.00, the minimum"), content.funding?.lines)
    }

    @Test
    fun `R16 short with Google Pay off turns the note red and the slot is Add Money`() {
        val content = content(funding(balances = listOf(Balance(DOLLARS, "Dollars", 6_000_000))), offersRail = false)

        assertEquals(PaymentRequestPayTraySlot.AddMoney, content.slot)
        assertEquals(PaymentRequestPayTrayNote.Short("You’re $4.00 short"), content.note)
        assertNull(content.funding)
    }

    @Test
    fun `R16 with nothing held the title stays`() {
        val content = content(funding(balances = emptyList()), offersRail = false)

        assertEquals(PaymentRequestPayTraySlot.AddMoney, content.slot)
        assertEquals(PaymentRequestPayTrayNote.Title("Dinner"), content.note)
        assertNull(content.pill)
    }

    @Test
    fun `R22 over today's limit says so and the slot is Pay Another Way`() {
        val funding = funding(balances = listOf(Balance(DOLLARS, "Dollars", 6_000_000), Balance(JEFFY, "Jeffy", 6_000_000, 100)))
        val content = content(funding, isOverLimit = true)

        assertEquals(PaymentRequestPayTrayNote.OverLimit, content.note)
        assertEquals("Over today’s limit", content.note?.text(resources))
        assertEquals(PaymentRequestPayTraySlot.PayAnotherWay, content.slot)
        assertNull(content.funding)
        assertEquals("Dollars", content.pill)
    }

    @Test
    fun `over the limit wins over a plan still loading`() {
        val content = content(null, isOverLimit = true)

        assertEquals(PaymentRequestPayTraySlot.PayAnotherWay, content.slot)
        assertNull(content.pill)
    }

    @Test
    fun `while the plan loads the slot is the swipe with no line or pill`() {
        val content = content(null)

        assertEquals(PaymentRequestPayTraySlot.SwipeToPay, content.slot)
        assertNull(content.funding)
        assertNull(content.pill)
    }

    @Test
    fun `R12 other balances fund it in a line with the swipe`() {
        val funding = funding(balances = listOf(Balance(DOLLARS, "Dollars", 8_000_000), Balance(JEFFY, "Jeffy", 6_000_000, 100)))
        val content = content(funding)

        assertEquals(PaymentRequestPayTraySlot.SwipeToPay, content.slot)
        assertEquals(funding.line, content.funding)
        assertEquals(1, content.funding?.lines?.size)
        assertTrue(content.funding!!.lines.single().startsWith("Uses $2.0"))
    }

    // Currency menu

    @Test
    fun `R13 the menu lists Dollars then each balance held, with balance and cost`() {
        val funding = funding(balances = listOf(Balance(DOLLARS, "Dollars", 8_000_000), Balance(JEFFY, "Jeffy", 6_000_000, 100)))
        val content = content(funding)

        assertEquals("Dollars", content.pill)
        assertEquals(listOf(DOLLARS, JEFFY), content.currencies.map { it.id })
        assertEquals(listOf("Dollars", "Jeffy"), content.currencies.map { it.name })
        assertEquals(listOf("$8.00", "$6.00"), content.currencies.map { it.balance })
        assertEquals(listOf(true, false), content.currencies.map { it.isSelected })
        assertTrue(content.currencies.all { it.cost != null })
        assertEquals("$8.00 · ${content.currencies[0].cost}", content.currencies[0].detail)
    }

    @Test
    fun `each menu row and the pill carry their currency's coin image`() {
        val base = funding(balances = listOf(Balance(DOLLARS, "Dollars", 8_000_000), Balance(JEFFY, "Jeffy", 6_000_000, 100)))
        val withImages = PaymentRequestPayFunding(
            plan = base.plan,
            amountMicros = base.amountMicros,
            balances = base.balances,
            minimumTopUpMicros = MINIMUM,
            dollarsId = DOLLARS,
            nameOf = base.nameOf,
            formatter = formatter,
            imageOf = { "https://img/$it" },
        )
        val content = content(withImages)

        assertEquals(listOf("https://img/$DOLLARS", "https://img/$JEFFY"), content.currencies.map { it.image })
        assertEquals("https://img/${base.plan.payingCurrency}", content.pillImage)
    }

    @Test
    fun `without images the rows and the pill draw the placeholder`() {
        val content = content(funding(balances = listOf(Balance(DOLLARS, "Dollars", 8_000_000), Balance(JEFFY, "Jeffy", 6_000_000, 100))))

        assertTrue(content.currencies.all { it.image == null })
        assertNull(content.pillImage)
    }

    @Test
    fun `the selected row's cost is the plan's own, so it agrees with the line`() {
        val funding = funding(balances = listOf(Balance(DOLLARS, "Dollars", 6_000_000)))
        val selected = funding.currencyRows.single { it.isSelected }

        assertEquals("Google Pay adds $5.00", selected.cost)
        assertEquals(funding.formatter.menuCost(funding.plan), selected.cost)
    }

    @Test
    fun `paying in another currency shows the pill with that currency selected`() {
        val funding = funding(selected = JEFFY, balances = listOf(Balance(JEFFY, "Jeffy", 12_000_000, 100)))

        assertTrue(funding.showsPill)
        assertEquals("Jeffy", content(funding).pill)
        assertEquals(listOf(DOLLARS, JEFFY), funding.currencyRows.map { it.id })
        assertTrue(funding.currencyRows.last().isSelected)
    }

    @Test
    fun `a currency no plan can be made in has no cost, and the others keep theirs`() {
        val valid = funding(balances = listOf(Balance(DOLLARS, "Dollars", 8_000_000), Balance(JEFFY, "Jeffy", 6_000_000, 100)))
        // A balance listed twice makes the planner throw for every currency the menu plans.
        val broken = PaymentRequestPayFunding(
            plan = valid.plan,
            amountMicros = valid.amountMicros,
            balances = valid.balances + FundingBalance(JEFFY, 1_000_000, 100),
            minimumTopUpMicros = MINIMUM,
            dollarsId = DOLLARS,
            nameOf = valid.nameOf,
            formatter = formatter,
        )

        val rows = broken.currencyRows
        assertEquals(listOf(DOLLARS, JEFFY), rows.map { it.id })
        assertEquals(listOf(valid.formatter.menuCost(valid.plan), null), rows.map { it.cost })
        assertEquals("$6.00", rows[1].detail)
    }

    // Spoken

    @Test
    fun `the pay button's hint says the top-up and the payment`() {
        val funding = funding(balances = listOf(Balance(DOLLARS, "Dollars", 6_000_000)))

        assertEquals("You’re 4 dollars short.", funding.line.shortSpoken)
        assertEquals("Adds 5 dollars, then pays Sam 10 dollars.", funding.payButtonHint("Sam", resources))
    }

    @Test
    fun `the swipe names the paying currency and says any fee`() {
        val covered = funding(balances = listOf(Balance(DOLLARS, "Dollars", 12_000_000)))
        assertEquals("Pay Sam 10 dollars in Dollars.", covered.swipeLabel("Sam", resources))

        // $8 Dollars and $6 Jeffy: Jeffy sells about $2.02 into the payment with a fee.
        val converting = funding(balances = listOf(Balance(DOLLARS, "Dollars", 8_000_000), Balance(JEFFY, "Jeffy", 6_000_000, 100)))
        assertTrue(converting.plan.totalFeeMicros > 0)
        val spoken = converting.swipeLabel("Sam", resources)
        assertTrue(spoken.startsWith("Pay Sam 10 dollars in Dollars, plus "), spoken)
        assertTrue(spoken.endsWith(" in fees."), spoken)
        assertFalse(spoken.contains("$"), spoken)
    }

    // Phase

    @Test
    fun `retry title reassures the payer about the added amount`() {
        val retry = PaymentRequestPayTrayPage.Retry("$5.00")
        assertEquals("Your $5.00 is safe", retry.title(resources))
    }

    @Test
    fun `paid wins over running, which wins over pending, which wins over retry`() {
        fun phase(paid: Boolean, running: Boolean, pending: String?, safe: String?) =
            payTrayPhase(paid, running, pending, safe)

        assertEquals(PaymentRequestPayTrayPage.Paid, phase(true, true, "$5.00", "$5.00"))
        assertEquals(PaymentRequestPayTrayPage.Finishing, phase(false, true, "$5.00", "$5.00"))
        assertEquals(PaymentRequestPayTrayPage.TopUpPending("$5.00"), phase(false, false, "$5.00", "$5.00"))
        assertEquals(PaymentRequestPayTrayPage.Retry("$5.00"), phase(false, false, null, "$5.00"))
        assertNull(phase(false, false, null, null))
    }

    @Test
    fun `only the ring and Paid hold the tray, and only they announce`() {
        val open = listOf(
            PaymentRequestPayTrayPage.Pay,
            PaymentRequestPayTrayPage.PaymentDetails,
            PaymentRequestPayTrayPage.AddMoney,
            PaymentRequestPayTrayPage.TopUpPending("$5.00"),
            PaymentRequestPayTrayPage.Retry("$5.00"),
        )
        assertTrue(PaymentRequestPayTrayPage.Finishing.holdsTray)
        assertTrue(PaymentRequestPayTrayPage.Paid.holdsTray)
        assertTrue(open.none { it.holdsTray })

        assertEquals("Paying Sam", PaymentRequestPayTrayPage.Finishing.announcement("Sam", resources))
        assertEquals("Paid. Payment sent.", PaymentRequestPayTrayPage.Paid.announcement("Sam", resources))
        assertTrue(open.all { it.announcement("Sam", resources) == null })
    }

    /**
     * The swipe's action runs uncancellably inside [SwipeCommit.send], so an action that waited
     * forever would leak its coroutine for every swipe. A started payment returns at once and the
     * send runs to its end; the page, not the swipe, shows the ring.
     */
    // R14: Payment Details' footer, read from the planner's converted minimum.
    @Test
    fun `a top-up at the minimum adds the footer, naming what stays in Dollars`() {
        val short = funding(balances = listOf(Balance(DOLLARS, "Dollars", 6_000_000)))
        assertEquals(
            "Google Pay adds $5.00, the least it can add. The other $1.00 stays in your Dollars.",
            short.minimumFooter("Google Pay", resources),
        )
    }

    @Test
    fun `a top-up at the minimum the payment uses all of drops the second sentence`() {
        val nothingHeld = funding(amountMicros = MINIMUM, balances = listOf(Balance(DOLLARS, "Dollars", 0)))
        assertEquals("Google Pay adds $5.00, the least it can add.", nothingHeld.minimumFooter("Google Pay", resources))
    }

    @Test
    fun `no footer when nothing is added or more than the minimum is`() {
        assertNull(funding(balances = listOf(Balance(DOLLARS, "Dollars", 12_000_000))).minimumFooter("Google Pay", resources))
        assertNull(funding(balances = listOf(Balance(DOLLARS, "Dollars", 1_000_000))).minimumFooter("Google Pay", resources))
    }

    @Test
    fun `a started swipe's send runs to its end instead of waiting`() = runTest {
        val commit = SwipeCommit(sleep = {})
        var asked = 0

        commit.send(retries = false, action = traySwipeAction { asked++; true })

        assertEquals(1, asked)
        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
        assertFalse(commit.lastSendFailed)
    }

    @Test
    fun `a refused swipe throws, so the thumb returns to rest without a cross`() = runTest {
        val commit = SwipeCommit(sleep = {})

        commit.send(retries = false, action = traySwipeAction { false })

        assertEquals(SwipeCommit.Phase.Normal, commit.phase)
        assertFalse(commit.lastSendFailed)
        assertEquals(0, commit.failures)
        assertFailsWith<PayTrayNotStarted> { traySwipeAction { false }() }
    }

    @Test
    fun `the tray's amount keeps its two decimals for a DM request too`() {
        val ninety = Fiat(quarks = 90_000_000L, currencyCode = CurrencyCode.USD)
        assertEquals("$90.00", ninety.trayAmountText())
        assertEquals("$12.34", Fiat(quarks = 12_340_000L, currencyCode = CurrencyCode.USD).trayAmountText())
    }

    @Test
    fun `the tray buzzes once on entering Paid or Retry and is silent otherwise`() {
        val retry = PaymentRequestPayTrayPage.Retry("$5.00")
        assertEquals(HapticFeedbackType.Confirm, payTrayHaptic(PaymentRequestPayTrayPage.Finishing, PaymentRequestPayTrayPage.Paid))
        assertEquals(HapticFeedbackType.Reject, payTrayHaptic(PaymentRequestPayTrayPage.Pay, retry))
        assertNull(payTrayHaptic(PaymentRequestPayTrayPage.Paid, PaymentRequestPayTrayPage.Paid))
        assertNull(payTrayHaptic(retry, retry), "a Retry that stays up does not buzz again")
        assertNull(payTrayHaptic(retry, PaymentRequestPayTrayPage.Pay))
        assertNull(payTrayHaptic(null, PaymentRequestPayTrayPage.Pay))
        // The sheet's `shown` is null on the plain Pay page, so a refusal arrives as null -> Retry.
        assertEquals(HapticFeedbackType.Reject, payTrayHaptic(null, retry), "a refusal from the Pay page buzzes")
        assertEquals(HapticFeedbackType.Confirm, payTrayHaptic(null, PaymentRequestPayTrayPage.Paid), "a payment landing from the Pay page ticks")
    }

    @Test
    fun `the first composition at any page is silent`() {
        // The sheet seeds what it last heard with the first page shown, so a first show or a
        // rotation reads as to == from.
        val pages = listOf(
            null,
            PaymentRequestPayTrayPage.Pay,
            PaymentRequestPayTrayPage.Finishing,
            PaymentRequestPayTrayPage.Paid,
            PaymentRequestPayTrayPage.Retry("$5.00"),
        )
        pages.forEach { first -> assertNull(payTrayHaptic(first, first), "first shown $first") }
    }

    private companion object {
        const val DOLLARS = "dollars"
        const val JEFFY = "jeffy"
        const val MINIMUM = 5_000_000L
    }
}
